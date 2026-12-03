package net.polarsystems.polarbot.game

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.DecodeException
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.Hello
import net.polarsystems.proto.Line
import net.polarsystems.proto.MANAGER_NAME
import net.polarsystems.proto.MAX_FRAME_BYTES
import net.polarsystems.proto.Message
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.Token
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** The manager is not connected, did not answer in time, or refused. [message] is safe to show to a moderator. */
/** [code]: the manager's own refusal (`not_found`: no console host, `forbidden`: not granted, ...); [timeout]: no answer came in time. */
class ManagerUnavailable(message: String = "the game-server manager is not reachable", val code: net.polarsystems.proto.ErrorCode? = null, val timeout: Boolean = false) : Exception(message)

/** What the game features need of the manager: one request with its answer, and fire-and-forget sends. Tests use a fake. */
interface Manager {
    /** Sends [message] and waits for its answer (matched by `ref_id`; `games` by type). An `error` answer is thrown as [ManagerUnavailable]. */
    suspend fun request(message: Message, timeoutMs: Long = REQUEST_TIMEOUT_MS): Message

    /** Sends [message] without waiting; false when not connected. */
    fun send(message: Message): Boolean
}

const val REQUEST_TIMEOUT_MS = 5_000L
/** Start, stop and restart wait longer: systemd may take a while. */
const val CONTROL_TIMEOUT_MS = 20_000L
private const val BACKOFF_START_MS = 1_000L
private const val BACKOFF_MAX_MS = 30_000L
private const val HELLO_TIMEOUT_MS = 5_000L

/** One WebSocket; the JDK's own client, so no dependency is needed. Tests replace it with an in-process fake. */
interface ManagerSocket {
    suspend fun send(text: String)
    fun close()
}

fun interface ManagerConnector {
    suspend fun connect(url: String, onText: (String) -> Unit, onClose: () -> Unit): ManagerSocket
}

object JdkWebSocketConnector : ManagerConnector {
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    override suspend fun connect(url: String, onText: (String) -> Unit, onClose: () -> Unit): ManagerSocket {
        val ws = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(3)).buildAsync(URI.create(url), object : WebSocket.Listener {
            private val buffer = StringBuilder()

            override fun onOpen(webSocket: WebSocket) = webSocket.request(1)

            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                buffer.append(data)
                if (buffer.length > MAX_FRAME_BYTES) {
                    webSocket.abort()
                    onClose()
                    return null
                }
                if (last) {
                    val text = buffer.toString()
                    buffer.setLength(0)
                    onText(text)
                }
                webSocket.request(1)
                return null
            }

            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String?): CompletionStage<*>? = null.also { onClose() }
            override fun onError(webSocket: WebSocket, error: Throwable?) = onClose()
        }).await()
        return object : ManagerSocket {
            override suspend fun send(text: String) { ws.sendText(text, true).await() }
            override fun close() { ws.abort() }
        }
    }
}

private class Conn(val socket: ManagerSocket) {
    val closed = CompletableDeferred<Unit>()
    fun drop() {
        runCatching { socket.close() }
        closed.complete(Unit)
    }
}

/**
 * PolarBot's connection to PolarManager (`hello` as kind `bot`, then `welcome`), reconnecting with a backoff of 1 s doubling
 * to 30 s. Everything the manager sends unasked (chat, joins, moderation, heartbeats) goes to [onEvent], which must not
 * block. [token] is never logged. `games` carries no `ref_id`, so those requests run one at a time.
 */
