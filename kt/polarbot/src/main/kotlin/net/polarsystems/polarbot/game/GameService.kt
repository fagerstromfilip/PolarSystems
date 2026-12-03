package net.polarsystems.polarbot.game

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GameChannels
import net.polarsystems.polarbot.db.GameChannelsRepo
import net.polarsystems.polarbot.db.GameIconRepo
import net.polarsystems.polarbot.db.GameLogRepo
import net.polarsystems.polarbot.db.GameLogType
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.proto.Chat
import net.polarsystems.proto.GameEvent
import net.polarsystems.proto.ConsoleCommand
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.ErrorCode
import net.polarsystems.proto.DiscordId
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameInfo
import net.polarsystems.proto.GameKind
import net.polarsystems.proto.GameState
import net.polarsystems.proto.GamesList
import net.polarsystems.proto.Identity
import net.polarsystems.proto.Issuer
import net.polarsystems.proto.Line
import net.polarsystems.proto.LinkCodeStr
import net.polarsystems.proto.LinkConfirm
import net.polarsystems.proto.Unlink
import net.polarsystems.proto.MAX_COMMAND_CHARS
import net.polarsystems.proto.MAX_ICON_CHARS
import net.polarsystems.proto.Message
import net.polarsystems.proto.RanksUpdate
import net.polarsystems.proto.ModAction
import net.polarsystems.proto.Origin
import net.polarsystems.proto.ServerControl
import net.polarsystems.proto.ServerAddress
import net.polarsystems.proto.ServerCreate
import net.polarsystems.proto.isValidAddress
import net.polarsystems.proto.ServerIcon
import net.polarsystems.proto.ServerSet
import net.polarsystems.proto.ServerStatus
import net.polarsystems.proto.ServerType
import net.polarsystems.proto.Text
import net.polarsystems.proto.FieldError
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/** The Discord calls of the game channels; the JDA version is in `JdaGameGateway`, tests use a fake. */
interface GameGateway {
    /**
     * Creates what [existing] lacks, sets the permission overwrites of all of them, returns the ids. Never deletes. The category
     * ([title], one per game kind) and `#status` are shared by the servers of that kind: [siblings] are the other servers of the kind
     * already set up, whose category and status channel are reused; the per-server channels are `console-<id>`, `logs-<id>`, `chat-<id>`.
     * A channel the setup made earlier under the old layout is renamed and moved, not replaced.
     */
    suspend fun ensure(guild: Long, title: String, existing: GameChannels, siblings: List<GameChannels>, mods: List<Long>, admins: List<Long>): GameChannels

    /** Posts [text] without any mention pinging; returns the message id, `null` when the channel can't be used. */
    suspend fun post(channel: Long, text: String): Long?

    /**
     * Posts game chat [text] as the player ([name], [avatarUrl]) through the channel's webhook; false when that is not possible (no
     * webhook, deleted, no permission), then the caller posts it as the bot. Never pings.
     */
    suspend fun chat(channel: Long, webhook: Long?, name: String, avatarUrl: String?, text: String): Boolean

    /** Posts an embed (never pings); the message id, `null` when the channel can't be used. */
    suspend fun embed(channel: Long, e: Embed): Long?

    /** Posts [bytes] as a text file named [name] with [text] above it; false when that failed. */
    suspend fun file(channel: Long, name: String, bytes: ByteArray, text: String): Boolean

    /** The PolarBridge ranks ([RANK_ADMIN], [RANK_MODERATOR]) [user] holds in [guild] by their real Discord roles; empty for anyone else or an unknown member. */
    suspend fun ranks(guild: Long, user: Long): List<String> = emptyList()

    /** Deletes the bot's own messages among the last 100 of the shared status [channel] that are not in [keep] (leftovers of older versions); never anyone else's. */
    suspend fun cleanStatus(channel: Long, keep: Set<Long>) {}

    /** Replaces a message by the embed [e] (and drops its old text); false when it (or the channel) is gone. */
    suspend fun editEmbed(channel: Long, message: Long, e: Embed): Boolean

    /** `/server remove delete_channels:true`: deletes exactly these channels (the ones the setup stored). */
    suspend fun delete(guild: Long, ids: List<Long>)
}

const val RANK_ADMIN = "admin"
const val RANK_MODERATOR = "moderator"

/** One embed; all text is already escaped. [chart] is a PNG shown as the embed's image, [icon] a PNG used as its thumbnail (instead of the [thumbnail] URL). */
class Embed(
    val title: String, val color: Int, val description: String? = null, val thumbnail: String? = null, val fields: List<Pair<String, String>> = emptyList(),
    val footer: String? = null, val chart: ByteArray? = null, val icon: ByteArray? = null,
)

/** A guild message as the relay sees it; [isAdmin] is asked only for the console channel. */
class Incoming(val guild: Long, val channel: Long, val author: Long, val authorName: String, val bot: Boolean, val text: String, val isAdmin: () -> Boolean)

internal class Live(var state: GameState = GameState.UNKNOWN, var players: Long? = null, var max: Long? = null, var dirty: Boolean = true, var since: Long? = null) {
    var tps1: Double? = null; var tps5: Double? = null; var tps15: Double? = null
    var uptime: Long? = null; var uptimeAt = 0L
    var version: String? = null; var channel: String? = null; var address: String? = null
    /** What the console fallback read (a bridge that sends no TPS or version): used only while the status itself carries none. */
    var polledTps: Triple<Double, Double, Double>? = null; var polledVersion: String? = null
    var tpsNextAt = 0L; var tpsFails = 0; var versionNextAt = 0L; var versionFails = 0
    var kind: GameKind? = null
    var names: List<String> = emptyList()
    val samples = java.util.concurrent.ConcurrentLinkedDeque<Sample>()
    var lastEdit = 0L
    val polling = java.util.concurrent.atomic.AtomicBoolean()
    var lastSample = 0L
    fun clear() { state = GameState.UNKNOWN; players = null; max = null; tps1 = null; tps5 = null; tps15 = null; uptime = null; names = emptyList(); dirty = true }
}

/** At most [n] hits per [windowMs] and key. */
internal class RateLimit(private val n: Int, private val windowMs: Long, private val clock: () -> Long) {
    private val hits = ConcurrentHashMap<Long, ArrayDeque<Long>>()

    fun allow(key: Long): Boolean {
        val now = clock()
        if (hits.size > 1000) hits.entries.removeIf { (_, q) -> synchronized(q) { q.lastOrNull()?.let { now - it > windowMs } ?: true } }
        val q = hits.getOrPut(key) { ArrayDeque() }
        return synchronized(q) {
            while (q.isNotEmpty() && now - q.first() > windowMs) q.removeFirst()
            if (q.size >= n) false else { q.addLast(now); true }
        }
    }
}

