package net.polarsystems.proto

// Every message body (`data`) of protocol version 1 (Rust `messages.rs`), with its strict decoder and its encoder.
// Field order on the wire is declaration order; absent optional fields are left out.

const val MAX_CHAT_CHARS = 2000
const val MAX_REASON_CHARS = 512
const val MAX_NAME_CHARS = 64
val VERSION_RE = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){1,2}")
const val MAX_MESSAGE_CHARS = 256
const val MAX_COMMAND_CHARS = 1024
const val MAX_CONSOLE_OUTPUT_CHARS = 8192
const val MAX_LIST_LEN = 64
const val MAX_PLAYER_NAMES = 50
/** Base64 characters of a server icon (the bot re-encodes it first). */
const val MAX_ICON_CHARS = 400_000
val CHANNELS = listOf("stable", "staging", "nightly", "rawhide")
/** Most lines `log_tail` may ask for, and `log_lines` may carry. */
const val MAX_LOG_LINES = 500
const val MAX_LOG_LINE_CHARS = 2000
const val MAX_DURATION_SECS: ULong = 315_360_000uL

/** An enum whose wire form is [wire]. */
interface Wire { val wire: String }

enum class ClientKind(override val wire: String) : Wire { BOT("bot"), POLARCRAFT("polarcraft"), POLARSCRIPT("polarscript"), ADMIN("admin"), WEB("web") }

enum class Origin(override val wire: String) : Wire {
    DISCORD("discord"), MINECRAFT("minecraft"), STORMWORKS("stormworks"), ADMIN("admin"), WEB("web"), MANAGER("manager");

    companion object {
        /** The only origin a client of [kind] may claim. */
        fun forKind(kind: ClientKind): Origin = when (kind) {
            ClientKind.BOT -> DISCORD
            ClientKind.POLARCRAFT -> MINECRAFT
            ClientKind.POLARSCRIPT -> STORMWORKS
            ClientKind.ADMIN -> ADMIN
            ClientKind.WEB -> WEB
        }
    }
}

enum class Capability(override val wire: String) : Wire {
    CHAT("chat"), PRESENCE("presence"), MODERATE("moderate"), LINK_REQUEST("link_request"), LINK_CONFIRM("link_confirm"),
    RANKS("ranks"), SERVER_CONTROL("server_control"), SERVER_STATUS("server_status"), CONSOLE("console"), CONSOLE_HOST("console_host"),
    SERVER_READ("server_read"), LINK_REMOVE("link_remove"), SERVER_CREATE("server_create");

    /** Whether a client of [kind] may ever hold this capability (enforced on the config). */
    fun allowedFor(kind: ClientKind): Boolean = when (kind) {
        ClientKind.BOT -> this in setOf(CHAT, MODERATE, LINK_CONFIRM, RANKS, SERVER_CONTROL, CONSOLE, SERVER_READ, SERVER_CREATE)
        ClientKind.POLARCRAFT, ClientKind.POLARSCRIPT -> this in setOf(CHAT, PRESENCE, MODERATE, LINK_REQUEST, SERVER_STATUS, CONSOLE_HOST)
        ClientKind.ADMIN -> this in setOf(CHAT, MODERATE, SERVER_CONTROL, CONSOLE)
        ClientKind.WEB -> this in setOf(SERVER_READ, SERVER_CONTROL, LINK_CONFIRM, LINK_REMOVE)
    }
}

enum class ErrorCode(override val wire: String) : Wire {
    BAD_REQUEST("bad_request"), UNSUPPORTED_VERSION("unsupported_version"), UNKNOWN_TYPE("unknown_type"), AUTH_FAILED("auth_failed"),
    FORBIDDEN("forbidden"), RATE_LIMITED("rate_limited"), NOT_FOUND("not_found"), INTERNAL("internal"),
}

enum class ModAction(override val wire: String) : Wire {
    BAN("ban"), TEMPBAN("tempban"), KICK("kick"), WARN("warn"), MUTE("mute"), UNBAN("unban"), UNMUTE("unmute");