class ManagerClient(
    private val url: String,
    clientName: String,
    private val token: String,
    private val onEvent: (Message) -> Unit,
    private val onConnected: () -> Unit,
    private val onDisconnected: () -> Unit,
    private val connector: ManagerConnector = JdkWebSocketConnector,
    /** false: the manager dialed us and its `welcome` opens the session (a paired link); no `hello` is sent. */
    private val sendHello: Boolean = true,
    /** true: one session, no reconnecting (a paired link is redialed by the manager). */
    private val once: Boolean = false,
) : Manager {
    private val log = LoggerFactory.getLogger(ManagerClient::class.java)
    private val from = ClientName(clientName)
    private val counter = AtomicLong()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Message>>()
    private val gamesLock = Mutex()
    @Volatile private var games: CompletableDeferred<Message>? = null
    @Volatile private var current: Conn? = null
    private val sendLock = Mutex()
    private lateinit var scope: CoroutineScope
    /** A 0.7 manager refuses a hello with a capability it doesn't know (`server_create`): after a hello answered with an error, the next one alternates. */
    @Volatile private var withNewCaps = true
    @Volatile private var helloRefused = false
    private fun hello() = Envelope(newId(), from, Message.HelloMsg(Hello(
        ClientKind.BOT, Token(token),
        listOf(Capability.CHAT, Capability.SERVER_CONTROL, Capability.CONSOLE, Capability.SERVER_READ, Capability.LINK_CONFIRM, Capability.RANKS) + if (withNewCaps) listOf(Capability.SERVER_CREATE) else emptyList(),
        Line.of(64, "polarbot"),
    ))).encode()

    private fun newId() = MsgId("bot-${counter.incrementAndGet()}")

    fun start(scope: CoroutineScope): kotlinx.coroutines.Job {
        this.scope = scope
        return scope.launch {
            var wait = BACKOFF_START_MS
            while (true) {
                val started = System.currentTimeMillis()
                try {
                    session()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.debug("manager connection failed: {}", e.javaClass.simpleName)
                }
                if (once) return@launch
                if (System.currentTimeMillis() - started > 60_000) wait = BACKOFF_START_MS
                delay(wait)
                wait = minOf(wait * 2, BACKOFF_MAX_MS)
            }
        }
    }

    private suspend fun session() {
        val welcome = CompletableDeferred<Unit>()
        var conn: Conn? = null
        val ended = CompletableDeferred<Unit>()
        val early = ArrayList<String>() // frames replayed by connect() before conn exists
        val socket = connector.connect(
            url,
            { text -> synchronized(early) { val c = conn; if (c == null) early += text else if (!c.closed.isCompleted) handle(text, welcome, c) } },
            { ended.complete(Unit); welcome.completeExceptionally(ManagerUnavailable()); conn?.closed?.complete(Unit) },
        )
        val c = Conn(socket)
        synchronized(early) { conn = c; early.forEach { handle(it, welcome, c) }; early.clear() }
        if (ended.isCompleted) c.closed.complete(Unit)
        var up = false
        try {
            if (sendHello) socket.send(hello())
            withTimeoutOrNull(HELLO_TIMEOUT_MS) { welcome.await() } ?: throw ManagerUnavailable("no welcome")
            current = c
            up = true
            log.info("connected to the game-server manager")
            onConnected()
            c.closed.await()
        } finally {
            if (sendHello && !up && helloRefused) withNewCaps = !withNewCaps // a mere timeout or close is not a refusal
            helloRefused = false
            if (current === c) current = null
            c.drop()
            for ((k, d) in pending) if (pending.remove(k, d)) d.completeExceptionally(ManagerUnavailable())
            if (up) {
                log.warn("lost the connection to the game-server manager")
                onDisconnected()
            }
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
            is Message.PingMsg -> runCatching { sendOn(c, Message.PongMsg(m.body)) }
            is Message.Error -> {
                val ref = m.body.refId
                if (ref != null) pending.remove(ref.value)?.complete(m) else if (!welcome.isCompleted) { helloRefused = true; welcome.completeExceptionally(ManagerUnavailable()) }
                else log.warn("manager error code={}", m.body.code.wire)
            }
            is Message.ServerStatusMsg -> m.body.refId?.let { pending.remove(it.value)?.complete(m) } ?: onEvent(m)
            is Message.ConsoleOutputMsg -> pending.remove(m.body.refId.value)?.complete(m)
            is Message.LinkResultMsg -> m.body.refId?.let { pending.remove(it.value)?.complete(m) }
            is Message.GamesMsg -> games?.complete(m)
            is Message.ChatMsg, is Message.PlayerJoin, is Message.PlayerLeave, is Message.GameEventMsg, is Message.ModerationMsg, is Message.ScanReportMsg -> onEvent(m)
            else -> {}
        }
    }

    private fun sendOn(c: Conn, message: Message) {
        val frame = Envelope(newId(), from, message).encode()
        // The JDK socket takes one send at a time; fire and forget keeps the transport thread free.
        scope.launch { runCatching { sendLock.withLock { if (!c.closed.isCompleted) c.socket.send(frame) } } }
    }

    override fun send(message: Message): Boolean {
        val c = current ?: return false
        sendOn(c, message)
        return true
    }

    override suspend fun request(message: Message, timeoutMs: Long): Message {
        val c = current ?: throw ManagerUnavailable()
        val id = newId()
        val reply = CompletableDeferred<Message>()
        suspend fun exchange(): Message {
            pending[id.value] = reply
            try {
                try {
                    sendLock.withLock { if (c.closed.isCompleted) throw ManagerUnavailable(); c.socket.send(Envelope(id, from, message).encode()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ManagerUnavailable) {
                    throw e
                } catch (e: Exception) { // a socket that closed under us
                    throw ManagerUnavailable()
                }
                return withTimeoutOrNull(timeoutMs) { reply.await() } ?: throw ManagerUnavailable("no answer in time", timeout = true)
            } finally {
                pending.remove(id.value)
            }
        }
        val answer = if (message is Message.GamesListMsg) gamesLock.withLock {
            games = reply
            try {
                exchange()
            } finally {
                // A late answer must not reach the next caller, so a timed-out request ends the connection.
                if (!reply.isCompleted) c.drop()
                games = null
            }
        } else exchange()
        if (answer is Message.Error) throw ManagerUnavailable(answer.body.message.value, answer.body.code)
        return answer
    }
}