const val CHAT_MAX_CHARS = 256
private const val CONSOLE_REPLY_CHARS = 1800
private const val CONSOLE_TIMEOUT_MS = 15_000L
private const val STATUS_TICK_MS = 5_000L
private val STATUS_MIN_MS: Long get() = net.polarsystems.polarbot.config.BOT_TUNING["game.status_refresh_secs"] * 1000

/** Plain English clock text for the status card: Discord's own timestamp styles follow each viewer's client language. */
private val UPDATED_FORMAT = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'", java.util.Locale.ENGLISH).withZone(java.time.ZoneOffset.UTC)

private val CHANNEL_SUFFIXES = listOf("staging", "nightly", "rawhide")
/** [id] without a release-channel suffix, and the id [base] has on [channel] (what the manager names a server after a channel switch). */
internal fun baseGameId(id: String): String = CHANNEL_SUFFIXES.firstOrNull { id.endsWith("-$it") }?.let { id.removeSuffix("-$it") } ?: id
internal fun gameIdOn(base: String, channel: String): String = baseGameId(base) + if (channel == "stable") "" else "-$channel"
private const val DUPLICATE_MS = 5_000L
private const val POLL_TRIES = 3
private const val VERSION_POLL_MS = 30 * 60_000L
private const val MAX_BACKOFF_MS = 30 * 60_000L
/** The issuer name of the bot's own status polls; the manager can recognise it. */
internal const val POLL_ISSUER = "polarbot-status"
private const val SAMPLE_MIN_MS = 15_000L

/**
 * The game features in Discord: the per-game channels (`/server setup`), the live relay between them and the game servers
 * (chat both ways, join/leave/moderation/state log, one status message, the admin console) and `/server` control.
 * Everything posted to Discord goes through [GameGateway.post] (never pings). The console channel runs a message as a
 * console command only for an Admin, one line at a time, rate-limited, and its answer is masked and capped.
 */