    /** Whether this lifts earlier sanctions instead of adding one. */
    val isRevocation: Boolean get() = this == UNBAN || this == UNMUTE

    companion object {
        fun parse(s: String): ModAction? = entries.firstOrNull { it.wire == s }
    }
}

enum class ControlAction(override val wire: String) : Wire { START("start"), STOP("stop"), RESTART("restart"), STATUS("status") }

enum class ServerType(override val wire: String) : Wire { PAPER("paper") }

enum class GameState(override val wire: String) : Wire {
    RUNNING("running"), STARTING("starting"), STOPPING("stopping"), STOPPED("stopped"), FAILED("failed"), UNKNOWN("unknown"),
}

enum class GameKind(override val wire: String) : Wire { MINECRAFT("minecraft"), STORMWORKS("stormworks") }

/** The game account kinds `link_remove` and `my_data_result` name (Stormworks accounts are Steam ids). */
enum class LinkPlatform(override val wire: String) : Wire { MINECRAFT("minecraft"), STORMWORKS("stormworks") }

/** One person across platforms: any non-empty subset of the three accounts. */
data class Identity(val discord: DiscordId? = null, val minecraft: MinecraftUuid? = null, val steam: SteamId? = null) {
    val isEmpty: Boolean get() = discord == null && minecraft == null && steam == null
}

data class Issuer(val name: Line, val identity: Identity? = null)

data class Hello(val kind: ClientKind, val token: Token, val capabilities: List<Capability>, val software: Line)
data class Welcome(val capabilities: List<Capability>, val heartbeatSecs: Long, val game: GameId? = null)
data class ErrorMsg(val code: ErrorCode, val message: Text, val refId: MsgId? = null)
data class Ping(val ts: Long)
data class Chat(val origin: Origin, val game: GameId?, val author: Identity, val authorName: Line, val text: Text)
data class ScanReport(
    val origin: Origin, val game: GameId?, val author: Identity, val authorName: Line, val text: Text, val score: Int, val signals: List<Line>,
)
data class Presence(val game: GameId, val player: Identity, val name: Line)
data class Moderation(
    val action: ModAction, val target: Identity, val reason: Text, val durationSecs: ULong?, val issuer: Issuer, val origin: Origin,
    val game: GameId? = null, val caseId: Long? = null,
)
data class ModerationResult(val refId: MsgId, val ok: Boolean, val caseId: Long? = null, val message: Text? = null)
data class LinkRequest(val game: GameId, val player: Identity, val name: Line)
data class LinkCode(val refId: MsgId, val player: Identity, val code: LinkCodeStr, val expiresInSecs: Long)
data class LinkConfirm(val code: LinkCodeStr, val discord: DiscordId, val name: Line)
data class LinkResult(val refId: MsgId? = null, val ok: Boolean, val identity: Identity? = null, val message: Text? = null)
/** Something that happened on a game server (`kind`: death, advancement, command, dimension, kick, ban, server_start, server_stop, server_crash, ...). */
data class GameEvent(val game: GameId, val kind: Line, val player: Identity?, val name: Line?, val text: Text)
data class Unlink(val account: Identity)
data class RanksUpdate(val identity: Identity, val ranks: List<Line>)
data class ServerControl(val game: GameId, val action: ControlAction)
/** Bot → manager: create and start a new game server; answered with `server_status` (`starting`, or the refusal in `message`). */
data class ServerCreate(
    val game: GameId, val type: ServerType, val version: Line, val memoryGb: Long, val issuer: Issuer,
    val channel: Line? = null, val icon: Text? = null,
)
/** Bot → manager: change a server's game version and/or release channel; needs one of them. Answered with `server_status` (`starting`, or the refusal in `message`). */
data class ServerSet(val game: GameId, val version: Line? = null, val channel: Line? = null, val issuer: Issuer)
/** Bot → manager: set a server's icon (base64 PNG, already re-encoded by the bot). Answered with `server_status`. */
data class ServerIcon(val game: GameId, val png: Text, val issuer: Issuer)
/** Bot → manager: set (or clear, with `null`) the address players join a server on; `HOST[:PORT]`. Answered with `server_status`. */
data class ServerAddress(val game: GameId, val address: Line? = null, val issuer: Issuer)
data class ServerStatus(
    val game: GameId, val state: GameState, val players: Long? = null, val maxPlayers: Long? = null, val refId: MsgId? = null, val message: Text? = null,
    val tps1: Double? = null, val tps5: Double? = null, val tps15: Double? = null, val uptimeSecs: Long? = null, val version: Line? = null,
    val playerNames: List<Line>? = null, val channel: Line? = null, val iconHash: Line? = null, val address: Line? = null,
)
data class ConsoleCommand(val game: GameId, val command: Text, val issuer: Issuer)
data class ConsoleOutput(val game: GameId, val refId: MsgId, val output: Text)
data object GamesList
data class GameInfo(val id: GameId, val kind: GameKind, val state: GameState)
data class Games(val games: List<GameInfo>)
data class LogTail(val game: GameId, val lines: Int)
data class LogLines(val game: GameId, val lines: List<Text>)
data class LinkRemove(val discord: DiscordId, val platform: LinkPlatform, val account: Line)
data class MyData(val discord: DiscordId)
data class MyLink(val platform: LinkPlatform, val account: Line, val linkedAt: Long)
data class MyModeration(val action: ModAction, val reason: Text, val at: Long, val expiresAt: Long? = null)
data class MyDataResult(val links: List<MyLink>, val moderation: List<MyModeration>)

