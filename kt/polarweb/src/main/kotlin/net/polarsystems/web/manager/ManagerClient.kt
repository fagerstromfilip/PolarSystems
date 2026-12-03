package net.polarsystems.web.manager

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.DecodeException
import net.polarsystems.proto.DiscordId
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.ErrorCode
import net.polarsystems.proto.FieldError
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameInfo
import net.polarsystems.proto.GamesList
import net.polarsystems.proto.Hello
import net.polarsystems.proto.LinkCodeStr
import net.polarsystems.proto.LinkConfirm
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.proto.LinkRemove
import net.polarsystems.proto.Line
import net.polarsystems.proto.LogTail
import net.polarsystems.proto.MANAGER_NAME
import net.polarsystems.proto.MAX_FRAME_BYTES
import net.polarsystems.proto.Message
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.MyData
import net.polarsystems.proto.MyDataResult
import net.polarsystems.proto.ServerControl
import net.polarsystems.proto.ServerStatus
import net.polarsystems.proto.Token
import net.polarsystems.web.LogField
import net.polarsystems.web.WebLog
import net.polarsystems.web.config.ManagerConfig
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.reflect.KClass

/** The manager did not answer in time, is not connected, or answered something unusable. Callers show the 503 page. */
open class ManagerUnavailable(message: String = "game-server manager unavailable") : Exception(message)

/** No answer came in time; for a control action the action may still complete. */
class ManagerTimeout : ManagerUnavailable("no answer in time")

/** The manager refused (`forbidden`), e.g. unlinking a game account while a ban or mute is in force. */
class ManagerForbidden : ManagerUnavailable("refused")

/** The manager says the game (or the account link) does not exist. */
class ManagerNotFound : Exception("not found")

/** What the client sees of one connection. Callbacks arrive on the transport's own threads and must not block. */
interface ManagerListener {
    fun onText(text: String)
    fun onClose()
}

interface ManagerSocket {
    suspend fun send(text: String)
    fun close()
}

/** The transport: one WebSocket. Tests replace it with an in-process fake manager. */
fun interface ManagerConnector {
    suspend fun connect(url: String, listener: ManagerListener): ManagerSocket
}

/** The JDK's own WebSocket client, so no dependency is needed. */
object JdkWebSocketConnector : ManagerConnector {
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    override suspend fun connect(url: String, listener: ManagerListener): ManagerSocket {
        val ws = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(3)).buildAsync(URI.create(url), object : WebSocket.Listener {
            private val buffer = StringBuilder()

            override fun onOpen(webSocket: WebSocket) {
                webSocket.request(1)
            }

            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                buffer.append(data)
                if (buffer.length > MAX_FRAME_BYTES) {
                    webSocket.abort()
                    listener.onClose()
                    return null
                }
                if (last) {
                    val text = buffer.toString()
                    buffer.setLength(0)
                    listener.onText(text)
                }
                webSocket.request(1)
                return null
            }

            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String?): CompletionStage<*>? {
                listener.onClose()
                return null
            }

            override fun onError(webSocket: WebSocket, error: Throwable?) {
                listener.onClose()
            }
        }).await()
        return object : ManagerSocket {
            override suspend fun send(text: String) {
                ws.sendText(text, true).await()
            }

            override fun close() {
                ws.abort()
            }
        }
    }
}

const val REQUEST_TIMEOUT_MS = 3_000L
/** Start, stop and restart wait longer: systemd may take a while. */
const val CONTROL_TIMEOUT_MS = 20_000L
const val BACKOFF_START_MS = 1_000L
const val BACKOFF_MAX_MS = 30_000L
private const val HELLO_TIMEOUT_MS = 5_000L
private const val STABLE_AFTER_MS = 60_000L
private const val MAX_LOG_LINES = 500

/** 1 s, 2 s, 4 s ... up to 30 s. */
internal fun nextBackoff(ms: Long): Long = minOf(ms * 2, BACKOFF_MAX_MS)

private class Conn(val socket: ManagerSocket) {
    val closed = CompletableDeferred<Unit>()
    fun drop() {
        runCatching { socket.close() }
        closed.complete(Unit)
    }
}

/** A request waiting for its answer on [conn]; a control request whose connection dies has an unknown outcome. */
private class Pending(val reply: CompletableDeferred<Message>, val conn: Conn, val control: Boolean)

/** An answer that carries no `ref_id` is matched by its type; only one such request is in flight at a time. */
private class Waiting(val type: KClass<out Message>, val reply: CompletableDeferred<Message>, val accept: (Message) -> Boolean)

/**
 * PolarWeb's connection to PolarManager: one WebSocket (`hello` as kind `web`, then `welcome`), reconnecting with a backoff
 * of 1 s doubling to 30 s. A request waits at most 3 s for the connection and its answer; every failure is
 * [ManagerUnavailable]. Replies with a `ref_id` (`server_status`, `link_result`, `error`) are matched by the envelope id of
 * the request. `games`, `log_lines` and `my_data_result` carry none, so those requests run one at a time and are matched
 * by type; a timeout of such a request drops the connection, so a late answer can never reach the next caller.
 * The [token] is never logged.
 */
