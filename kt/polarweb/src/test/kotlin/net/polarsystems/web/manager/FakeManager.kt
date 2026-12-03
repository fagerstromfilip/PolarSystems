package net.polarsystems.web.manager

import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.ErrorCode
import net.polarsystems.proto.ErrorMsg
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameInfo
import net.polarsystems.proto.GameKind
import net.polarsystems.proto.GameState
import net.polarsystems.proto.Games
import net.polarsystems.proto.Hello
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.proto.LinkResult
import net.polarsystems.proto.LogLines
import net.polarsystems.proto.Message
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.MyDataResult
import net.polarsystems.proto.MyLink
import net.polarsystems.proto.Line
import net.polarsystems.proto.Ping
import net.polarsystems.proto.ServerStatus
import net.polarsystems.proto.Text
import net.polarsystems.proto.Welcome
import net.polarsystems.proto.Capability
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

const val TEST_TOKEN = "t0ken-for-tests-t0ken-for-tests-0123456789"

/**
 * A PolarManager for tests that speaks the real protocol: every frame goes through the `polar-proto` codec both ways. It is
 * the client's [ManagerConnector], so no socket is involved. Answers carry no `ref_id` for games, log lines and `my_data`,
 * exactly like the real manager.
 */
class FakeManager : ManagerConnector, AutoCloseable {
    val connects = AtomicInteger()
    val hellos = CopyOnWriteArrayList<Hello>()
    val games = ConcurrentSkipListMap<String, GameInfo>()
    val logs = ConcurrentHashMap<String, List<String>>()
    val controls = CopyOnWriteArrayList<Pair<String, ControlAction>>()
    val confirms = CopyOnWriteArrayList<Pair<Long, String>>()
    val validCodes: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val removals = CopyOnWriteArrayList<Triple<Long, LinkPlatform, String>>()
    val links = ConcurrentHashMap<Long, List<MyLink>>()
    /** Game accounts whose removal is refused, like an active ban or mute does. */
    val sanctioned: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val myDataFor = CopyOnWriteArrayList<Long>()
    /** Start, stop and restart come back as refused by systemd. */
    @Volatile var failControl = false
    /** A request for `my_data` is held back inside `send` until this completes. */
    @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** `link_remove` is refused (a sanction is in force). */
    @Volatile var removeForbidden = false
    /** The hello gets no welcome. */
    @Volatile var noWelcome = false
    /** No answer to anything but the hello. */
    @Volatile var silent = false
    /** How long to hold back the answer to a message. */
    @Volatile var delayMs: (Message) -> Long = { 0 }

    private val sessions = CopyOnWriteArrayList<Session>()
    private val ids = AtomicInteger()
    private val timer = Executors.newScheduledThreadPool(2) { r -> Thread(r, "fake-manager").also { it.isDaemon = true } }

    fun addGame(id: String, state: GameState = GameState.STOPPED, kind: GameKind = GameKind.MINECRAFT) {
        games[id] = GameInfo(GameId(id), kind, state)
    }

    /** The manager's side of every open connection goes away. */
    fun drop() {
        val all = sessions.toList()
        sessions.clear()
        all.forEach { it.listener.onClose() }
    }

    override fun close() {
        timer.shutdownNow()
    }

    override suspend fun connect(url: String, listener: ManagerListener): ManagerSocket {
        connects.incrementAndGet()
        return Session(listener).also { sessions += it }
    }

    private fun deliver(session: Session, message: Message, delay: Long) {
        val frame = Envelope(MsgId("m-${ids.incrementAndGet()}"), ClientName(MANAGER_NAME_FOR_TESTS), message).encode()
        timer.schedule({ session.listener.onText(frame) }, delay, TimeUnit.MILLISECONDS)
    }