/** Every message type (`type` field and `data` body). */
sealed interface Message {
    data class HelloMsg(val body: Hello) : Message
    data class WelcomeMsg(val body: Welcome) : Message
    data class Error(val body: ErrorMsg) : Message
    data class PingMsg(val body: Ping) : Message
    data class PongMsg(val body: Ping) : Message
    data class ChatMsg(val body: Chat) : Message
    data class ScanReportMsg(val body: ScanReport) : Message
    data class PlayerJoin(val body: Presence) : Message
    data class PlayerLeave(val body: Presence) : Message
    data class ModerationMsg(val body: Moderation) : Message
    data class ModerationResultMsg(val body: ModerationResult) : Message
    data class LinkRequestMsg(val body: LinkRequest) : Message
    data class LinkCodeMsg(val body: LinkCode) : Message
    data class LinkConfirmMsg(val body: LinkConfirm) : Message
    data class LinkResultMsg(val body: LinkResult) : Message
    data class UnlinkMsg(val body: Unlink) : Message
    data class RanksUpdateMsg(val body: RanksUpdate) : Message
    data class ServerControlMsg(val body: ServerControl) : Message
    data class ServerStatusMsg(val body: ServerStatus) : Message
    data class ConsoleCommandMsg(val body: ConsoleCommand) : Message
    data class ConsoleOutputMsg(val body: ConsoleOutput) : Message
    data class GamesListMsg(val body: GamesList) : Message
    data class GamesMsg(val body: Games) : Message
    data class LogTailMsg(val body: LogTail) : Message
    data class LogLinesMsg(val body: LogLines) : Message
    data class LinkRemoveMsg(val body: LinkRemove) : Message
    data class MyDataMsg(val body: MyData) : Message
    data class MyDataResultMsg(val body: MyDataResult) : Message
    data class ServerCreateMsg(val body: ServerCreate) : Message
    data class ServerSetMsg(val body: ServerSet) : Message
    data class ServerIconMsg(val body: ServerIcon) : Message
    data class ServerAddressMsg(val body: ServerAddress) : Message
    data class GameEventMsg(val body: GameEvent) : Message

    companion object {
        /** Every `type` value, in declaration order. */
        val TYPES: List<String> = listOf(
            "hello", "welcome", "error", "ping", "pong", "chat", "scan_report", "player_join", "player_leave", "moderation",
            "moderation_result", "link_request", "link_code", "link_confirm", "link_result", "unlink", "ranks_update",
            "server_control", "server_status", "console_command", "console_output",
            "games_list", "games", "log_tail", "log_lines", "link_remove", "my_data", "my_data_result", "server_create",
            "server_set", "server_icon", "server_address", "game_event",
        )
    }
}