class GameService(
    private val repo: GameChannelsRepo,
    private val gateway: GameGateway,
    private val tr: Translator,
    private val scope: CoroutineScope,
    private val icons: GameIconRepo? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val log = LoggerFactory.getLogger(GameService::class.java)
    /** The manager of the advanced `[manager] url` path (one for every guild without a link of its own). */
    var manager: Manager? = null
    private val linked = ConcurrentHashMap<Long, Manager>()

    /** A paired manager serves exactly [guild] (scope = the guild id); the legacy manager is scope 0. */
    fun attach(guild: Long, m: Manager) { linked[guild] = m }
    fun detach(guild: Long, m: Manager) { if (linked.remove(guild, m)) onDisconnected(guild) } // the cards show it offline, not frozen
    /** Whether the guild has a paired manager at all (connected or not): such a guild never falls back to the `[manager url]` one. */
    var hasLink: (Long) -> Boolean = { false }

    /** With `[manager] guilds`, the `[manager url]` manager serves only these guilds; empty: every guild without a link of its own. */
    var legacyGuilds: Set<Long> = emptySet()
    private fun isLinked(guild: Long) = linked.containsKey(guild) || hasLink(guild)
    private fun legacyServes(guild: Long) = legacyGuilds.isEmpty() || guild in legacyGuilds
    private fun managerFor(guild: Long): Manager = linked[guild]
        ?: if (hasLink(guild)) throw ManagerUnavailable("the game-server manager linked to this server is offline")
        else manager?.takeIf { legacyServes(guild) } ?: throw ManagerUnavailable("no game-server manager is linked to this server")
    private fun scopeOf(guild: Long): Long = if (isLinked(guild)) guild else 0L
    private fun inScope(sc: Long, row: GameChannels) = if (sc == 0L) !isLinked(row.guild) && legacyServes(row.guild) else row.guild == sc

    /** Whether [m] is the connection serving [guild] right now (a replaced older one must not touch the newer one's state). */
    fun isCurrent(guild: Long, m: Manager) = linked[guild] === m

    private val live = ConcurrentHashMap<Pair<Long, String>, Live>()
    private val setupLock = Mutex()
    private val chatLimit = RateLimit(5, 10_000, clock)
    /** The `#logs` event types a guild wants (`/server logs`); set by the bot, everything by default. */
    var logEvents: (Long) -> Int = { GameLogType.ALL }
    private val consoleLimit = RateLimit(3, 10_000, clock)
    private val outLimit = RateLimit(30, 10_000, clock)
    private val scanLimit = RateLimit(5, 10_000, clock)
    private val consoleBusy = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var routes: Map<Long, Pair<ChannelKind, GameChannels>>? = null
    private val routesVersion = java.util.concurrent.atomic.AtomicLong()
    private val statusLock = Mutex()

    private fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, key, args)

    private fun invalidateRoutes() { routesVersion.incrementAndGet(); routes = null }

    private suspend fun routes(): Map<Long, Pair<ChannelKind, GameChannels>> = routes ?: withContext(Dispatchers.IO) {
        val version = routesVersion.get()
        val all = repo.all()
        buildMap {
            for (g in all) {
                g.console?.let { put(it, ChannelKind.CONSOLE to g) }
                g.logs?.let { put(it, ChannelKind.LOGS to g) }
                g.chat?.let { put(it, ChannelKind.CHAT to g) }
                g.status?.let { put(it, ChannelKind.STATUS to g) }
            }
        }.also { if (routesVersion.get() == version) routes = it } // not if setup/remove changed things while it was reading
    }


    // ---- manager side ----

    fun start() {
        scope.launch {
            while (true) {
                delay(STATUS_TICK_MS)
                try { flushStatus() } catch (e: CancellationException) { throw e } catch (e: Exception) { log.warn("status update failed: {}", e.javaClass.simpleName) }
            }
        }
    }

    /** Called by the client for every unasked message; never blocks. */
    /** Events of one game are handled one after the other, in arrival order (a swapped leave/join would drop a real join as a duplicate); games run in parallel. */
    private val queues = java.util.concurrent.ConcurrentHashMap<String, Channel<Pair<Message, Long>>>()

    private fun gameOf(m: Message): String = when (m) {
        is Message.ChatMsg -> m.body.game?.value
        is Message.PlayerJoin -> m.body.game.value
        is Message.PlayerLeave -> m.body.game.value
        is Message.GameEventMsg -> m.body.game.value
        is Message.ModerationMsg -> m.body.game?.value
        is Message.ScanReportMsg -> m.body.game?.value
        is Message.ServerStatusMsg -> m.body.game.value
        else -> null
    } ?: ""

    fun onEvent(m: Message, sc: Long = 0L) {
        queues.computeIfAbsent("$sc/${gameOf(m)}") {
            Channel<Pair<Message, Long>>(Channel.UNLIMITED).also { q ->
                scope.launch {
                    for ((msg, scope0) in q) {
                        try {
                            handle(msg, scope0)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log.warn("game event failed type={} error={}", msg.javaClass.simpleName, e.javaClass.simpleName)
                        }
                    }
                }
            }
        }.trySend(m to sc)
    }

    fun onConnected(sc: Long = 0L) {
        scope.launch {
            try {
                (managerFor(sc).request(Message.GamesListMsg(GamesList)) as? Message.GamesMsg)?.body?.games?.forEach { g -> live.getOrPut(sc to g.id.value) { Live() }.apply { state = g.state; kind = g.kind; dirty = true } }
            } catch (e: ManagerUnavailable) {
                log.debug("could not list the games after connecting")
            }
            flushStatus()
            cleanupStatus(sc)
            for ((g, u) in pendingRanks.filter { if (sc == 0L) !isLinked(it.first) && legacyServes(it.first) else it.first == sc }) { syncRanks(g, u, force = true); delay(50) } // paced: the manager drops bursts over 60 frames
        }
    }

    /** Removes the bot's own stray messages from the shared `#status` channels in scope [sc], so exactly one card per server stays. */
    private suspend fun cleanupStatus(sc: Long) {
        try {
            for (guild in withContext(Dispatchers.IO) { repo.all() }.filter { inScope(sc, it) }.map { it.guild }.distinct()) cleanupStatusOf(guild)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { log.debug("status cleanup failed: {}", e.javaClass.simpleName) }
    }

    /** Under the status lock, so a card being posted right now is never mistaken for a stray. */
    private suspend fun cleanupStatusOf(guild: Long) = statusLock.withLock {
        val rows = withContext(Dispatchers.IO) { repo.forGuild(guild) }
        for ((channel, group) in rows.filter { it.status != null }.groupBy { it.status!! }) gateway.cleanStatus(channel, group.mapNotNull { it.statusMessage }.toSet())
    }

    fun onDisconnected(sc: Long = 0L) {
        live.filterKeys { it.first == sc }.values.forEach { it.clear() }
        scope.launch { flushStatus() }
    }

    private suspend fun handle(m: Message, sc: Long) {
        when (m) {
            is Message.ChatMsg -> {
                val c = m.body
                if (c.origin == Origin.DISCORD) return
                val game = c.game ?: return
                if (!outLimit.allow("$sc/${game.value}".hashCode().toLong())) return
                val text = esc(c.text.value.replace('\n', ' '), CHAT_MAX_CHARS)
                val avatar = headUrl(c.author.minecraft?.value, c.authorName.value.takeIf { c.origin == Origin.MINECRAFT }, 128)
                for (row in withContext(Dispatchers.IO) { repo.forGame(game.value) }.filter { inScope(sc, it) }) {
                    val channel = row.chat ?: continue
                    if (!gateway.chat(channel, row.chatWebhook, webhookName(c.authorName.value), avatar, text)) gateway.post(channel, "**${esc(c.authorName.value, 64)}**: $text")
                }
            }
            is Message.PlayerJoin -> {
                val b = m.body
                if (repeated(sc, b.game.value, "join", b.player, b.name.value)) return
                logAll(sc, b.game.value, GameLogType.JOIN, Embed("➕ ${esc(b.name.value, 64)} joined", 0x57F287, thumbnail = head(b.player.minecraft?.value, b.name.value.takeIf { b.player.steam == null }), footer = b.game.value), ChatNote(b.name.value, b.player.minecraft?.value, b.player.steam == null, "joined the game", 0x57F287))
            }
            is Message.PlayerLeave -> {
                val b = m.body
                if (repeated(sc, b.game.value, "leave", b.player, b.name.value)) return
                logAll(sc, b.game.value, GameLogType.LEAVE, Embed("➖ ${esc(b.name.value, 64)} left", 0x95A5A6, thumbnail = head(b.player.minecraft?.value, b.name.value.takeIf { b.player.steam == null }), footer = b.game.value), ChatNote(b.name.value, b.player.minecraft?.value, b.player.steam == null, "left the game", 0x95A5A6))
            }
            is Message.GameEventMsg -> {
                val b = m.body
                val (embed, note, type) = gameEventLog(b)
                logAll(sc, b.game.value, type, embed, note)
            }
            is Message.ModerationMsg -> {
                val b = m.body
                val game = b.game?.value ?: return
                val who = b.target.discord?.value ?: b.target.minecraft?.value ?: b.target.steam?.value ?: "?"
                val color = when (b.action) {
                    ModAction.BAN, ModAction.TEMPBAN -> 0xED4245
                    ModAction.KICK -> 0xE67E22
                    ModAction.WARN -> 0xFEE75C
                    ModAction.MUTE -> 0x9B59B6
                    ModAction.UNBAN, ModAction.UNMUTE -> 0x57F287
                }
                logAll(sc, game, GameLogType.MODERATION, Embed("🔨 ${b.action.wire}", color, fields = listOf("Target" to esc(who, 64), "By" to esc(b.issuer.name.value, 64), "Reason" to esc(b.reason.value.ifBlank { "-" }, 200)), footer = game))
            }
            is Message.ScanReportMsg -> {
                val b = m.body
                if (b.origin == Origin.DISCORD) return // another guild's blocked message must not show up here
                val game = b.game?.value ?: return
                logAll(sc, game, GameLogType.SCAN, Embed("🛡 Chat filter", 0xE67E22, description = esc(b.text.value.replace('\n', ' '), 200),
                    fields = listOf("Player" to esc(b.authorName.value, 64), "Score" to "${b.score}/100", "Signals" to esc(b.signals.joinToString(", ") { it.value }.ifBlank { "-" }, 200)), footer = game))
            }
            is Message.ServerStatusMsg -> {
                val s = m.body
                val fresh = !live.containsKey(sc to s.game.value)
                val l = live.getOrPut(sc to s.game.value) { Live() }
                if (fresh) reconcile(sc)
                val changed = l.state != s.state
                val ranFor = l.since?.let { (clock() - it) / 1000 }
                val players = l.players
                // Uptime counts from the start the bot saw; coming back from UNKNOWN (a restart of the bot, a blip) keeps what it knew.
                if (changed) l.since = when {
                    s.state == GameState.RUNNING && l.state != GameState.UNKNOWN -> clock()
                    s.state == GameState.STOPPED || s.state == GameState.FAILED -> null
                    else -> l.since
                }
                if (l.since == null && s.state == GameState.RUNNING) l.since = clock() // no uptime reported (an older bridge): count from the first sighting
                if (changed && s.state == GameState.RUNNING) l.versionNextAt = 0 // a restart may be a new version
                l.state = s.state
                l.players = s.players
                l.max = s.maxPlayers
                l.tps1 = s.tps1; l.tps5 = s.tps5; l.tps15 = s.tps15
                l.uptime = s.uptimeSecs; l.uptimeAt = clock()
                s.version?.let { l.version = it.value }
                s.channel?.let { l.channel = it.value }
                l.address = s.address?.value // absent: none set (or an older manager)
                l.names = s.playerNames?.map { it.value } ?: emptyList()
                l.dirty = true
                sample(l, s)
                if (changed) {
                    val color = when (s.state) { GameState.RUNNING -> 0x57F287; GameState.FAILED -> 0xED4245; GameState.STOPPED -> 0x95A5A6; else -> 0xFEE75C }
                    val fields = buildList {
                        if (s.state == GameState.STOPPED || s.state == GameState.FAILED) {
                            ranFor?.let { add("Uptime" to duration(it)) }
                            players?.let { add("Players at the end" to it.toString()) }
                        }
                        s.message?.value?.let { add("Details" to esc(it, 200)) }
                    }
                    logAll(sc, s.game.value, GameLogType.STATE, Embed("Server: ${t("game-state-${s.state.wire}")}", color, fields = fields, footer = s.game.value))
                }
            }
            else -> {}
        }
    }

    /**
     * A switched server shows up in the games list under its new id (10-60 s after the answer): a stored row whose id is gone, with exactly one
     * new id of the same base that has no row yet, moves to that id. Called when a status for an id the bot has not seen arrives.
     */
    private fun reconcile(sc: Long) {
        scope.launch {
            try {
                val ids = ((if (sc == 0L) manager else linked[sc])?.request(Message.GamesListMsg(GamesList)) as? Message.GamesMsg)?.body?.games?.map { it.id.value } ?: return@launch
                val rows = withContext(Dispatchers.IO) { repo.all() }.filter { inScope(sc, it) }
                for (r in rows.filter { it.game !in ids }) {
                    val cands = ids.filter { baseGameId(it) == baseGameId(r.game) && rows.none { x -> x.guild == r.guild && x.game == it } }
                    cands.singleOrNull()?.let { rekey(r.guild, r.game, it) }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { log.debug("games list reconcile failed: {}", e.javaClass.simpleName) }
        }
    }

    /** A server got a new id: channels, messages, icon and live state follow it (no second set of channels). Does nothing when [old] has no row. */
    internal suspend fun rekey(guild: Long, old: String, new: String) {
        if (old == new) return
        setupLock.withLock {
            withContext(Dispatchers.IO) { if (repo.get(guild, old) != null) repo.rekey(guild, old, new); icons?.rekey(guild, old, new) }
            val sc = scopeOf(guild)
            live.remove(sc to old)?.let { l -> l.dirty = true; l.lastEdit = 0; live.putIfAbsent(sc to new, l) }
            invalidateRoutes()
        }
    }

    private val lastPresence = ConcurrentHashMap<String, Pair<String, Long>>()

    /** Reconnect noise: a player's join (or leave) identical to their previous event and within [DUPLICATE_MS] of it is dropped; join after leave is a real change. */
    private fun repeated(sc: Long, game: String, kind: String, player: net.polarsystems.proto.Identity, name: String): Boolean {
        val now = clock()
        if (lastPresence.size > 2000) lastPresence.entries.removeIf { now - it.value.second > DUPLICATE_MS }
        val prev = lastPresence.put("$sc/$game/${player.minecraft?.value ?: player.steam?.value ?: name}", kind to now)
        return prev != null && prev.first == kind && now - prev.second in 0..DUPLICATE_MS
    }

    /** A join/leave line for `#chat`: shown as the player (name and head) when the guild has [GameLogType.CHAT_JOINS] on. */
    internal class ChatNote(val name: String, val minecraft: String?, val named: Boolean, val text: String, val color: Int, val type: GameLogType = GameLogType.CHAT_JOINS)

    /** `game_event` → its `#logs` embed, the small `#chat` card (deaths, advancements) and the toggle gating it; an unknown [GameEvent.kind] is a generic embed that no toggle hides. */
    internal fun gameEventLog(b: GameEvent): Triple<Embed, ChatNote?, GameLogType?> {
        val kind = b.kind.value
        val who = b.name?.value?.takeIf { it.isNotBlank() } ?: b.player?.let { it.minecraft?.value ?: it.steam?.value }
        val text = esc(b.text.value.replace('\n', ' '), 300)
        val (icon, label, color, type) = when (kind) {
            "death" -> GE("💀", "Death", 0x992D22, GameLogType.DEATHS)
            "advancement" -> GE("🏆", "Advancement", 0xF1C40F, GameLogType.ADVANCEMENTS)
            "command" -> GE("⌨", "Command", 0x3498DB, GameLogType.COMMANDS)
            "dimension" -> GE("🌀", "Dimension change", 0x9B59B6, GameLogType.WORLD)
            "server_switch" -> GE("🔀", "Server switch", 0x9B59B6, GameLogType.WORLD)
            "vehicle" -> GE("🚗", "Vehicle", 0x3498DB, GameLogType.WORLD)
            "respawn" -> GE("♻", "Respawn", 0x57F287, GameLogType.WORLD)
            "kick" -> GE("👢", "Kick", 0xE67E22, GameLogType.KICKS_BANS)
            "ban" -> GE("🔨", "Ban", 0xED4245, GameLogType.KICKS_BANS)
            "server_start" -> GE("▶", "Server started", 0x57F287, GameLogType.LIFECYCLE)
            "server_stop" -> GE("⏹", "Server stopped", 0x95A5A6, GameLogType.LIFECYCLE)
            "server_crash" -> GE("💥", "Server crashed", 0xED4245, GameLogType.LIFECYCLE)
            else -> GE("ℹ", esc(kind, 32).ifBlank { "Event" }, 0x95A5A6, null)
        }
        val mc = b.player?.minecraft?.value
        val embed = Embed("$icon $label", color, description = text.ifBlank { null }, fields = who?.let { listOf("Player" to esc(it, 64)) } ?: emptyList(),
            thumbnail = head(mc, who?.takeIf { b.player?.steam == null }), footer = b.game.value)
        val chat = when (type) {
            GameLogType.DEATHS -> GameLogType.CHAT_DEATHS
            GameLogType.ADVANCEMENTS -> GameLogType.CHAT_ADVANCEMENTS
            else -> null
        }
        return Triple(embed, chat?.let { ChatNote(who ?: "?", mc, b.player?.steam == null, text.ifBlank { label }, color, it) }, type)
    }
    private data class GE(val icon: String, val label: String, val color: Int, val type: GameLogType?)

    /** An event embed in the `#logs` channel of every guild in scope that has this event type on; [note] also goes to `#chat` where that is on. */
    private suspend fun logAll(sc: Long, game: String, type: GameLogType?, e: Embed, note: ChatNote? = null) {
        // Blocked chat is never relayed, so a player could spam flagged lines for free: scan hits have a bucket of their own.
        if (!(if (type == GameLogType.SCAN) scanLimit else outLimit).allow("$sc/$game".hashCode().toLong())) return
        for (row in withContext(Dispatchers.IO) { repo.forGame(game) }.filter { inScope(sc, it) }) {
            val on = logEvents(row.guild)
            if (type == null || on and type.bit != 0) row.logs?.let { gateway.embed(it, e) }
            val chat = row.chat
            if (note != null && chat != null && on and note.type.bit != 0) {
                // A small card (head, "<Name> joined the game"), not a fake player line: normal chat is the only thing that goes through the webhook.
                gateway.embed(chat, Embed("${esc(note.name, 64)} ${note.text}", note.color, thumbnail = head(note.minecraft, note.name.takeIf { note.named })))
            }
        }
    }

    // ---- status message ----

    private fun sample(l: Live, s: ServerStatus) {
        val now = clock()
        if (now - l.lastSample < SAMPLE_MIN_MS) return
        l.lastSample = now
        l.samples.addLast(Sample(now, s.players ?: if (s.state == GameState.RUNNING) null else 0, s.tps1 ?: l.polledTps?.first))
        while (l.samples.firstOrNull()?.let { it.t < now - StatusChart.WINDOW_MS } == true) l.samples.pollFirst()
    }

    internal fun liveFor(game: String, sc: Long = 0L): Live? = live[sc to game]

    /** The one embed of a server in the shared `#status`: state, players with names, TPS (only a game that reports it), uptime, version, and the last hour as a chart. */
    internal fun statusEmbed(game: String, l: Live?, icon: ByteArray?): Embed {
        val state = l?.state ?: GameState.UNKNOWN
        val color = when (state) { GameState.RUNNING -> 0x57F287; GameState.FAILED -> 0xED4245; GameState.STOPPED -> 0x95A5A6; else -> 0xFEE75C }
        val fields = buildList {
            if (l?.players != null) {
                val names = l.names.take(20).joinToString(", ") { esc(it, 32) }
                add(t("game-status-players") to (l.players.toString() + "/" + (l.max?.toString() ?: "?") + if (names.isNotEmpty()) "\n" + truncateChars(names, 600) else ""))
            }
            val tps = if (l?.tps1 != null) listOfNotNull(l.tps1, l.tps5, l.tps15) else l?.polledTps?.toList() // the status field wins over the console fallback
            val minecraftUp = l?.kind == GameKind.MINECRAFT && state == GameState.RUNNING
            if (tps != null) add("TPS" to tps.joinToString(" / ") { "%.1f".format(java.util.Locale.ROOT, it) } + "\n" + t("game-status-tps-hint"))
            else if (minecraftUp) add("TPS" to "n/a")
            val up = if (state == GameState.RUNNING) l?.uptime?.let { it + (clock() - l.uptimeAt) / 1000 } ?: l?.since?.let { (clock() - it) / 1000 } else null
            if (up != null) add(t("game-status-uptime") to duration(up))
            l?.address?.let { add(t("game-status-address") to "`${esc(it, 64)}`") }
            val version = l?.version ?: l?.polledVersion
            if (version != null) add(t("game-status-version") to esc(version, 32) + (l?.channel?.let { c -> " (${esc(c, 16)})" } ?: ""))
            else if (minecraftUp) add(t("game-status-version") to "n/a")
        }
        val chart = StatusChart.png(l?.samples?.toList() ?: emptyList(), clock(), withTps = l?.kind != GameKind.STORMWORKS, playerMax = l?.max) // always both panels, "no data yet" when empty
        return Embed(esc(game, 32), color, t("game-status-line", mapOf("state" to t("game-state-${state.wire}"), "time" to UPDATED_FORMAT.format(java.time.Instant.ofEpochMilli(clock())))), fields = fields, chart = chart, icon = icon)
    }

    /**
     * A running Minecraft server whose status carries no TPS or version (PolarBridge 0.7.x) is asked through the console instead: `tps` at most once per status
     * refresh, `version` every 30 minutes (and after a restart). Backs off after a failure (doubling up to 30 min; a refused capability waits the longest).
     * Internal: nothing is posted to Discord and the issuer is [POLL_ISSUER], which the manager may leave out of its audit.
     */
    private suspend fun pollFallbacks(sc: Long, game: String, l: Live) {
        if (l.kind != GameKind.MINECRAFT || l.state != GameState.RUNNING) return
        val now = clock()
        if (l.tps1 == null && now >= l.tpsNextAt) pollConsole(sc, game, "tps", ::parseTps,
            { l.polledTps = it; l.tpsFails = 0; l.tpsNextAt = clock() + STATUS_MIN_MS; l.dirty = true },
            { l.tpsFails = it(l.tpsFails); l.tpsNextAt = clock() + backoff(l.tpsFails) })
        if (l.version == null && now >= l.versionNextAt) pollConsole(sc, game, "version", ::parseMcVersion,
            { l.polledVersion = it; l.versionFails = 0; l.versionNextAt = clock() + VERSION_POLL_MS; l.dirty = true },
            { l.versionFails = it(l.versionFails); l.versionNextAt = clock() + backoff(l.versionFails) })
    }

    internal var pollBudgetMs = 3_000L
    internal var pollRetryMs = 3_000L

    private fun backoff(fails: Int): Long = minOf(MAX_BACKOFF_MS, STATUS_MIN_MS shl minOf(fails, 7))

    /** [fail] gets a function that computes the new failure count (a refusal counts as many). */
    private suspend fun <T> pollConsole(sc: Long, game: String, command: String, parse: (String) -> T?, ok: (T) -> Unit, fail: ((Int) -> Int) -> Unit) {
        val m = (if (sc == 0L) manager else linked[sc]) ?: return fail { it + 1 }
        try {
            var out: String? = null
            for (attempt in 1..POLL_TRIES) {
                out = (m.request(Message.ConsoleCommandMsg(ConsoleCommand(GameId(game), Text.of(MAX_COMMAND_CHARS, command), Issuer(Line.of(64, POLL_ISSUER)))), CONSOLE_TIMEOUT_MS) as? Message.ConsoleOutputMsg)?.body?.output?.value
                if (out == null || parse(out) != null || !stillChecking(out) || attempt == POLL_TRIES) break
                delay(pollRetryMs) // Paper's `version` first answers "Checking version, please wait..."
            }
            val v = out?.let(parse)
            if (v != null) ok(v) else fail { it + 1 }
        } catch (e: ManagerUnavailable) {
            fail { if (e.code == ErrorCode.FORBIDDEN) 7 else it + 1 } // no console capability: ask again only rarely
        } catch (e: CancellationException) { throw e } catch (e: Exception) { fail { it + 1 } }
    }

    /** Edits the status embed of every game that changed since the last time, at most once every [STATUS_MIN_MS] per game. */
    suspend fun flushStatus() {
        val due = ArrayList<Triple<Live, List<GameChannels>, Job?>>()
        for ((key, l) in live) {
            // A game seen over two connections (a paired link and the `[manager url]` one) is polled and shown through the one that serves its guild only.
            val rows = withContext(Dispatchers.IO) { repo.forGame(key.second) }.filter { inScope(key.first, it) }
            if (rows.isEmpty()) continue
            // Polls run side by side, one in flight per game, and are waited for only briefly: a bridge that never answers the console must not stall every guild's cards.
            val poll = if (l.polling.compareAndSet(false, true)) scope.launch { try { pollFallbacks(key.first, key.second, l) } finally { l.polling.set(false) } } else null
            due += Triple(l, rows, poll)
        }
        withTimeoutOrNull(pollBudgetMs) { due.forEach { it.third?.join() } }
        for ((l, rows) in due) {
            if (!l.dirty || clock() - l.lastEdit < STATUS_MIN_MS) continue
            l.dirty = false
            l.lastEdit = clock()
            for (row in rows) refreshStatus(row, l)
        }
    }

    /** One status update at a time, on the row as it is now (a concurrent `/server remove` or setup must not be undone or doubled). The message is edited; a new one is posted only when it is gone. */
    private suspend fun refreshStatus(stale: GameChannels, l: Live?): GameChannels = statusLock.withLock {
        val row = withContext(Dispatchers.IO) { repo.get(stale.guild, stale.game) } ?: return@withLock stale
        val channel = row.status ?: return@withLock row
        val icon = withContext(Dispatchers.IO) { icons?.get(row.guild, row.game) }
        val e = statusEmbed(row.game, l, icon)
        if (row.statusMessage != null && gateway.editEmbed(channel, row.statusMessage, e)) return@withLock row
        val id = gateway.embed(channel, e) ?: return@withLock row
        row.copy(statusMessage = id).also { withContext(Dispatchers.IO) { repo.put(it) }; invalidateRoutes() }
    }

    // ---- Discord side ----

    suspend fun onMessage(m: Incoming) {
        if (m.bot) return
        val (kind, row) = routes()[m.channel] ?: return
        when (kind) {
            ChannelKind.CHAT -> chat(row, m)
            ChannelKind.CONSOLE -> console(row, m)
            else -> {}
        }
    }

    private fun chat(row: GameChannels, m: Incoming) {
        val text = m.text.replace('§', ' ').replace(Regex("\\s+"), " ").trim().let { truncateChars(it, CHAT_MAX_CHARS) }
        if (text.isEmpty() || !chatLimit.allow(m.author)) return
        val name = m.authorName.filter { !it.isISOControl() }.take(32).ifEmpty { m.author.toString() }
        try {
            managerFor(row.guild).send(Message.ChatMsg(Chat(Origin.DISCORD, GameId(row.game), Identity(discord = DiscordId(m.author.toString())), Line.of(64, name), Text.lossy(CHAT_MAX_CHARS * 2, text))))
        } catch (e: ManagerUnavailable) {
            log.debug("chat message not relayed: no manager")
        } catch (e: FieldError) {
            log.debug("chat message not relayed: {}", e.message)
        }
    }

    private suspend fun console(row: GameChannels, m: Incoming) {
        val channel = row.console ?: return
        if (!m.isAdmin()) return // the channel is Admin-only; anyone else who got in is ignored, not obeyed
        val cmd = m.text.trim()
        if (cmd.isEmpty()) return
        suspend fun say(text: String) { gateway.post(channel, text) }
        if (!consoleLimit.allow(m.author)) return say(t("game-console-slow"))
        if (cmd.any { it.isISOControl() || it in "\u0085\u2028\u2029" } || cmd.codePointCount(0, cmd.length) > MAX_COMMAND_CHARS) return say(t("game-console-invalid", mapOf("max" to MAX_COMMAND_CHARS.toString())))
        if (!consoleBusy.add(row.game)) return say(t("game-console-busy"))
        try {
            log.info("console command game={} user={}", row.game, m.author) // the command itself may hold secrets: not logged here, the manager audits it
            val name = m.authorName.filter { !it.isISOControl() }.take(64).ifEmpty { m.author.toString() }
            // The echo says who ran what (masked: `/op`, `rcon` and the like can carry secrets).
            say(t("game-console-echo", mapOf("who" to esc(name, 64), "command" to truncateChars(maskMore(cmd).replace("`", "'"), 300))))
            logAll(scopeOf(row.guild), row.game, GameLogType.MODERATION, Embed("⌨ Console command", 0x3498DB, description = "`${truncateChars(maskMore(cmd).replace("`", "'"), 300)}`", fields = listOf("By" to "<@${m.author}> (${esc(name, 64)})"), footer = row.game))
            val reply = managerFor(row.guild).request(
                Message.ConsoleCommandMsg(ConsoleCommand(GameId(row.game), Text.of(MAX_COMMAND_CHARS, cmd), Issuer(Line.of(64, name), Identity(discord = DiscordId(m.author.toString()))))),
                CONSOLE_TIMEOUT_MS,
            ) as? Message.ConsoleOutputMsg
            if (reply == null) return say(t("game-console-failed"))
            val clean = maskMore(stripAnsi(reply.body.output.value)).trim()
            when {
                clean.isEmpty() -> say(t("game-console-empty"))
                clean.length <= CONSOLE_REPLY_CHARS -> say(consoleBlock(clean))
                else -> if (!gateway.file(channel, "console-${row.game}.txt", clean.toByteArray(), t("game-console-long"))) say(consoleBlock(clean))
            }
        } catch (e: ManagerUnavailable) {
            say(t(consoleErrorKey(e)))
        } catch (e: FieldError) {
            say(t("game-console-invalid", mapOf("max" to MAX_COMMAND_CHARS.toString())))
        } finally {
            consoleBusy.remove(row.game)
        }
    }

    private fun consoleErrorKey(e: ManagerUnavailable): String = when {
        e.timeout -> "game-console-timeout"
        e.code == ErrorCode.NOT_FOUND -> "game-console-offline"
        e.code == ErrorCode.FORBIDDEN -> "game-console-forbidden"
        e.code == ErrorCode.RATE_LIMITED -> "game-console-slow"
        e.code != null -> "game-console-failed"
        else -> "game-console-manager"
    }

    /** Already masked and ANSI-free: capped, and unable to close its own code block. */
    internal fun consoleBlock(clean: String): String {
        if (clean.isEmpty()) return t("game-console-empty")
        return "```\n" + truncateChars(clean.replace("```", "'''"), CONSOLE_REPLY_CHARS) + "\n```"
    }

    // ---- commands ----

    /** `/server status`: one game's state, or every game's. */
    suspend fun status(guild: Long, game: String?): String {
        if (game == null) {
            val games = (request(guild, Message.GamesListMsg(GamesList)) as Message.GamesMsg).body.games
            return if (games.isEmpty()) t("game-none") else games.joinToString("\n") { "${esc(it.id.value, 32)}: ${t("game-state-${it.state.wire}")}" }
        }
        return stateLine(request(guild, Message.ServerControlMsg(ServerControl(gameId(game), ControlAction.STATUS))))
    }

    /** `/server start|stop|restart`. */
    suspend fun control(guild: Long, game: String, action: ControlAction): String =
        stateLine(request(guild, Message.ServerControlMsg(ServerControl(gameId(game), action)), CONTROL_TIMEOUT_MS))

    private fun issuer(user: Long, userName: String) = Issuer(Line.of(64, userName.filter { !it.isISOControl() }.take(64).ifEmpty { user.toString() }), Identity(discord = DiscordId(user.toString())))

    /**
     * `/server create` after the Admin pressed the confirm button (that press is the Minecraft EULA acceptance, which the manager audit-logs with [user]).
     * [channel] is the release channel of the game's own software, [icon] an already re-encoded 64x64 PNG ([IconImage.process]); the manager gets it as base64.
     */
    suspend fun create(guild: Long, user: Long, userName: String, name: String, version: String, memoryGb: Int, channel: String? = null, icon: ByteArray? = null): String {
        val m = try {
            Message.ServerCreateMsg(ServerCreate(GameId(name), ServerType.PAPER, Line.of(32, version), memoryGb.toLong(), issuer(user, userName), channel?.let { Line.of(32, it) }, icon?.let { Text.of(MAX_ICON_CHARS, java.util.Base64.getEncoder().encodeToString(it)) }))
        } catch (e: FieldError) { throw ModException("err-game-create-bad") }
        val answer = request(guild, m, CONTROL_TIMEOUT_MS)
        val s = (answer as Message.ServerStatusMsg).body
        if (icon != null && (s.state == GameState.STARTING || s.state == GameState.RUNNING)) keepIcon(guild, s.game.value, icon)
        return stateLine(answer)
    }

    /** `/server version game version`: `server_set` with the version (`latest` or like `1.21.4`); the answer is shown as it is. */
    suspend fun setVersion(guild: Long, user: Long, userName: String, game: String, version: String): String =
        stateLine(request(guild, Message.ServerSetMsg(ServerSet(gameId(game), try { Line.of(32, version) } catch (e: FieldError) { throw ModException("err-game-create-bad") }, null, issuer(user, userName))), CONTROL_TIMEOUT_MS))

    /** `/server channel game channel`: `server_set` with the release channel. */
    suspend fun setChannel(guild: Long, user: Long, userName: String, game: String, channel: String): String {
        val answer = request(guild, Message.ServerSetMsg(ServerSet(gameId(game), null, try { Line.of(32, channel) } catch (e: FieldError) { throw ModException("err-game-create-bad") }, issuer(user, userName))), CONTROL_TIMEOUT_MS)
        val s = (answer as Message.ServerStatusMsg).body
        // The answer still names the old id; accepted means STARTING with the target channel (a refusal is UNKNOWN with a text).
        if (s.channel?.value == channel && s.state == GameState.STARTING) rekey(guild, s.game.value, gameIdOn(s.game.value, channel))
        return stateLine(answer)
    }

    /** `/server icon game image`: [png] is already re-encoded; the bot keeps it for the status embed once the manager accepted it (its answer carries an `icon_hash`, or no refusal text). */
    suspend fun setIcon(guild: Long, user: Long, userName: String, game: String, png: ByteArray): String {
        val m = Message.ServerIconMsg(ServerIcon(gameId(game), Text.of(MAX_ICON_CHARS, java.util.Base64.getEncoder().encodeToString(png)), issuer(user, userName)))
        val answer = request(guild, m, CONTROL_TIMEOUT_MS)
        val s = (answer as Message.ServerStatusMsg).body
        if (s.iconHash != null || s.message == null) keepIcon(guild, game, png)
        return stateLine(answer)
    }

    /** `/server address game address`: the address players join on (`host[:port]`, or `none` to clear); the manager's answer is shown as it is. */
    suspend fun setAddress(guild: Long, user: Long, userName: String, game: String, address: String): String {
        val a = address.trim().lowercase()
        val line = if (a == "none") null else if (isValidAddress(a)) Line.of(64, a) else throw ModException("err-game-address-bad")
        val answer = request(guild, Message.ServerAddressMsg(ServerAddress(gameId(game), line, issuer(user, userName))), CONTROL_TIMEOUT_MS)
        (answer as Message.ServerStatusMsg).body.let { s -> if (s.message == null) live[scopeOf(guild) to s.game.value]?.let { it.address = s.address?.value; it.dirty = true; it.lastEdit = 0 } }
        return stateLine(answer)
    }

    private suspend fun keepIcon(guild: Long, game: String, png: ByteArray) {
        withContext(Dispatchers.IO) { icons?.put(guild, game, png) }
        live[scopeOf(guild) to game]?.let { it.dirty = true; it.lastEdit = 0 } // the next tick shows the new thumbnail
    }

    suspend fun link(guild: Long, user: Long, name: String, code: String): String {
        val c = try { LinkCodeStr(code.trim()) } catch (e: FieldError) { throw ModException("err-link-code") }
        val r = request(guild, Message.LinkConfirmMsg(LinkConfirm(c, DiscordId(user.toString()), Line.of(64, name.filter { !it.isISOControl() }.take(64).ifEmpty { user.toString() })))) as Message.LinkResultMsg
        if (r.body.ok) syncRanks(guild, user, force = true) // the game gets the staff ranks as soon as the accounts are one person
        return if (r.body.ok) t("game-link-done") else t("game-link-failed", mapOf("reason" to esc(r.body.message?.value ?: "?", 200)))
    }

    /** `/unverify`: removes the link of [user]'s Discord account (the manager drops the person's ranks in the games). */
    suspend fun unlink(guild: Long, user: Long): String {
        val r = request(guild, Message.UnlinkMsg(Unlink(Identity(discord = DiscordId(user.toString()))))) as Message.LinkResultMsg
        sentRanks.remove(guild to user)
        return if (r.body.ok) t("game-unverify-done") else t("game-unverify-none")
    }

    /** Tells the guild's manager the staff ranks [user] holds now (none clears them); after a link and whenever their staff roles change. */
    private val sentRanks = ConcurrentHashMap<Pair<Long, Long>, List<String>>()
    private val pendingRanks = ConcurrentHashMap.newKeySet<Pair<Long, Long>>()

    /** Only what changed since the last update is sent (members with no staff rank cost nothing), unless [force]. */
    suspend fun syncRanks(guild: Long, user: Long, force: Boolean = false) {
        try {
            val names = gateway.ranks(guild, user)
            if (!force && names == sentRanks[guild to user].orEmpty()) return
            val ranks = names.map { Line.of(64, it) }
            // cached only once delivered; an undelivered update (e.g. a revocation while the manager is offline) is retried on reconnect (onConnected)
            val ok = try { managerFor(guild).send(Message.RanksUpdateMsg(RanksUpdate(Identity(discord = DiscordId(user.toString())), ranks))) } catch (e: ManagerUnavailable) { false }
            if (ok) { sentRanks[guild to user] = names; pendingRanks.remove(guild to user) } else pendingRanks.add(guild to user)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { log.debug("ranks not synced: {}", e.javaClass.simpleName) }
    }

    private suspend fun request(guild: Long, m: Message, timeoutMs: Long = REQUEST_TIMEOUT_MS): Message = try {
        managerFor(guild).request(m, timeoutMs)
    } catch (e: ManagerUnavailable) {
        if (e.code == ErrorCode.FORBIDDEN) throw ModException("err-game-forbidden")
        throw ModException("err-game-manager", mapOf("reason" to (e.message ?: "")))
    }

    private fun gameId(s: String) = try { GameId(s) } catch (e: FieldError) { throw ModException("err-game-unknown") }

    private fun stateLine(r: Message): String {
        val s = (r as Message.ServerStatusMsg).body
        return t("game-control-result", mapOf("game" to esc(s.game.value, 32), "state" to t("game-state-${s.state.wire}"))) + (s.message?.value?.let { "\n${esc(it, 300)}" } ?: "")
    }

    /**
     * `/server setup [game] [public]`: for every game the manager knows (or just [only]) creates the category and channels that are
     * missing, repairs the permission overwrites and posts the status message. A second run changes nothing that is fine.
     */
    suspend fun setup(guild: Long, only: String?, public: Boolean?, mods: List<Long>, admins: List<Long>): String = setupLock.withLock {
        val games = (request(guild, Message.GamesListMsg(GamesList)) as Message.GamesMsg).body.games
        val wanted = if (only == null) games else games.filter { it.id.value == only }
        if (wanted.isEmpty()) throw ModException(if (only == null) "err-game-none" else "err-game-unknown")
        val done = wanted.map { g ->
            val l = live.getOrPut(scopeOf(guild) to g.id.value) { Live() }.also { it.state = g.state; it.kind = g.kind; it.dirty = false }
            val old = withContext(Dispatchers.IO) { repo.get(guild, g.id.value) }
            val vis = public ?: old?.public ?: true // running it again without the option keeps what was chosen
            val existing = (old ?: GameChannels(guild, g.id.value)).copy(public = vis)
            // The other servers of the same kind, as stored now (the loop above may have just changed one): they share category and status.
            val kinds = games.filter { it.kind == g.kind && it.id != g.id }.map { it.id.value }.toSet()
            val siblings = withContext(Dispatchers.IO) { repo.forGuild(guild) }.filter { it.game in kinds }
            var row = gateway.ensure(guild, title(g), existing, siblings, mods, admins).copy(public = vis)
            if (row.status != old?.status) row = row.copy(statusMessage = null) // another channel: its message is not ours to edit
            withContext(Dispatchers.IO) { repo.put(row) } // the ids first: a failure below must not make the next run create everything again
            row = refreshStatus(row, l)
            invalidateRoutes()
            esc(g.id.value, 32) to vis
        }
        cleanupStatusOf(guild)
        t("game-setup-done", mapOf("games" to done.joinToString(", ") { it.first }, "public" to if (done.all { it.second }) "yes" else "no"))
    }

    /** `/server logs`: which event types the guild's `#logs` channels show. */
    suspend fun logSettings(guild: Long, set: GameLogType?, on: Boolean?, logRepo: GameLogRepo): String {
        if (set != null) {
            if (on == null) throw ModException("err-game-log-enabled")
            withContext(Dispatchers.IO) { logRepo.set(guild, set, on) }
        }
        val now = withContext(Dispatchers.IO) { logRepo.events(guild) }
        return t("game-logs-state", mapOf("events" to "\n" + GameLogType.entries.joinToString("\n") { "${if (now and it.bit != 0) "✅" else "⬜"} ${it.id}" }))
    }

    /** `/server remove [game] [delete_channels]`. */
    suspend fun remove(guild: Long, only: String?, deleteChannels: Boolean): String = setupLock.withLock {
        val rows = withContext(Dispatchers.IO) { repo.forGuild(guild) }.filter { only == null || it.game == only }
        if (rows.isEmpty()) throw ModException("err-game-not-set-up")
        for (r in rows) {
            withContext(Dispatchers.IO) { repo.remove(guild, r.game) }
            // The category and `#status` are shared: they go only with the last server of the kind that uses them.
            val shared = withContext(Dispatchers.IO) { repo.forGuild(guild) }.flatMap { listOfNotNull(it.category, it.status) }.toSet()
            if (deleteChannels) gateway.delete(guild, listOfNotNull(r.console, r.logs, r.chat, r.status, r.category).filter { it !in shared })
        }
        invalidateRoutes()
        t(if (deleteChannels) "game-remove-deleted" else "game-remove-kept", mapOf("games" to rows.joinToString(", ") { esc(it.game, 32) }))
    }

    /** The category of a game kind: "Minecraft", "Stormworks". */
    private fun title(g: GameInfo): String = g.kind.wire.replaceFirstChar { it.uppercase() }
}

/** Text that came from a game or a player, safe to put in a message: no markdown, no newlines, at most [max] characters. */
internal fun esc(s: String, max: Int): String =
    MarkdownSanitizer.escape(truncateChars(s.filter { !it.isISOControl() }, max)).replace(Regex("[\\[\\]()<>]")) { "\\" + it.value }

/**
 * A player name as a webhook username (Discord: 1-80 characters, none of `@ # :` or a code fence, and not "discord" or "clyde"
 * anywhere). The name is the player's own; it is not marked as a bot message beyond Discord's own APP badge.
 */
internal fun webhookName(raw: String): String {
    var s = raw.filter { !it.isISOControl() && it !in "@#:`" }.trim()
    for (banned in listOf("discord", "clyde")) s = s.replace(Regex(banned, RegexOption.IGNORE_CASE)) { it.value.take(1) + "\u200B" + it.value.drop(1) }
    s = truncateChars(s, 80).trim().ifEmpty { "Player" }
    // A player can be called anything: names that read as staff or as the bot get a marker, so they can't pass for them.
    return if (s.lowercase() in IMPERSONATED) "$s (game)" else s
}

private val IMPERSONATED = setOf("polarbot", "admin", "administrator", "mod", "moderator", "staff", "owner", "system", "server", "discord", "everyone", "here")

/** The PolarSystems logo as a PNG URL for chat without a player head; `null` until one is hosted (Discord then shows the webhook's default). */
internal val LOGO_URL: String? = null
private val MC_NAME = Regex("[A-Za-z0-9_]{1,16}")

/** A player's head render for Discord to fetch (nothing is downloaded here): by UUID, else by name (Minecraft names only), else the logo. */
internal fun headUrl(uuid: String?, name: String?, size: Int): String? = when {
    uuid != null -> "https://mc-heads.net/avatar/$uuid/$size"
    name != null && MC_NAME.matches(name) -> "https://mc-heads.net/avatar/$name/$size"
    else -> LOGO_URL
}
private fun head(uuid: String?, name: String?) = headUrl(uuid, name, 64)

internal fun duration(secs: Long): String {
    val d = secs / 86_400; val h = secs % 86_400 / 3_600; val m = secs % 3_600 / 60
    return when { d > 0 -> "${d}d ${h}h"; h > 0 -> "${h}h ${m}m"; m > 0 -> "${m}m"; else -> "${secs}s" }
}
