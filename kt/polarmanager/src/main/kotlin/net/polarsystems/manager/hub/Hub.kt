package net.polarsystems.manager.hub

import net.polarsystems.manager.app.now
import net.polarsystems.manager.config.MANAGER_TUNING
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import net.polarsystems.manager.auth.ClientInfo
import net.polarsystems.manager.auth.Clients
import net.polarsystems.manager.db.Account
import net.polarsystems.manager.db.LINK_CODE_TTL_SECS
import net.polarsystems.manager.db.LinkError
import net.polarsystems.manager.db.NewModeration
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.ControlException
import net.polarsystems.manager.config.GameKind as ConfigGameKind
import net.polarsystems.manager.games.GameManager
import net.polarsystems.manager.games.JournalReader
import net.polarsystems.manager.games.JournalctlReader
import net.polarsystems.manager.games.mask
import net.polarsystems.manager.games.stripAnsi
import net.polarsystems.manager.games.SuperviseEvent
import net.polarsystems.manager.ratelimit.RateLimits
import net.polarsystems.manager.scan.ChatScanner
import net.polarsystems.proto.Capability
import net.polarsystems.proto.GameEvent
import net.polarsystems.proto.typeName
import net.polarsystems.proto.Chat
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.ConsoleCommand
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.DiscordId
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.ErrorCode
import net.polarsystems.proto.ErrorMsg
import net.polarsystems.proto.FieldError
import net.polarsystems.proto.EncodeTooLargeException
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameInfo
import net.polarsystems.proto.GameKind
import net.polarsystems.proto.GameState
import net.polarsystems.proto.Identity
import net.polarsystems.proto.Issuer
import net.polarsystems.proto.Line
import net.polarsystems.proto.LinkCode
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.proto.LinkConfirm
import net.polarsystems.proto.LinkResult
import net.polarsystems.proto.LogLines
import net.polarsystems.proto.Games
import net.polarsystems.proto.MANAGER_NAME
import net.polarsystems.proto.MAX_LIST_LEN
import net.polarsystems.proto.MAX_LOG_LINE_CHARS
import net.polarsystems.proto.MAX_MESSAGE_CHARS
import net.polarsystems.proto.MAX_NAME_CHARS
import net.polarsystems.proto.MAX_REASON_CHARS as MAX_REASON
import net.polarsystems.proto.Message
import net.polarsystems.proto.ModAction
import net.polarsystems.proto.Moderation
import net.polarsystems.proto.ModerationResult
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.MyDataResult
import net.polarsystems.proto.MyLink
import net.polarsystems.proto.MyModeration
import net.polarsystems.proto.Origin
import net.polarsystems.proto.Ping
import net.polarsystems.proto.Presence
import net.polarsystems.proto.RanksUpdate
import net.polarsystems.proto.ScanReport
import net.polarsystems.proto.ServerStatus
import net.polarsystems.manager.games.CreateRefused
import net.polarsystems.manager.games.CreateRequest
import net.polarsystems.manager.games.GameFacts
import net.polarsystems.manager.games.SetRequest
import net.polarsystems.manager.games.channelOf
import net.polarsystems.manager.games.iconHash
import net.polarsystems.manager.games.mask
import net.polarsystems.manager.games.normalizeIcon
import net.polarsystems.proto.Text
import net.polarsystems.proto.Required
import net.polarsystems.proto.allowedWith
import net.polarsystems.proto.requiredCapability
import net.polarsystems.proto.typeName
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong

// The event bus (Rust `hub.rs`): connected clients (WebSocket sessions and PolarScript's poll queues) and the routing
// of every protocol message between them, the database, the scanner and the game servers. Every inbound message has
// been authenticated and rate limited by its transport; here it is checked against the client's capabilities, its
// platform (`origin`) and its game server, then handled. The manager is the sender of everything it delivers
// (`from = "polarmanager"`, fresh id); replies carry the request's id as `ref_id`.

/** Outbound buffer per WebSocket client; a client this far behind loses messages. */
val SESSION_BUFFER: Int get() = MANAGER_TUNING["limits.session_buffer"].toInt()
/** Most queued commands per PolarScript client (oldest dropped first). */
val QUEUE_CAP: Int get() = MANAGER_TUNING["limits.queue_cap"].toInt()
/** A PolarScript client that has not polled for this long is considered gone. */
val QUEUE_IDLE_SECS: Long get() = MANAGER_TUNING["limits.queue_idle_secs"]
private val LINK_FAILS_PER_USER: Int get() = MANAGER_TUNING["links.fails_per_user"].toInt()
private val LINK_FAIL_WINDOW_SECS: Long get() = MANAGER_TUNING["links.fail_window_secs"]
private const val PENDING_CONSOLE_CAP = 256
private const val PENDING_CONSOLE_SECS = 600L
private const val SAVE_REQUESTS_CAP = 8
private const val SAVE_REQUEST_SECS = 600L

/** Where a save request stands, as the shim's `save_status` reports it. */
enum class SaveStatus(val wire: String) { PENDING("pending"), OK("ok"), FAILED("failed"), UNKNOWN("unknown") }

private class SaveRequest(val id: MsgId, var sent: Boolean, var result: Boolean?, val at: Long)

/** A PolarScript client's poll queue. */
class PollQueue {
    private val q = ArrayDeque<Envelope>()
    /** Takes at most [max] queued messages, oldest first. */
    fun drain(max: Int = Int.MAX_VALUE): List<Envelope> = synchronized(q) { List(minOf(max, q.size)) { q.removeFirst() } }
    internal fun push(env: Envelope): Boolean = synchronized(q) {
        val dropped = q.size >= QUEUE_CAP
        if (dropped) q.removeFirst()
        q.addLast(env)
        dropped
    }
    val size: Int get() = synchronized(q) { q.size }
}

private sealed interface Sink {
    class Ws(val channel: Channel<Envelope>) : Sink
    class Queue(val queue: PollQueue) : Sink
}

private class Session(val connId: Long, val info: ClientInfo, val sink: Sink, var lastSeen: Long) {
    val isGameClient get() = info.kind == ClientKind.POLARCRAFT || info.kind == ClientKind.POLARSCRIPT
    val isDiscordSide get() = info.kind == ClientKind.BOT || info.kind == ClientKind.ADMIN