val Message.typeName: String
    get() = when (this) {
        is Message.HelloMsg -> "hello"
        is Message.WelcomeMsg -> "welcome"
        is Message.Error -> "error"
        is Message.PingMsg -> "ping"
        is Message.PongMsg -> "pong"
        is Message.ChatMsg -> "chat"
        is Message.ScanReportMsg -> "scan_report"
        is Message.PlayerJoin -> "player_join"
        is Message.PlayerLeave -> "player_leave"
        is Message.ModerationMsg -> "moderation"
        is Message.ModerationResultMsg -> "moderation_result"
        is Message.LinkRequestMsg -> "link_request"
        is Message.LinkCodeMsg -> "link_code"
        is Message.LinkConfirmMsg -> "link_confirm"
        is Message.LinkResultMsg -> "link_result"
        is Message.UnlinkMsg -> "unlink"
        is Message.RanksUpdateMsg -> "ranks_update"
        is Message.ServerControlMsg -> "server_control"
        is Message.ServerStatusMsg -> "server_status"
        is Message.ConsoleCommandMsg -> "console_command"
        is Message.ConsoleOutputMsg -> "console_output"
        is Message.GamesListMsg -> "games_list"
        is Message.GamesMsg -> "games"
        is Message.LogTailMsg -> "log_tail"
        is Message.LogLinesMsg -> "log_lines"
        is Message.LinkRemoveMsg -> "link_remove"
        is Message.MyDataMsg -> "my_data"
        is Message.MyDataResultMsg -> "my_data_result"
        is Message.ServerCreateMsg -> "server_create"
        is Message.ServerSetMsg -> "server_set"
        is Message.ServerIconMsg -> "server_icon"
        is Message.ServerAddressMsg -> "server_address"
        is Message.GameEventMsg -> "game_event"
    }

/** What a client must hold to *send* this message. */
sealed interface Required {
    /** Any authenticated client (`ping`, `pong`, `error`). */
    data object Any : Required
    data class Cap(val capability: Capability) : Required
    /** Clients never send it (manager → client only). */
    data object ManagerOnly : Required
}

val Message.requiredCapability: Required
    get() = when (this) {
        is Message.PingMsg, is Message.PongMsg, is Message.Error -> Required.Any
        is Message.ChatMsg -> Required.Cap(Capability.CHAT)
        is Message.PlayerJoin, is Message.PlayerLeave, is Message.GameEventMsg -> Required.Cap(Capability.PRESENCE)
        is Message.ModerationMsg -> Required.Cap(Capability.MODERATE)
        is Message.LinkRequestMsg, is Message.UnlinkMsg -> Required.Cap(Capability.LINK_REQUEST)
        is Message.LinkConfirmMsg -> Required.Cap(Capability.LINK_CONFIRM)
        is Message.RanksUpdateMsg -> Required.Cap(Capability.RANKS)
        is Message.ServerControlMsg -> Required.Cap(Capability.SERVER_CONTROL)
        // Changing a server (version, channel = other code in its JVM, name, icon, address) is as powerful as creating one; DEFAULT_GRANT has no `server_create`.
        is Message.ServerCreateMsg, is Message.ServerSetMsg, is Message.ServerIconMsg, is Message.ServerAddressMsg -> Required.Cap(Capability.SERVER_CREATE)
        is Message.ServerStatusMsg -> Required.Cap(Capability.SERVER_STATUS)
        is Message.ConsoleCommandMsg -> Required.Cap(Capability.CONSOLE)
        is Message.ConsoleOutputMsg -> Required.Cap(Capability.CONSOLE_HOST)
        is Message.GamesListMsg, is Message.LogTailMsg -> Required.Cap(Capability.SERVER_READ)
        is Message.LinkRemoveMsg, is Message.MyDataMsg -> Required.Cap(Capability.LINK_REMOVE)
        is Message.HelloMsg, is Message.WelcomeMsg, is Message.ScanReportMsg, is Message.ModerationResultMsg,
        is Message.LinkCodeMsg, is Message.LinkResultMsg, is Message.GamesMsg, is Message.LogLinesMsg,
        is Message.MyDataResultMsg -> Required.ManagerOnly
    }