class ManagerClient(
    private val cfg: ManagerConfig,
    token: ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    private val connector: ManagerConnector = JdkWebSocketConnector,
    private val controlTimeoutMs: Long = CONTROL_TIMEOUT_MS,
    private val helloTimeoutMs: Long = HELLO_TIMEOUT_MS,
) {
    private val from = ClientName(cfg.clientName)
    private val hello: String
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = MutableStateFlow<Conn?>(null)
    private val pending = ConcurrentHashMap<String, Pending>()
    private val anonymous = Mutex()
    @Volatile private var waiting: Waiting? = null
    private val sendLock = Mutex()
    private val counter = AtomicLong()

    init {
        val caps = listOf(Capability.SERVER_READ, Capability.LINK_CONFIRM, Capability.LINK_REMOVE) +
            if (cfg.canControl) listOf(Capability.SERVER_CONTROL) else emptyList()
        hello = Envelope(newId(), from, Message.HelloMsg(Hello(ClientKind.WEB, Token(String(token, Charsets.US_ASCII)), caps, Line.of(64, "polarweb")))).encode()
        scope.launch { run() }
    }

    fun close() {
        current.value?.drop()
        scope.cancel()
    }

    private fun newId() = MsgId("web-${counter.incrementAndGet()}")

    private suspend fun run() {
        var wait = BACKOFF_START_MS
        while (true) {
            val started = clock()
            try {
                session()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // connection refused, refused hello or a broken frame: all the same to the caller; retry below
            }
            if (clock() - started > STABLE_AFTER_MS) wait = BACKOFF_START_MS
            delay(wait)
            wait = nextBackoff(wait)
        }
    }

    private suspend fun session() {
        val welcome = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        var conn: Conn? = null
        val listener = object : ManagerListener {
            override fun onText(text: String) {
                conn?.takeIf { !it.closed.isCompleted }?.let { handle(text, welcome, it) } // nothing from a connection already dropped
            }
            override fun onClose() {
                ended.complete(Unit)
                welcome.completeExceptionally(ManagerUnavailable())
                conn?.closed?.complete(Unit)
            }
        }
        val socket = connector.connect(cfg.url, listener)
        val c = Conn(socket)
        conn = c
        if (ended.isCompleted) c.closed.complete(Unit)
        try {
            socket.send(hello)
            withTimeoutOrNull(helloTimeoutMs) { welcome.await() } ?: throw ManagerUnavailable("no welcome")
            WebLog.event("manager-connected")
            current.value = c
            c.closed.await()
        } finally {
            current.compareAndSet(c, null)
            c.drop()
            failAll(c)
            WebLog.event("manager-disconnected")
        }
    }

    /** Drops [c] and takes it out of use at once, so the next request waits for a fresh connection. */
    private fun discard(c: Conn) {
        c.drop()
        current.compareAndSet(c, null)
    }

    /** What was waiting on [c] ends: a control action may or may not have happened, everything else is simply unavailable. */
    private fun failAll(c: Conn) {
        for ((key, p) in pending) {
            if (p.conn === c && pending.remove(key, p)) p.reply.completeExceptionally(if (p.control) ManagerTimeout() else ManagerUnavailable())
        }
    }

    private fun handle(text: String, welcome: CompletableDeferred<Unit>, c: Conn) {
        val env = try {
            Envelope.decode(text)
        } catch (_: DecodeException) {
            return
        }
        if (env.from.value != MANAGER_NAME) return
        when (val m = env.message) {
            is Message.WelcomeMsg -> welcome.complete(Unit)
            is Message.PingMsg -> scope.launch {
                runCatching { transmit(c, Envelope(newId(), from, Message.PongMsg(m.body)).encode()) }
            }
            is Message.Error -> {
                val ref = m.body.refId
                if (ref != null) pending.remove(ref.value)?.reply?.complete(m)
                else welcome.completeExceptionally(ManagerUnavailable()) // `auth_failed` before the welcome
            }
            is Message.ServerStatusMsg -> m.body.refId?.let { pending.remove(it.value)?.reply?.complete(m) }
            is Message.LinkResultMsg -> m.body.refId?.let { pending.remove(it.value)?.reply?.complete(m) }
            is Message.GamesMsg, is Message.LogLinesMsg, is Message.MyDataResultMsg ->
                waiting?.takeIf { it.type.isInstance(m) }?.let { w ->
                    if (w.accept(m)) w.reply.complete(m) else { // not what was asked: the stream can't be trusted, so this connection goes
                        discard(c)
                        w.reply.completeExceptionally(ManagerUnavailable("unexpected answer"))
                    }
                }
            else -> {}
        }
    }

    /** Sends on exactly [conn]; a connection that has ended in the meantime is never replaced by a newer one. */
    private suspend fun transmit(conn: Conn, frame: String) {
        sendLock.withLock {
            if (conn.closed.isCompleted) throw ManagerUnavailable()
            conn.socket.send(frame) // the JDK socket takes one send at a time
        }
    }

    private suspend fun request(message: Message, anonymousType: KClass<out Message>? = null, timeoutMs: Long = REQUEST_TIMEOUT_MS, control: Boolean = false, accept: (Message) -> Boolean = { true },
    ): Message {
        val id = newId()
        val reply = CompletableDeferred<Message>()
        var conn: Conn? = null
        val answer = try {
            withTimeoutOrNull(timeoutMs) {
                suspend fun exchange(): Message {
                    val c = current.filterNotNull().first() // the one connection this request lives and dies with
                    conn = c
                    pending[id.value] = Pending(reply, c, control)
                    transmit(c, Envelope(id, from, message).encode())
                    return reply.await()
                }
                if (anonymousType == null) exchange() else anonymous.withLock {
                    waiting = Waiting(anonymousType, reply, accept)
                    try {
                        exchange()
                    } finally {
                        // Timeout, cancellation or failure: a late answer must not reach the next caller, so the connection goes.
                        if (!reply.isCompleted) conn?.let(::discard)
                        waiting = null
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ManagerUnavailable) {
            throw e
        } catch (_: Exception) {
            throw ManagerUnavailable()
        } finally {
            pending.remove(id.value)
        }
        return answer ?: throw ManagerTimeout()
    }

    private suspend inline fun <reified T : Message> call(
        message: Message, anonymous: Boolean = false, timeoutMs: Long = REQUEST_TIMEOUT_MS, control: Boolean = false,
        noinline accept: (Message) -> Boolean = { true },
    ): T {
        val answer = request(message, if (anonymous) T::class else null, timeoutMs, control, accept)
        if (answer is T) return answer
        if (answer is Message.Error && answer.body.code == ErrorCode.NOT_FOUND) throw ManagerNotFound()
        if (answer is Message.Error && answer.body.code == ErrorCode.FORBIDDEN) throw ManagerForbidden()
        throw ManagerUnavailable("unexpected answer")
    }

    private fun gameId(game: String) = try {
        GameId(game)
    } catch (_: FieldError) {
        throw ManagerNotFound()
    }

    private fun discord(id: Long) = try {
        DiscordId(id.toString())
    } catch (_: FieldError) {
        throw ManagerNotFound()
    }

    suspend fun games(): List<GameInfo> = call<Message.GamesMsg>(Message.GamesListMsg(GamesList), anonymous = true).body.games

    suspend fun status(game: String): ServerStatus =
        call<Message.ServerStatusMsg>(Message.ServerControlMsg(ServerControl(gameId(game), ControlAction.STATUS))).body

    /** Start, stop or restart; the answer carries the state, and a `message` when systemd refused. */
    suspend fun control(game: String, action: ControlAction): ServerStatus {
        require(action != ControlAction.STATUS) { "use status()" }
        check(cfg.canControl) { "control is turned off" }
        return call<Message.ServerStatusMsg>(Message.ServerControlMsg(ServerControl(gameId(game), action)), timeoutMs = controlTimeoutMs, control = true).body
    }

    suspend fun logTail(game: String, lines: Int): List<String> {
        val id = gameId(game)
        return call<Message.LogLinesMsg>(
            Message.LogTailMsg(LogTail(id, lines.coerceIn(1, MAX_LOG_LINES))), anonymous = true,
            accept = { (it as Message.LogLinesMsg).body.game == id },
        ).body.lines.map { it.value }
    }

    /** True when the code was right and the game account is now linked to [discordId]. */
    suspend fun linkConfirm(discordId: Long, code: String): Boolean {
        val c = try {
            LinkCodeStr(code)
        } catch (_: FieldError) {
            return false
        }
        return try {
            call<Message.LinkResultMsg>(Message.LinkConfirmMsg(LinkConfirm(c, discord(discordId), Line.of(32, "PolarSystems account")))).body.ok
        } catch (_: ManagerNotFound) {
            false
        }
    }

    /** False when that person has no such game account. */
    suspend fun linkRemove(discordId: Long, platform: LinkPlatform, account: String): Boolean {
        val line = try {
            Line.of(64, account)
        } catch (_: FieldError) {
            return false
        }
        return try {
            call<Message.LinkResultMsg>(Message.LinkRemoveMsg(LinkRemove(discord(discordId), platform, line))).body.ok
        } catch (_: ManagerNotFound) {
            false
        }
    }

    suspend fun myData(discordId: Long): MyDataResult =
        call<Message.MyDataResultMsg>(Message.MyDataMsg(MyData(discord(discordId))), anonymous = true).body
}