    /** A Discord-side client that holds [cap]: what a paired bot is sent is limited to what its manager owner granted. */
    fun gets(cap: Capability) = isDiscordSide && cap in info.capabilities
}

private class PendingConsole(val issuer: ClientName, val issuerId: MsgId, val host: ClientName, val game: GameId, val at: Long)

/** Why a message was refused; sent back as an `error` with the request's id. */
private class Refusal(val code: ErrorCode, message: String) : Exception(message)

private fun text(s: String, max: Int = MAX_MESSAGE_CHARS) = Text.lossy(max, s)

val MANAGER: ClientName = ClientName(MANAGER_NAME)

class Hub(
    val store: Store,
    val scanner: ChatScanner,
    val games: GameManager,
    val clients: Clients,
    val heartbeatSecs: Long,
    val journal: JournalReader = JournalctlReader(),
    /** Creates new game servers (`server_create`); `null`: not set up on this machine. */
    val creator: net.polarsystems.manager.games.GameCreator? = null,
    /** Debug mode on from the config (`[log] debug`). */
    private val debugConfig: Boolean = false,
    /** `polarmanager debug on` creates this file, `off` removes it; checked every few seconds. */
    private val debugFlag: java.nio.file.Path? = null,
    /** Record every request and its result in the event log (on in the running manager). */
    private val logRequests: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(Hub::class.java)
    val limits = RateLimits()
    private val sessions = HashMap<ClientName, Session>()
    private val nextMsg = AtomicLong(1)
    private val nextConn = AtomicLong(1)
    private val pendingConsole = HashMap<MsgId, PendingConsole>()
    private val linkPerUser = HashMap<DiscordId, Pair<Int, Long>>()
    private val saves = HashMap<GameId, MutableList<SaveRequest>>()

    // `m` + decimal digits always matches the MsgId pattern.
    private fun newId() = MsgId("m${nextMsg.getAndIncrement()}")

    private fun envelope(message: Message) = Envelope(newId(), MANAGER, message)

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private val lastConnEvent = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The event log (`polarmanager log`): one line in the audit log, secrets masked, at most 500 characters. Never fails the caller.
     */
    suspend fun recordEvent(client: String, origin: Origin, action: String, game: GameId?, detail: String, now: Long = now()) {
        // A client that keeps reconnecting (two instances with one token, a crash loop) is logged once a minute, not twice per cycle.
        if (action.startsWith("client_") && now - (lastConnEvent.put("$client/$action", now) ?: 0L) < 60) return
        try {
            io { store.audit(client, origin, action, game, truncateEvent(net.polarsystems.manager.games.mask(detail)), now) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.error("could not write the event log error={}", e.toString())
        }
    }

    @Volatile private var debugOn = debugConfig
    @Volatile private var debugCheckedMs = 0L
    private val eventBuckets = HashMap<ClientName, net.polarsystems.manager.ratelimit.TokenBucket>()
    private val debugRows = java.util.concurrent.atomic.AtomicInteger()

    /** Whether debug mode is on (config, or the flag file `polarmanager debug on` made). */
    fun debugEnabled(): Boolean {
        val t = System.currentTimeMillis()
        if (t - debugCheckedMs > 5_000) { debugCheckedMs = t; debugOn = debugConfig || (debugFlag != null && java.nio.file.Files.exists(debugFlag)) }
        return debugOn
    }

    /** Debug mode only: one `debug_<action>` entry (masked, 500 characters, kept 24 hours, 100000 entries at most). */
    suspend fun debug(client: String, action: String, game: GameId?, detail: String) {
        if (!debugEnabled()) return
        try {
            io {
                store.audit(client, Origin.MANAGER, "debug_$action", game, truncateEvent(net.polarsystems.manager.games.mask(detail)), now())
                if (debugRows.incrementAndGet() % 5000 == 0) store.purgeDebug(now())
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.error("could not write the debug log error={}", e.toString())
        }
    }

    /** Debug mode: a protocol frame ([dir] `in`/`out`). Chat text and secret commands are replaced by their length. */
    suspend fun debugFrame(client: ClientInfo, dir: String, message: Message, raw: String) {
        if (!debugEnabled()) return
        val hide = (message is Message.ChatMsg && MANAGER_TUNING["events.chat"] != 1L) || message is Message.LogLinesMsg || message is Message.ConsoleOutputMsg ||
            message is Message.LinkCodeMsg || message is Message.LinkConfirmMsg || message is Message.MyDataResultMsg ||
            (message is Message.ConsoleCommandMsg && net.polarsystems.manager.games.isSecretCommand(message.body.command.value)) ||
            (message is Message.GameEventMsg && message.body.kind.value.trim().equals("command", true) && net.polarsystems.manager.games.isSecretCommand(message.body.text.value.removePrefix("/")))
        debug(client.name.value, "frame_$dir", client.game, if (message is Message.HelloMsg) "hello" else if (hide) "${message.typeName} [hidden, ${raw.length} bytes]" else raw)
    }

    /** Registers a WebSocket session, replacing (and so disconnecting) an earlier one of the same client. */
    fun register(info: ClientInfo, now: Long): Pair<Long, Channel<Envelope>> {
        val channel = Channel<Envelope>(SESSION_BUFFER)
        val connId = nextConn.getAndIncrement()
        val replaced = synchronized(sessions) { sessions.put(info.name, Session(connId, info, Sink.Ws(channel), now)) }
        if (replaced != null) {
            log.info("replaced an older connection of this client client={}", info.name)
            (replaced.sink as? Sink.Ws)?.channel?.close()
        }
        return connId to channel
    }

    /** Removes the session if it is still connection [connId]. */
    fun unregister(name: ClientName, connId: Long) = synchronized(sessions) {
        if (sessions[name]?.connId == connId) sessions.remove(name)
    }

    /** The poll queue of a PolarScript client, created on its first poll. */
    fun queueSession(info: ClientInfo, now: Long): PollQueue = synchronized(sessions) {
        val s = sessions[info.name]
        if (s != null) {
            s.lastSeen = now
            (s.sink as? Sink.Queue)?.let { return it.queue }
        }
        val q = PollQueue()
        sessions[info.name] = Session(nextConn.getAndIncrement(), info, Sink.Queue(q), now)
        q
    }

    val sessionCount: Int get() = synchronized(sessions) { sessions.size }
    fun isConnected(name: ClientName) = synchronized(sessions) { name in sessions }

    private fun deliver(sink: Sink, env: Envelope, to: ClientName) {
        when (sink) {
            is Sink.Ws -> if (sink.channel.trySend(env).isFailure) log.warn("client is not keeping up; message dropped client={}", to)
            is Sink.Queue -> if (sink.queue.push(env)) log.warn("poll queue full; oldest command dropped client={}", to)
        }
    }

    /** Sends [message] to one client, if connected. */
    fun sendTo(to: ClientName, message: Message) {
        synchronized(sessions) { sessions[to]?.let { deliver(it.sink, envelope(forClient(message, it.info)), to) } }
    }

    /** A 0.7 bot's strict decoder refuses the 0.8 `server_status` fields: send it only the old ones. */
    private fun forClient(m: Message, info: ClientInfo): Message =
        if (info.modern || m !is Message.ServerStatusMsg) m else m.copy(body = m.body.run { ServerStatus(game, state, players, maxPlayers, refId, message) })

    private fun broadcast(message: Message, except: ClientName?, filter: (Session) -> Boolean) = synchronized(sessions) {
        for ((name, s) in sessions) {
            if (name == except || !filter(s)) continue
            deliver(s.sink, envelope(forClient(message, s.info)), name)
        }
    }

    private fun error(to: ClientName, code: ErrorCode, message: String, refId: MsgId?) =
        sendTo(to, Message.Error(ErrorMsg(code, text(message), refId)))

    /** Answers a frame that could not be decoded. */
    fun reject(to: ClientName, code: ErrorCode, message: String) = error(to, code, message, null)

    /** Routes one message from an authenticated client; [client] carries the *granted* capabilities. */
    suspend fun handle(client: ClientInfo, env: Envelope, now: Long) {
        val name = client.name
        if (env.from != name) return error(name, ErrorCode.FORBIDDEN, "`from` is not this client", env.id)
        if (!env.message.allowedWith(client.capabilities)) {
            log.warn("message without capability refused client={} kind={}", name, env.message.typeName)
            if (logRequests) recordEvent(name.value, Origin.forKind(client.kind), "request_refused", client.game, "${env.message.typeName} forbidden: missing capability", now)
            val need = (env.message.requiredCapability as? Required.Cap)?.capability?.wire?.let { " (the client needs the `$it` capability; link the bot again with --grant)" }.orEmpty()
            return error(name, ErrorCode.FORBIDDEN, "not allowed to send `${env.message.typeName}`$need", env.id)
        }
        client.game?.let { games.heartbeat(it, now) }
        val type = env.message.typeName
        try {
            dispatch(client, env.id, env.message, now)
            if (logRequests && type !in QUIET_REQUESTS) recordEvent(name.value, Origin.forKind(client.kind), "request", client.game, "$type ok", now)
        } catch (r: Refusal) {
            if (logRequests) recordEvent(name.value, Origin.forKind(client.kind), "request_refused", client.game, "$type ${r.code.wire}: ${r.message.orEmpty()}", now)
            error(name, r.code, r.message.orEmpty(), env.id)
        }
    }

    private fun internal(e: Exception): Refusal {
        log.error("internal error while handling a message error={}", e.toString())
        return Refusal(ErrorCode.INTERNAL, "internal error")
    }

    private suspend fun <T> db(block: () -> T): T = try {
        io(block)
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        throw internal(e)
    }

    private suspend fun dispatch(client: ClientInfo, id: MsgId, message: Message, now: Long) {
        val name = client.name
        when (message) {
            is Message.PingMsg -> sendTo(name, Message.PongMsg(message.body))
            is Message.PongMsg -> {}
            is Message.Error -> log.warn("client reported an error client={} code={} message={}", name, message.body.code, message.body.message)
            is Message.ChatMsg -> onChat(client, id, message.body, now)
            is Message.PlayerJoin -> onPresence(client, message.body, true, now)
            is Message.PlayerLeave -> onPresence(client, message.body, false, now)
            is Message.GameEventMsg -> onGameEvent(client, message.body, now)
            is Message.ModerationMsg -> onModeration(client, id, message.body, now)
            is Message.LinkRequestMsg -> {
                val r = message.body
                val game = ownGame(client, r.game)
                val account = platformAccount(client, r.player)
                val code = db { store.createLinkCode(account, r.name.value, game, name.value, now) }
                sendTo(name, Message.LinkCodeMsg(LinkCode(id, r.player, code, LINK_CODE_TTL_SECS)))
            }
            is Message.LinkConfirmMsg -> onLinkConfirm(client, id, message.body, now)
            is Message.UnlinkMsg -> {
                val accounts = Account.all(message.body.account)
                val a = accounts.singleOrNull()
                val ok = a != null && when (client.kind) {
                    ClientKind.BOT -> a is Account.Discord
                    ClientKind.POLARCRAFT -> a is Account.Minecraft
                    ClientKind.POLARSCRIPT -> a is Account.Steam
                    ClientKind.ADMIN, ClientKind.WEB -> false
                }
                if (!ok) throw Refusal(ErrorCode.FORBIDDEN, "a client may only unlink one account of its own platform")
                val before = expand(a!!)
                val existed = db { store.unlink(a) }
                // A Discord unlink: the games get the person without the Discord part (no ranks, and PolarBridge shows /verify again). A game's own unlink needs no push.
                if (existed && a is Account.Discord) pushRanks(before.copy(discord = null))
                log.info("account unlinked client={} platform={}", name, a!!.platform)
                sendTo(name, Message.LinkResultMsg(LinkResult(id, existed, null, if (existed) null else text("this account was not linked"))))
            }
            is Message.RanksUpdateMsg -> {
                val r = message.body
                val discord = r.identity.discord ?: throw Refusal(ErrorCode.BAD_REQUEST, "ranks_update needs a Discord account")
                // Kept per sending link: another Discord server's bot sending its (maybe empty) list must not wipe this one's.
                val identity = db { store.setRanks(discord, r.ranks.map { it.value }, name.value, now) }
                pushRanks(identity)
            }
            is Message.ServerControlMsg -> {
                val c = message.body
                if (games.config(c.game) == null) throw Refusal(ErrorCode.NOT_FOUND, "unknown game")
                if (c.action != ControlAction.STATUS) {
                    log.info("server control client={} game={} action={}", name, c.game, c.action)
                    try {
                        io { store.audit(name.value, Origin.forKind(client.kind), "server_control", c.game, c.action.wire, now) }
                    } catch (e: Exception) {
                        log.error("could not write the audit log error={}", e.toString())
                    }
                }
                val (state, msg) = try {
                    games.control(c.game, c.action, now) to null
                } catch (e: ControlException) {
                    log.error("server control failed game={} error={}", c.game, e.message)
                    GameState.UNKNOWN to text(e.message.orEmpty())
                }
                sendTo(name, Message.ServerStatusMsg(withFacts(ServerStatus(c.game, state, null, null, id, msg))))
            }
            is Message.ServerCreateMsg -> {
                val c = message.body
                val who = issuerText(c.issuer)
                var created = c.game
                val reply = try {
                    val creator = creator ?: throw CreateRefused("creating servers is not set up on this machine (see docs: Game servers)")
                    if (c.memoryGb > 16) throw CreateRefused("a server created from Discord may have at most 16G of memory")
                    val channel = c.channel?.value ?: "stable"
                    // Pressing the Discord confirm button is the EULA acceptance; the audit entry records who pressed it.
                    io {
                        val icon = c.icon?.let { normalizeIcon(decodeIcon(it.value)) }
                        val newId = creator.submit(CreateRequest(c.game.value, c.version.value, c.memoryGb.toInt(), null, channel, icon), "${name.value}:$who", eulaAccepted = true)
                        created = GameId(newId)
                        store.audit(name.value, Origin.forKind(client.kind), "server_create", created, truncateEvent(mask("${c.type.wire} ${c.version.value} ${c.memoryGb}G channel $channel${if (icon != null) " icon" else ""} by $who; EULA accepted")), now)
                    }
                    log.info("server create client={} game={}", name, created)
                    GameState.STARTING to text("creating: a few minutes (Paper download, first start); the manager restarts once when it is registered. Watch /server status.")
                } catch (e: CreateRefused) {
                    GameState.UNKNOWN to text(e.message.orEmpty())
                }
                sendTo(name, Message.ServerStatusMsg(withFacts(ServerStatus(created, reply.first, null, null, id, reply.second))))
            }
            is Message.ServerSetMsg -> {
                val c = message.body
                val reply = try {
                    val creator = creator ?: throw CreateRefused("changing servers is not set up on this machine (see docs: Game servers)")
                    io {
                        val newId = creator.submitSet(SetRequest(c.game.value, c.version?.value, c.channel?.value), "${name.value}:${issuerText(c.issuer)}")
                        store.audit(name.value, Origin.forKind(client.kind), "server_set", c.game, truncateEvent(mask(listOfNotNull(c.version?.let { "version ${it.value}" }, c.channel?.let { "channel ${it.value}" }, newId.takeIf { it != c.game.value }?.let { "now $it" }).joinToString(", ") + " by ${issuerText(c.issuer)}")), now)
                    }
                    log.info("server set client={} game={}", name, c.game)
                    GameState.STARTING to text("starting")
                } catch (e: CreateRefused) {
                    GameState.UNKNOWN to text(e.message.orEmpty())
                }
                // `channel` of the answer is the channel the server is going to: a different one means the id changes (see idFor).
                val target = c.channel?.takeIf { reply.first == GameState.STARTING }
                sendTo(name, Message.ServerStatusMsg(withFacts(ServerStatus(c.game, reply.first, null, null, id, reply.second, channel = target), keepChannel = target != null)))
            }
            is Message.ServerIconMsg -> {
                val c = message.body
                var hash: String? = null
                val msg = try {
                    val creator = creator ?: throw CreateRefused("changing servers is not set up on this machine (see docs: Game servers)")
                    io {
                        val png = normalizeIcon(decodeIcon(c.png.value))
                        hash = iconHash(png)
                        creator.submitSet(SetRequest(c.game.value, icon = png), "${name.value}:${issuerText(c.issuer)}")
                        store.audit(name.value, Origin.forKind(client.kind), "server_icon", c.game, truncateEvent("icon $hash by ${issuerText(c.issuer)}"), now)
                    }
                    log.info("server icon client={} game={}", name, c.game)
                    null
                } catch (e: CreateRefused) {
                    hash = null
                    text(e.message.orEmpty())
                }
                val state = if (msg == null) runCatching { games.control(c.game, ControlAction.STATUS, now) }.getOrDefault(GameState.UNKNOWN) else GameState.UNKNOWN
                sendTo(name, Message.ServerStatusMsg(withFacts(ServerStatus(c.game, state, null, null, id, msg, iconHash = hash?.let { Line.of(32, it) }))))
            }
            is Message.ServerAddressMsg -> {
                val c = message.body
                val addr = c.address?.value?.takeIf { it.isNotEmpty() }
                val msg = try {
                    val creator = creator ?: throw CreateRefused("changing servers is not set up on this machine (see docs: Game servers)")
                    io {
                        creator.setAddress(c.game.value, addr)
                        store.audit(name.value, Origin.forKind(client.kind), "server_address", c.game, truncateEvent("address ${addr ?: "none"} by ${issuerText(c.issuer)}"), now)
                    }
                    log.info("server address client={} game={}", name, c.game)
                    null
                } catch (e: CreateRefused) {
                    text(e.message.orEmpty())
                }
                val state = runCatching { games.control(c.game, ControlAction.STATUS, now) }.getOrDefault(GameState.UNKNOWN)
                sendTo(name, Message.ServerStatusMsg(withFacts(ServerStatus(c.game, if (msg == null) state else GameState.UNKNOWN, null, null, id, msg))))
            }
            is Message.ServerStatusMsg -> {
                ownGame(client, message.body.game)
                broadcast(Message.ServerStatusMsg(withFacts(message.body.copy(refId = null))), name) { it.gets(Capability.CHAT) }
            }
            is Message.ConsoleCommandMsg -> onConsoleCommand(client, id, message.body, now)
            is Message.ConsoleOutputMsg -> {
                val o = message.body
                ownGame(client, o.game)
                val pending = synchronized(pendingConsole) {
                    // Only the server the command was sent to may answer it.
                    pendingConsole[o.refId]?.takeIf { it.host == name && it.game == o.game }?.also { pendingConsole.remove(o.refId) }
                }
                if (pending != null) {
                    sendTo(pending.issuer, Message.ConsoleOutputMsg(o.copy(refId = pending.issuerId)))
                } else {
                    log.debug("console output for no pending command client={}", name)
                }
            }
            is Message.GamesListMsg -> {
                val rows = games.overview().map { (c, state) -> GameInfo(c.id, if (c.kind == ConfigGameKind.MINECRAFT) GameKind.MINECRAFT else GameKind.STORMWORKS, state) }
                sendTo(name, Message.GamesMsg(Games(rows.take(MAX_LIST_LEN))))
            }
            is Message.LogTailMsg -> {
                if (client.kind != ClientKind.WEB) throw Refusal(ErrorCode.FORBIDDEN, "only the web client may read game logs") // the bot holds server_read for games_list only
                val t = message.body
                val config = games.config(t.game) ?: throw Refusal(ErrorCode.NOT_FOUND, "unknown game")
                val raw = try {
                    journal.tail(config.unitName, t.lines)
                } catch (e: ControlException) {
                    log.error("could not read the game log game={} error={}", t.game, e.message)
                    throw Refusal(ErrorCode.INTERNAL, "could not read the log")
                }
                // Masked again here, whatever the reader did; control characters can't go on the wire.
                val lines = raw.takeLast(t.lines).map { Text.lossy(MAX_LOG_LINE_CHARS, mask(stripAnsi(it))) }
                sendTo(name, Message.LogLinesMsg(LogLines(t.game, fitFrame(lines) { Message.LogLinesMsg(LogLines(t.game, it)) })))
            }
            is Message.LinkRemoveMsg -> {
                val r = message.body
                allowDiscord(client, r.discord, "link_remove", now)
                val account = Account.parse(if (r.platform == LinkPlatform.MINECRAFT) "minecraft" else "steam", r.account.value)
                    ?: throw Refusal(ErrorCode.BAD_REQUEST, "invalid account")
                val owner = Account.Discord(r.discord)
                when (db { store.removeLink(owner, account, name.value, Origin.forKind(client.kind), now) }) {
                    Store.RemoveResult.REMOVED -> {}
                    Store.RemoveResult.NOT_FOUND -> throw Refusal(ErrorCode.NOT_FOUND, "that account is not linked to this person")
                    Store.RemoveResult.SANCTIONED -> {
                        log.warn("link removal refused: sanction in force client={}", name)
                        throw Refusal(ErrorCode.FORBIDDEN, "not allowed right now")
                    }
                }
                log.info("link removed client={} platform={}", name, account.platform)
                pushRanks(account.intoIdentity()) // the games drop that account's verified state
                sendTo(name, Message.LinkResultMsg(LinkResult(id, true, expand(owner), null)))
            }
            is Message.MyDataMsg -> {
                allowDiscord(client, message.body.discord, "my_data", now)
                val owner = Account.Discord(message.body.discord)
                val (links, history) = db { store.linksOf(owner) to store.history(owner) }
                val myLinks = links.mapNotNull { l ->
                    val platform = when (l.account) {
                        is Account.Minecraft -> LinkPlatform.MINECRAFT
                        is Account.Steam -> LinkPlatform.STORMWORKS
                        is Account.Discord -> return@mapNotNull null
                    }
                    MyLink(platform, Line.of(MAX_NAME_CHARS, l.account.id), l.linkedAt)
                }.take(MAX_LIST_LEN)
                // The newest records that fit; each is the person's own data, reason included.
                val mods = history.map { MyModeration(it.action, Text.lossy(MAX_REASON, it.reason), it.createdAt, it.expiresAt) }.takeLast(MAX_LIST_LEN)
                sendTo(name, Message.MyDataResultMsg(MyDataResult(myLinks, fitFrame(mods) { Message.MyDataResultMsg(MyDataResult(myLinks, it)) })))
            }
            // `allowedWith` rejects every manager → client type.
            is Message.HelloMsg, is Message.WelcomeMsg, is Message.ScanReportMsg, is Message.ModerationResultMsg,
            is Message.LinkCodeMsg, is Message.LinkResultMsg, is Message.GamesMsg, is Message.LogLinesMsg,
            is Message.MyDataResultMsg -> {}
        }
    }

    /** A client limited to certain Discord ids (the testing site) is refused, and audited, for any other. */
    private suspend fun allowDiscord(client: ClientInfo, discord: DiscordId, what: String, now: Long) {
        val allowed = client.allowedDiscordIds ?: return
        if (discord in allowed) return
        log.warn("web client refused for a Discord id outside its list client={} type={}", client.name, what)
        try {
            io { store.audit(client.name.value, Origin.forKind(client.kind), "web_denied", null, "$what for discord:$discord", now) }
        } catch (e: Exception) {
            log.error("could not write the audit log error={}", e.toString())
        }
        throw Refusal(ErrorCode.FORBIDDEN, "not allowed")
    }

    /** The longest suffix of [items] whose message ([make]) still fits one frame (the oldest entries are dropped first). */
    private fun <T> fitFrame(items: List<T>, make: (List<T>) -> Message): List<T> {
        var rest = items
        while (rest.isNotEmpty()) {
            try {
                Envelope(MsgId("m".repeat(64)), MANAGER, make(rest)).encode()
                return rest
            } catch (_: EncodeTooLargeException) {
                rest = rest.drop(maxOf(1, rest.size / 4))
            }
        }
        return rest
    }

    /** The game a game client may talk about: its own. Discord-side clients may name any configured game. */
    private fun issuerText(i: Issuer) = "${i.name.value}${i.identity?.discord?.let { " discord:${it.value}" } ?: ""}"

    /** Base64 from Discord; anything else is a refusal the user can read. */
    private fun decodeIcon(b64: String): ByteArray = try {
        java.util.Base64.getDecoder().decode(b64)
    } catch (_: IllegalArgumentException) {
        throw CreateRefused("the icon is not valid base64")
    }

    /** Fills what the manager knows and the sender left out: channel (from the id), Paper version, icon hash (the helper's files) and the join address. */
    private fun withFacts(s: ServerStatus, keepChannel: Boolean = false): ServerStatus {
        val f = creator?.facts(s.game.value) ?: GameFacts(channelOf(s.game.value), null, null)
        return s.copy(
            channel = if (keepChannel) s.channel else s.channel ?: Line.of(32, f.channel),
            version = s.version ?: f.version?.let { Line.of(32, it) },
            iconHash = s.iconHash ?: f.iconHash?.let { Line.of(32, it) },
            address = s.address ?: f.address?.let { Line.of(64, it) },
        )
    }

    private fun ownGame(client: ClientInfo, game: GameId?): GameId {
        val own = client.game
        return when {
            own != null && (game == null || game == own) -> own
            own != null -> throw Refusal(ErrorCode.FORBIDDEN, "a game client may only act on its own server")
            game != null && games.config(game) != null -> game
            else -> throw Refusal(ErrorCode.NOT_FOUND, "unknown game")
        }
    }

    private fun checkOrigin(client: ClientInfo, origin: Origin) {
        val want = Origin.forKind(client.kind)
        if (origin != want) throw Refusal(ErrorCode.FORBIDDEN, "origin must be `${want.wire}`")
    }

    private suspend fun expand(account: Account): Identity = try {
        io { store.expand(account) }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        log.error("identity lookup failed error={}", e.toString())
        account.intoIdentity()
    }

    private suspend fun onChat(client: ClientInfo, id: MsgId, chat: Chat, now: Long) {
        checkOrigin(client, chat.origin)
        val fromGame = client.game != null
        val game = if (fromGame || chat.game != null) ownGame(client, chat.game) else null
        val author = Account.primary(chat.author) ?: throw Refusal(ErrorCode.BAD_REQUEST, "author is empty")
        val authorOk = when (client.kind) {
            ClientKind.BOT -> author is Account.Discord
            ClientKind.POLARCRAFT -> author is Account.Minecraft
            ClientKind.POLARSCRIPT -> author is Account.Steam
            ClientKind.ADMIN -> true
            ClientKind.WEB -> false
        }
        if (!authorOk) throw Refusal(ErrorCode.FORBIDDEN, "author must be an account of this client's platform")
        val channel = game?.value ?: "discord"
        val flagged = scanner.check(channel, author.id, chat.text.value, now)
        if (flagged != null) {
            log.warn("relayed chat blocked by the scanner client={} score={}", client.name, flagged.score)
            val signals = flagged.signals.mapNotNull { s -> try { Line.of(64, s) } catch (_: FieldError) { null } }.take(MAX_LIST_LEN)
            val report = ScanReport(chat.origin, game, expand(author), chat.authorName, chat.text, minOf(flagged.score, 100), signals)
            broadcast(Message.ScanReportMsg(report), null) { it.gets(Capability.MODERATE) }
            if (!fromGame) error(client.name, ErrorCode.FORBIDDEN, "blocked by the scanner", id)
            return
        }
        val relayed = Message.ChatMsg(chat.copy(author = expand(author), game = game))
        if (MANAGER_TUNING["events.chat"] == 1L) recordEvent(client.name.value, chat.origin, "chat", game, "${chat.authorName}: ${chat.text}", now)
        if (fromGame) {
            broadcast(relayed, client.name) { it.gets(Capability.CHAT) }
        } else {
            broadcast(relayed, client.name) { it.isGameClient && (game == null || it.info.game == game) }
        }
    }

    /** The ranks a game gets for [account]: the person's Discord ranks, plus (Minecraft only) the ones the owner gave this name on [game] with `server admin`. */
    private suspend fun ranksOf(account: Account, kind: ClientKind, game: GameId, name: String?): List<String> =
        db { (store.ranks(account) + if (kind == ClientKind.POLARCRAFT && name != null) store.serverRanks(game.value, name) else emptyList()).distinct().sorted() }

    /** A removed link's ranks go with it; the games hear the new ranks of everyone it had ranked. */
    suspend fun dropRanks(source: String) {
        for (d in io { store.dropRankSource(source) }) pushRanks(expand(Account.Discord(d)))
    }

    /** Tells every connected game the current ranks of [identity] (after the Discord side changed them). */
    private suspend fun pushRanks(identity: Identity) {
        val account = Account.primary(identity) ?: return
        val targets = synchronized(sessions) { sessions.filter { it.value.isGameClient }.map { it.key to it.value.info } }
        for ((to, info) in targets) {
            val game = info.game ?: continue
            val name = identity.minecraft?.let { db { store.linkName(Account.Minecraft(it)) } }
            sendTo(to, Message.RanksUpdateMsg(RanksUpdate(identity, ranksOf(account, info.kind, game, name).map { Line.of(64, it) })))
        }
    }

    private suspend fun onPresence(client: ClientInfo, p: Presence, joined: Boolean, now: Long) {
        val game = ownGame(client, p.game)
        val account = platformAccount(client, p.player)
        db { store.ensureAccount(account, p.name.value, now) }
        val player = expand(account)
        if (joined) {
            // Bans and mutes issued anywhere apply on join.
            for (s in db { store.activeSanctions(account, now) }) {
                val remaining = s.expiresAt?.let { maxOf(it - now, 1).toULong() }
                val duration = if (s.action == ModAction.BAN) null else remaining
                sendTo(
                    client.name,
                    Message.ModerationMsg(
                        Moderation(s.action, player, text(s.reason, 512), duration, Issuer(Line.of(64, MANAGER_NAME)), Origin.MANAGER, game, s.caseId),
                    ),
                )
            }
        }
        if (joined) {
            // The person's Discord ranks plus the ones the owner gave this name here; the game replaces what it holds (also clears stale ones).
            val ranks = ranksOf(account, client.kind, game, p.name.value)
            if (ranks.isNotEmpty() || client.kind == ClientKind.POLARCRAFT) sendTo(client.name, Message.RanksUpdateMsg(RanksUpdate(player, ranks.map { Line.of(64, it) })))
        }
        val event = Presence(game, player, p.name)
        broadcast(if (joined) Message.PlayerJoin(event) else Message.PlayerLeave(event), client.name) { it.gets(Capability.CHAT) }
    }

    /** Records what happened on a game server and shows it to the bots. A credential or private-message command is dropped, whatever the sender says. */
    private suspend fun onGameEvent(client: ClientInfo, e: GameEvent, now: Long) {
        if (client.game == null) throw Refusal(ErrorCode.FORBIDDEN, "only a game server sends game events")
        val game = ownGame(client, e.game)
        val ok = synchronized(eventBuckets) { eventBuckets.getOrPut(client.name) { net.polarsystems.manager.ratelimit.TokenBucket(5, 20, System.nanoTime()) }.tryTake(1, System.nanoTime()) }
        if (!ok) return
        if (e.kind.value.trim().equals("command", true) && net.polarsystems.manager.games.isSecretCommand(e.text.value)) return
        val player = e.player?.let { expand(platformAccount(client, it)) }
        recordEvent(client.name.value, Origin.forKind(client.kind), "game_${e.kind.value}", game, "${e.name?.value ?: "-"}: ${e.text.value}", now)
        broadcast(Message.GameEventMsg(GameEvent(game, e.kind, player, e.name, e.text)), client.name) { it.gets(Capability.CHAT) }
    }

    private suspend fun onModeration(client: ClientInfo, id: MsgId, m: Moderation, now: Long) {
        checkOrigin(client, m.origin)
        if (m.caseId != null) throw Refusal(ErrorCode.BAD_REQUEST, "case_id is assigned by the manager")
        val game = if (client.game == null && m.game == null) null else ownGame(client, m.game)
        // A game server only names players of its own platform; the manager expands the linked identity itself.
        if (client.game != null) platformAccount(client, m.target)
        if (m.action.isRevocation) return onRevocation(client, id, m, game, now)
        val issuer = m.issuer.identity?.let(Account::primary)
        val (caseId, target) = db {
            store.recordModeration(
                NewModeration(m.target, m.action, m.reason.value, m.durationSecs, m.issuer.name.value, issuer, m.origin, client.name.value, game),
                now,
            )
        }
        recordEvent(client.name.value, m.origin, "moderation", game, "case $caseId ${m.action.wire} ${m.target.minecraft?.value ?: m.target.discord?.value ?: m.target.steam?.value} by ${m.issuer.name}: ${m.reason}", now)
        log.info("moderation recorded case={} action={} origin={} client={} issuer={}", caseId, m.action.wire, m.origin.wire, client.name, m.issuer.name)
        sendTo(client.name, Message.ModerationResultMsg(ModerationResult(id, true, caseId, null)))
        broadcast(Message.ModerationMsg(m.copy(target = target, game = game, caseId = caseId)), client.name) { it.info.kind != ClientKind.WEB && (!it.isDiscordSide || Capability.MODERATE in it.info.capabilities) }
    }

    /** `unban` / `unmute`: lifts what is in force, audit-logs it, answers the sender and tells everyone else. */
    private suspend fun onRevocation(client: ClientInfo, id: MsgId, m: Moderation, game: GameId?, now: Long) {
        val actions = if (m.action == ModAction.UNBAN) listOf(ModAction.BAN, ModAction.TEMPBAN) else listOf(ModAction.MUTE)
        val (lifted, target) = db { store.revoke(m.target, actions, now) }
        log.info("moderation lifted action={} lifted={} origin={} client={} issuer={}", m.action.wire, lifted, m.origin.wire, client.name, m.issuer.name)
        try {
            io { store.audit(client.name.value, m.origin, "moderation_revoke", game, "${m.action.wire} by ${m.issuer.name}: ${m.reason}", now) }
        } catch (e: Exception) {
            log.error("could not write the audit log error={}", e.toString())
        }
        sendTo(client.name, Message.ModerationResultMsg(ModerationResult(id, lifted > 0, null, if (lifted == 0) text("nothing to lift") else null)))
        broadcast(Message.ModerationMsg(m.copy(target = target, game = game, caseId = null)), client.name) { it.info.kind != ClientKind.WEB && (!it.isDiscordSide || Capability.MODERATE in it.info.capabilities) }
    }

    /** Too many failed confirmations for this user: refuse without a lookup. A global cap would let anyone lock everybody out; the 10-digit code space makes it unnecessary. */
    private fun linkThrottled(discord: DiscordId, now: Long): Boolean = synchronized(linkPerUser) {
        linkPerUser[discord]?.let { (n, since) -> n >= LINK_FAILS_PER_USER && now - since < LINK_FAIL_WINDOW_SECS } ?: false
    }

    private fun linkFailed(discord: DiscordId, now: Long) = synchronized(linkPerUser) {
        val (n, since) = linkPerUser[discord]?.takeIf { now - it.second < LINK_FAIL_WINDOW_SECS } ?: (0 to now)
        linkPerUser[discord] = (n + 1) to since
    }

    private suspend fun onLinkConfirm(client: ClientInfo, id: MsgId, c: LinkConfirm, now: Long) {
        fun reply(ok: Boolean, identity: Identity?, message: String?) =
            Message.LinkResultMsg(LinkResult(id, ok, identity, message?.let { text(it) }))
        allowDiscord(client, c.discord, "link_confirm", now)
        if (linkThrottled(c.discord, now)) return sendTo(client.name, reply(false, null, "too many attempts; try again later"))
        val result = db { store.confirmLink(c.code, c.discord, c.name.value, now) }
        result.fold(
            { linked ->
                log.info("accounts linked platform={} game={}", linked.account.platform, linked.game)
                sendTo(client.name, reply(true, linked.identity, null))
                try {
                    sendTo(ClientName(linked.client), Message.LinkResultMsg(LinkResult(null, true, linked.identity, null)))
                } catch (_: FieldError) {
                }
            },
            { e ->
                val err = (e as Store.LinkFailure).error
                if (err != LinkError.ALREADY_LINKED) linkFailed(c.discord, now)
                sendTo(client.name, reply(false, null, err.message))
            },
        )
    }

    private suspend fun onConsoleCommand(client: ClientInfo, id: MsgId, c: ConsoleCommand, now: Long) {
        val game = ownGame(client, c.game)
        val host = synchronized(sessions) {
            sessions.entries.firstOrNull { (_, s) -> s.info.game == game && Capability.CONSOLE_HOST in s.info.capabilities }?.key
        } ?: throw Refusal(ErrorCode.NOT_FOUND, "no console host connected for this game")
        // The bot's internal status poll (read-only `tps` / `version`, every refresh) is not a user action: keep it out of the audit log.
        val quietPoll = c.issuer.name.value == "polarbot-status" && c.command.value.trim() in setOf("tps", "version")
        if (quietPoll) log.debug("console poll client={} game={}", client.name, game) else log.info("console command client={} issuer={} game={}", client.name, c.issuer.name, game)
        if (!quietPoll) db { store.audit(client.name.value, Origin.forKind(client.kind), "console", game, truncateEvent(net.polarsystems.manager.games.mask("${c.issuer.name}: ${if (net.polarsystems.manager.games.isSecretCommand(c.command.value)) "[hidden]" else c.command}")), now) }
        val forward = envelope(Message.ConsoleCommandMsg(c))
        synchronized(pendingConsole) {
            if (pendingConsole.size >= PENDING_CONSOLE_CAP) pendingConsole.values.removeIf { now - it.at >= PENDING_CONSOLE_SECS }
            if (pendingConsole.size >= PENDING_CONSOLE_CAP) throw Refusal(ErrorCode.RATE_LIMITED, "too many console commands in flight")
            pendingConsole[forward.id] = PendingConsole(client.name, id, host, game, now)
        }
        synchronized(sessions) { sessions[host]?.let { deliver(it.sink, forward, host) } }
    }

    /** Queues a world save for PolarScript on [game] (sent with its next poll); returns the request id. */
    fun requestSave(game: GameId, now: Long): MsgId {
        val id = newId()
        synchronized(saves) {
            val list = saves.getOrPut(game) { mutableListOf() }
            if (list.size >= SAVE_REQUESTS_CAP) list.removeAt(0)
            list += SaveRequest(id, false, null, now)
        }
        log.info("world save requested game={}", game)
        return id
    }

    /** The save requests PolarScript has not been sent yet; marks them sent. */
    fun takeSaveRequests(game: GameId): List<MsgId> = synchronized(saves) {
        saves[game]?.filter { !it.sent }?.onEach { it.sent = true }?.map { it.id } ?: emptyList()
    }

    /** PolarScript's answer to a save request. */
    fun saveDone(game: GameId, id: MsgId, ok: Boolean) = synchronized(saves) {
        saves[game]?.firstOrNull { it.id == id }?.let {
            it.result = ok
            log.info("world save answered game={} ok={}", game, ok)
        }
    }

    fun saveStatus(game: GameId, id: MsgId): SaveStatus = synchronized(saves) {
        val r = saves[game]?.firstOrNull { it.id == id } ?: return SaveStatus.UNKNOWN
        when (r.result) {
            null -> SaveStatus.PENDING
            true -> SaveStatus.OK
            false -> SaveStatus.FAILED
        }
    }

    /** Periodic housekeeping: idle poll queues, stale console commands, scanner state. */
    fun sweep(now: Long) {
        synchronized(saves) {
            saves.values.forEach { l -> l.removeIf { now - it.at >= SAVE_REQUEST_SECS } }
            saves.values.removeIf { it.isEmpty() }
        }
        synchronized(sessions) { sessions.values.removeIf { it.sink is Sink.Queue && now - it.lastSeen >= QUEUE_IDLE_SECS } }
        synchronized(pendingConsole) { pendingConsole.values.removeIf { now - it.at >= PENDING_CONSOLE_SECS } }
        synchronized(linkPerUser) { linkPerUser.values.removeIf { now - it.second >= LINK_FAIL_WINDOW_SECS } }
        scanner.sweep(now)
    }

    /** Tells the Discord side what the supervisor did. */
    fun reportSupervision(events: List<SuperviseEvent>) {
        for (e in events) {
            val (state, message) = when (e) {
                is SuperviseEvent.Restarted -> GameState.STARTING to "restarted automatically: ${e.reason}"
                is SuperviseEvent.GaveUp -> GameState.FAILED to "too many automatic restarts; auto-restart is off until the server is started again"
                is SuperviseEvent.RestartFailed -> GameState.UNKNOWN to "automatic restart failed: ${e.error}"
            }
            try { store.audit("supervisor", Origin.MANAGER, "server_state", e.game, truncateEvent(net.polarsystems.manager.games.mask("${state.wire}: $message")), now()) } catch (x: Exception) { log.error("could not write the event log error={}", x.toString()) }
            broadcast(Message.ServerStatusMsg(ServerStatus(e.game, state, null, null, null, text(message))), null) { it.gets(Capability.CHAT) }
        }
    }

    /** A keepalive ping for a WebSocket client. */
    fun ping(nowMs: Long): Envelope = envelope(Message.PingMsg(Ping(nowMs)))

    private fun gameAccount(identity: Identity): Account =
        Account.all(identity).singleOrNull()?.takeIf { it !is Account.Discord }
            ?: throw Refusal(ErrorCode.BAD_REQUEST, "expected exactly one game account")

    /** The one game account a game client may name: Minecraft for PolarCraft, Steam for PolarScript. */
    private fun platformAccount(client: ClientInfo, identity: Identity): Account {
        val a = gameAccount(identity)
        val own = when (client.kind) {
            ClientKind.POLARCRAFT -> a is Account.Minecraft
            ClientKind.POLARSCRIPT -> a is Account.Steam
            else -> true
        }
        if (!own) throw Refusal(ErrorCode.FORBIDDEN, "player must be an account of this client's platform")
        return a
    }
}

/** Requests that are not logged as `request`: keepalives, polls, and the ones with an event of their own (console commands are audited as `console`). */
private val QUIET_REQUESTS = setOf("ping", "pong", "server_status", "chat", "moderation", "game_event", "console_command", "console_output", "games_list", "log_tail")

private fun truncateEvent(s: String) = if (s.length <= 500) s else s.take(499) + "…"