    private inner class Session(val listener: ManagerListener) : ManagerSocket {
        override suspend fun send(text: String) {
            val env = Envelope.decode(text) // the client's frames must satisfy the real codec
            val m = env.message
            if (m is Message.HelloMsg) return hello(env, m.body)
            if (silent) return
            if (m is Message.MyDataMsg) gate?.await()
            val answer = answer(env.id, m) ?: return
            deliver(this, answer, delayMs(m))
        }

        override fun close() {}

        private fun hello(env: Envelope, h: Hello) {
            hellos += h
            if (h.token.expose() != TEST_TOKEN || h.kind != ClientKind.WEB) {
                deliver(this, Message.Error(ErrorMsg(ErrorCode.AUTH_FAILED, Text.of(100, "no"), null)), 0)
                timer.schedule({ listener.onClose() }, 50, TimeUnit.MILLISECONDS)
                return
            }
            if (noWelcome) return
            deliver(this, Message.WelcomeMsg(Welcome(h.capabilities, 30)), 0)
            deliver(this, Message.PingMsg(Ping(1)), 10)
        }
    }

    private fun notFound(id: MsgId) = Message.Error(ErrorMsg(ErrorCode.NOT_FOUND, Text.of(100, "unknown game"), id))

    private fun answer(id: MsgId, m: Message): Message? = when (m) {
        is Message.GamesListMsg -> Message.GamesMsg(Games(games.values.toList()))
        is Message.ServerControlMsg -> {
            val game = m.body.game.value
            val info = games[game]
            if (info == null) notFound(id)
            else if (m.body.action != ControlAction.STATUS && failControl) {
                Message.ServerStatusMsg(ServerStatus(m.body.game, GameState.UNKNOWN, null, null, id, Text.of(100, "systemctl failed")))
            } else {
                val state = when (m.body.action) {
                    ControlAction.START -> GameState.STARTING
                    ControlAction.STOP -> GameState.STOPPING
                    ControlAction.RESTART -> GameState.STARTING
                    ControlAction.STATUS -> info.state
                }
                if (m.body.action != ControlAction.STATUS) {
                    controls += game to m.body.action
                    games[game] = info.copy(state = state)
                }
                Message.ServerStatusMsg(ServerStatus(m.body.game, state, 2, 20, id, null))
            }
        }
        is Message.LogTailMsg -> logs[m.body.game.value]?.let { lines ->
            Message.LogLinesMsg(LogLines(m.body.game, lines.takeLast(m.body.lines).map { Text.of(2000, it) }))
        } ?: notFound(id)
        is Message.LinkConfirmMsg -> {
            confirms += m.body.discord.value.toLong() to m.body.code.value
            Message.LinkResultMsg(LinkResult(id, validCodes.remove(m.body.code.value), null, null))
        }
        is Message.LinkRemoveMsg -> {
            val d = m.body.discord.value.toLong()
            if (removeForbidden) return Message.Error(ErrorMsg(ErrorCode.FORBIDDEN, Text.of(100, "sanction"), id))
            val had = links[d].orEmpty().any { it.platform == m.body.platform && it.account.value == m.body.account.value }
            removals += Triple(d, m.body.platform, m.body.account.value)
            if (m.body.account.value in sanctioned) Message.Error(ErrorMsg(ErrorCode.FORBIDDEN, Text.of(100, "not allowed right now"), id))
            else if (!had) notFound(id) else {
                links[d] = links[d].orEmpty().filterNot { it.platform == m.body.platform && it.account.value == m.body.account.value }
                Message.LinkResultMsg(LinkResult(id, true, null, null))
            }
        }
        is Message.MyDataMsg -> {
            val d = m.body.discord.value.toLong()
            myDataFor += d
            Message.MyDataResultMsg(MyDataResult(links[d].orEmpty(), emptyList()))
        }
        is Message.PingMsg, is Message.PongMsg -> null
        else -> null
    }

    fun link(discord: Long, platform: LinkPlatform, account: String, at: Long = 1_700_000_000) {
        links[discord] = links[discord].orEmpty() + MyLink(platform, Line.of(64, account), at)
    }
}

private const val MANAGER_NAME_FOR_TESTS = net.polarsystems.proto.MANAGER_NAME