/**
 * Whether a client holding [caps] may send this message (`unlink` needs `link_request` or `link_confirm`; a
 * `server_control` `status` needs `server_read` or `server_control`, every other action `server_control`).
 */
fun Message.allowedWith(caps: Collection<Capability>): Boolean = when {
    this is Message.UnlinkMsg -> Capability.LINK_REQUEST in caps || Capability.LINK_CONFIRM in caps
    this is Message.ServerControlMsg && body.action == ControlAction.STATUS -> Capability.SERVER_READ in caps || Capability.SERVER_CONTROL in caps
    else -> when (val r = requiredCapability) {
        Required.Any -> true
        is Required.Cap -> r.capability in caps
        Required.ManagerOnly -> false
    }
}

/** Cross-field rules the field types can't express. Returns the reason, never echoing values. */
fun Message.validate(): String? {
    fun identity(i: Identity, what: String) = if (i.isEmpty) "$what must name at least one account" else null
    fun gameAccount(i: Identity, what: String) =
        if (i.discord != null || ((i.minecraft != null) == (i.steam != null))) "$what must be exactly one game account (minecraft or steam)" else null
    fun oneGameAccount(i: Identity, what: String) =
        if ((i.minecraft != null) == (i.steam != null)) "$what must hold exactly one game account (minecraft or steam)" else null
    fun list(n: Int, max: Int, what: String) = if (n > max) "$what has more than $max entries" else null
    fun version(v: String) = if (!VERSION_RE.matches(v) && v != "latest") "version must be `latest` or like 1.21.4" else null
    fun channel(c: Line?) = if (c != null && c.value !in CHANNELS) "channel must be one of ${CHANNELS.joinToString("|")}" else null
    fun address(a: Line?) = if (a != null && a.value.isNotEmpty() && !isValidAddress(a.value)) "address must be HOST[:PORT]" else null
    return when (this) {
        is Message.HelloMsg -> list(body.capabilities.size, MAX_CAPABILITIES, "capabilities")
        is Message.WelcomeMsg -> list(body.capabilities.size, MAX_CAPABILITIES, "capabilities")
        is Message.ChatMsg -> identity(body.author, "author") ?: if (body.text.value.rustTrim().isEmpty()) "text is empty" else null
        is Message.ScanReportMsg -> identity(body.author, "author")
            ?: (if (body.score > 100) "score must be 0..=100" else null)
            ?: list(body.signals.size, MAX_LIST_LEN, "signals")
        is Message.PlayerJoin -> oneGameAccount(body.player, "player")
        is Message.PlayerLeave -> oneGameAccount(body.player, "player")
        is Message.GameEventMsg -> if (!EVENT_KIND_RE.matches(body.kind.value)) "kind must be 1-32 chars of a-z, 0-9, _" else body.player?.let { oneGameAccount(it, "player") }
        is Message.ModerationMsg -> {
            val m = body
            identity(m.target, "target") ?: m.issuer.identity?.let { identity(it, "issuer.identity") } ?: run {
                val d = m.durationSecs
                when {
                    m.action == ModAction.TEMPBAN && d == null -> "tempban needs duration_secs"
                    m.action in setOf(ModAction.BAN, ModAction.KICK, ModAction.WARN, ModAction.UNBAN, ModAction.UNMUTE) && d != null ->
                        "${m.action.wire} takes no duration_secs"
                    d != null && (d == 0uL || d > MAX_DURATION_SECS) -> "duration_secs must be 1..=$MAX_DURATION_SECS"
                    else -> null
                }
            }
        }
        is Message.LinkRequestMsg -> gameAccount(body.player, "player")
        is Message.LinkCodeMsg -> gameAccount(body.player, "player")
        is Message.LinkResultMsg -> body.identity?.let { identity(it, "identity") }
        is Message.UnlinkMsg -> identity(body.account, "account")
        is Message.RanksUpdateMsg -> identity(body.identity, "identity") ?: list(body.ranks.size, MAX_LIST_LEN, "ranks")
        is Message.ConsoleCommandMsg -> if (body.command.value.rustTrim().isEmpty()) "command is empty" else null
        is Message.ServerCreateMsg -> version(body.version.value) ?: channel(body.channel) ?: if (body.memoryGb !in 1..64) "memory_gb must be 1..=64" else null
        is Message.ServerSetMsg ->
            if (body.version == null && body.channel == null) "needs version or channel" else body.version?.let { version(it.value) } ?: channel(body.channel)
        is Message.ServerAddressMsg -> address(body.address)
        is Message.ServerStatusMsg -> body.playerNames?.let { list(it.size, MAX_PLAYER_NAMES, "player_names") } ?: address(body.address)
        is Message.GamesMsg -> list(body.games.size, MAX_LIST_LEN, "games")
        is Message.LogTailMsg -> if (body.lines !in 1..MAX_LOG_LINES) "lines must be 1..=$MAX_LOG_LINES" else null
        is Message.LogLinesMsg -> list(body.lines.size, MAX_LOG_LINES, "lines")
        is Message.LinkRemoveMsg -> try {
            if (body.platform == LinkPlatform.MINECRAFT) MinecraftUuid(body.account.value) else SteamId(body.account.value)
            null
        } catch (e: FieldError) {
            "account is not a valid ${body.platform.wire} account"
        }
        is Message.MyDataResultMsg -> list(body.links.size, MAX_LIST_LEN, "links") ?: list(body.moderation.size, MAX_LIST_LEN, "moderation")
        else -> null
    }
}

/** Rust `char::is_whitespace` (Unicode White_Space). */
private fun isRustWhitespace(c: Char): Boolean = c in '\u0009'..'\u000D' || c == ' ' || c == '\u0085' || c == '\u00A0' ||
    c == '\u1680' || c in '\u2000'..'\u200A' || c == '\u2028' || c == '\u2029' || c == '\u202F' || c == '\u205F' || c == '\u3000'

/** Rust `str::trim`. */
internal fun String.rustTrim(): String = trim(::isRustWhitespace)

private val EVENT_KIND_RE = Regex("[a-z0-9_]{1,32}")
private val HOST_RE = Regex("[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*")
private val V4_RE = Regex("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})")

/** `HOST[:PORT]` with at most 64 chars: an RFC 1123 hostname, IPv4 or IPv6 (`[v6]:port` with a port), port 1..=65535. */
fun isValidAddress(a: String): Boolean {
    if (a.isEmpty() || a.length > 64) return false
    val host: String
    val port: String?
    when {
        a.startsWith("[") -> {
            val e = a.indexOf(']')
            if (e < 0 || (e + 1 < a.length && a[e + 1] != ':')) return false
            host = a.substring(1, e); port = if (e + 1 < a.length) a.substring(e + 2) else null
            if (!isV6(host)) return false
        }
        a.count { it == ':' } >= 2 -> { host = a; port = null; if (!isV6(host)) return false }
        else -> {
            host = a.substringBefore(':'); port = if (':' in a) a.substringAfter(':') else null
            val v4 = V4_RE.matchEntire(host)
            if (v4 != null) { if (v4.groupValues.drop(1).any { it.toInt() > 255 }) return false }
            else if (!HOST_RE.matches(host) || host.substringAfterLast('.').all { it.isDigit() }) return false
        }
    }
    return port == null || (port.length in 1..5 && port.all { it.isDigit() } && port.toInt() in 1..65535)
}

private fun isV6(h: String) = h.count { it == ':' } >= 2 && h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' } &&
    runCatching { java.net.InetAddress.getByName(h) is java.net.Inet6Address }.getOrDefault(false)
