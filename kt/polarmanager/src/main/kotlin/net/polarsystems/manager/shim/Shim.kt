package net.polarsystems.manager.shim

import net.polarsystems.manager.config.MANAGER_TUNING
import kotlinx.coroutines.delay
import net.polarsystems.manager.auth.ClientInfo
import net.polarsystems.manager.hub.Hub
import net.polarsystems.proto.Chat
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ConsoleOutput
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.FieldError
import net.polarsystems.proto.GameEvent
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameState
import net.polarsystems.proto.Identity
import net.polarsystems.proto.Issuer
import net.polarsystems.proto.Line
import net.polarsystems.proto.LinkRequest
import net.polarsystems.proto.MAX_CHAT_CHARS
import net.polarsystems.proto.MAX_CONSOLE_OUTPUT_CHARS
import net.polarsystems.proto.MAX_REASON_CHARS
import net.polarsystems.proto.Message
import net.polarsystems.proto.ModAction
import net.polarsystems.proto.Moderation
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.Origin
import net.polarsystems.proto.Presence
import net.polarsystems.proto.ServerStatus
import net.polarsystems.proto.SteamId
import net.polarsystems.proto.Text
import net.polarsystems.proto.Unlink
import net.polarsystems.proto.validate
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream

// The Stormworks HTTP shim (Rust `shim.rs`). PolarScript can only call `server.httpGet(port, path)`: a GET to
// localhost, no headers, the body as a string. So the token travels in the query string (`?token=`), which is why the
// shim answers loopback peers only and nothing here ever logs a URL. Endpoints, event batch and poll-reply formats are
// documented in `kt/polarmanager/README.md` and unchanged.

val MAX_QUERY_BYTES: Int get() = MANAGER_TUNING["limits.max_query_bytes"].toInt()
val MAX_EVENTS: Int get() = MANAGER_TUNING["limits.max_events"].toInt()
val MAX_REPLY_LINES: Int get() = MANAGER_TUNING["limits.max_reply_lines"].toInt()
private val AUTH_FAIL_DELAY_MS: Long get() = MANAGER_TUNING["limits.auth_fail_delay_ms"]

/** A refused shim request: HTTP [status] with the text body (Rust `ShimError`'s Display plus a newline). */
class ShimException(val status: Int, message: String) : Exception(message)

private fun bad(msg: String) = ShimException(400, "malformed request: $msg")

private fun hex(c: Byte): Int = when (c.toInt().toChar()) {
    in '0'..'9' -> c - '0'.code.toByte()
    in 'a'..'f' -> c - 'a'.code.toByte() + 10
    in 'A'..'F' -> c - 'A'.code.toByte() + 10
    else -> -1
}

/** `application/x-www-form-urlencoded` decoding as Rust's `form_urlencoded`: `+` is a space, bad `%` kept, lossy UTF-8. */
internal fun formDecode(s: String): String {
    val bytes = s.toByteArray()
    val out = ByteArrayOutputStream(bytes.size)
    var i = 0
    while (i < bytes.size) {
        val b = bytes[i]
        when {
            b == '+'.code.toByte() -> { out.write(' '.code); i++ }
            b == '%'.code.toByte() && i + 2 < bytes.size && hex(bytes[i + 1]) >= 0 && hex(bytes[i + 2]) >= 0 -> {
                out.write(hex(bytes[i + 1]) * 16 + hex(bytes[i + 2]))
                i += 3
            }
            else -> { out.write(b.toInt()); i++ }
        }
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

/** `key=value&...` into a map; duplicate keys and keys longer than 32 bytes are errors. */
fun parsePairs(query: String): MutableMap<String, String> {
    val map = LinkedHashMap<String, String>()
    for (pair in query.split('&')) {
        if (pair.isEmpty()) continue
        val eq = pair.indexOf('=')
        val k = formDecode(if (eq < 0) pair else pair.substring(0, eq))
        val v = formDecode(if (eq < 0) "" else pair.substring(eq + 1))
        if (k.toByteArray().size > 32) throw bad("key too long")
        if (map.put(k, v) != null) throw bad("duplicate key")
    }
    return map
}

private fun MutableMap<String, String>.take(key: String) = remove(key) ?: throw bad("missing `$key`")

private fun MutableMap<String, String>.finish() {
    keys.firstOrNull()?.let { throw bad("unknown key `${it.take(32)}`") }
}

private inline fun <T> field(prefix: String?, block: () -> T): T = try {
    block()
} catch (e: FieldError) {
    throw bad(if (prefix == null) e.message.orEmpty() else "$prefix: ${e.message}")
}

private fun MutableMap<String, String>.steam() = take("steam_id").let { field(null) { SteamId(it) } }
private fun MutableMap<String, String>.name(key: String) = take(key).let { field(key) { Line.of(64, it) } }
private fun MutableMap<String, String>.text(key: String, max: Int, default: String?): Text {
    val v = remove(key) ?: default ?: throw bad("missing `$key`")
    return field(key) { Text.of(max, v) }
}

/** Rust `str::parse::<u64>` / `u32`: optional `+`, then ASCII digits, in range. */
private fun parseUnsigned(s: String, max: ULong): ULong? {
    val d = s.removePrefix("+")
    if (d.isEmpty() || !d.all { it in '0'..'9' }) return null
    val v = d.toBigInteger()
    return if (v > max.toString().toBigInteger()) null else v.toString().toULong()
}

private fun MutableMap<String, String>.number(key: String, max: ULong): ULong? =
    remove(key)?.let { parseUnsigned(it, max) ?: throw bad("$key must be a number") }

private fun moderation(action: ModAction, map: MutableMap<String, String>, game: GameId): Message {
    val target = Identity(steam = map.steam())
    val reason = map.text("reason", MAX_REASON_CHARS, "no reason given")
    val by = map.remove("by")?.let { field("by") { Line.of(64, it) } } ?: Line.of(64, "PolarScript")
    val duration = if (action == ModAction.BAN || action == ModAction.MUTE) map.number("duration", ULong.MAX_VALUE) else null
    val a = if (action == ModAction.BAN && duration != null) ModAction.TEMPBAN else action
    return Message.ModerationMsg(Moderation(a, target, reason, duration, Issuer(by), Origin.STORMWORKS, game, null))
}

/** One event from PolarScript: a protocol message, or the answer to a `t=save` command. */
sealed interface ShimEvent {
    data class Msg(val message: Message) : ShimEvent
    data class Saved(val refId: MsgId, val ok: Boolean) : ShimEvent
}

/** One event record into a protocol message (or shim event) from this PolarScript client. */
fun parseEvent(record: String, game: GameId): ShimEvent {
    val map = parsePairs(record)
    val kind = map.take("t")
    if (kind == "saved") {
        val ref = field(null) { MsgId(map.take("ref")) }
        val ok = when (map.take("ok")) {
            "1" -> true
            "0" -> false
            else -> throw bad("ok must be 0 or 1")
        }
        map.finish()
        return ShimEvent.Saved(ref, ok)
    }
    val msg = when (kind) {
        "chat" -> Message.ChatMsg(Chat(Origin.STORMWORKS, game, Identity(steam = map.steam()), map.name("name"), map.text("text", MAX_CHAT_CHARS, null)))
        "join", "leave" -> Presence(game, Identity(steam = map.steam()), map.name("name")).let { if (kind == "join") Message.PlayerJoin(it) else Message.PlayerLeave(it) }
        "game_event" -> Message.GameEventMsg(
            GameEvent(
                game, field("kind") { Line.of(32, map.take("kind")) },
                map.remove("steam_id")?.let { id -> Identity(steam = field("steam_id") { SteamId(id) }) },
                map.remove("name")?.let { n -> field("name") { Line.of(64, n) } },
                map.text("text", 256, ""),
            ),
        )
        "warn" -> moderation(ModAction.WARN, map, game)
        "kick" -> moderation(ModAction.KICK, map, game)
        "ban" -> moderation(ModAction.BAN, map, game)
        "mute" -> moderation(ModAction.MUTE, map, game)
        "unban" -> moderation(ModAction.UNBAN, map, game)
        "unmute" -> moderation(ModAction.UNMUTE, map, game)
        "link" -> Message.LinkRequestMsg(LinkRequest(game, Identity(steam = map.steam()), map.name("name")))
        "unlink" -> Message.UnlinkMsg(Unlink(Identity(steam = map.steam())))
        "status" -> Message.ServerStatusMsg(
            ServerStatus(game, GameState.RUNNING, map.number("players", UInt.MAX_VALUE.toULong())?.toLong(), map.number("max_players", UInt.MAX_VALUE.toULong())?.toLong()),
        )
        "console_output" -> Message.ConsoleOutputMsg(
            ConsoleOutput(game, field(null) { MsgId(map.take("ref")) }, Text.lossy(MAX_CONSOLE_OUTPUT_CHARS, map.take("output"))),
        )
        else -> throw bad("unknown event type")
    }
    map.finish()
    msg.validate()?.let { throw bad(it) }
    return ShimEvent.Msg(msg)
}

/** The `events` batch: lines of records (empty lines ignored). */
fun parseEvents(batch: String, game: GameId): List<ShimEvent> {
    val records = batch.split('\n').map { it.removeSuffix("\r") }.filter { it.isNotEmpty() }
    if (records.size > MAX_EVENTS) throw bad("more than $MAX_EVENTS events")
    return records.map { parseEvent(it, game) }
}

/** Percent-encodes everything but `[A-Za-z0-9-._~]` (exactly PolarScript's `urlEncode`). */
fun encode(value: String): String = buildString {
    for (b in value.toByteArray()) {
        val c = (b.toInt() and 0xff).toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c) else append("%%%02X".format(b.toInt() and 0xff))
    }
}

/** One reply line for a message, or `null` if PolarScript has no use for it. */
fun formatCommand(env: Envelope): String? {
    val f = mutableListOf<Pair<String, String>>()
    fun steamOf(i: Identity) = i.steam?.value
    val t: String = when (val m = env.message) {
        is Message.ChatMsg -> m.body.let { f += "origin" to it.origin.wire; f += "name" to it.authorName.value; f += "text" to it.text.value; "chat" }
        is Message.ModerationMsg -> m.body.let {
            f += "steam_id" to (steamOf(it.target) ?: return null)
            f += "reason" to it.reason.value
            f += "by" to it.issuer.name.value
            it.caseId?.let { c -> f += "case" to c.toString() }
            it.durationSecs?.let { d -> f += "duration" to d.toString() }
            it.action.wire
        }
        is Message.ModerationResultMsg -> m.body.let {
            f += "ref" to it.refId.value
            f += "ok" to (if (it.ok) "1" else "0")
            it.caseId?.let { c -> f += "case" to c.toString() }
            it.message?.let { x -> f += "message" to x.value }
            "moderation_result"
        }
        is Message.LinkCodeMsg -> m.body.let {
            f += "ref" to it.refId.value
            f += "steam_id" to (steamOf(it.player) ?: return null)
            f += "code" to it.code.value
            f += "expires" to it.expiresInSecs.toString()
            "link_code"
        }
        is Message.LinkResultMsg -> m.body.let {
            f += "ok" to (if (it.ok) "1" else "0")
            it.refId?.let { r -> f += "ref" to r.value }
            it.identity?.let(::steamOf)?.let { s -> f += "steam_id" to s }
            it.message?.let { x -> f += "message" to x.value }
            "link_result"
        }
        is Message.RanksUpdateMsg -> {
            val sid = steamOf(m.body.identity) ?: return null
            // Each rank is encoded on its own; the commas separate them.
            return "t=ranks&steam_id=${encode(sid)}&ranks=${m.body.ranks.joinToString(",") { encode(it.value) }}"
        }
        is Message.ConsoleCommandMsg -> { f += "ref" to env.id.value; f += "command" to m.body.command.value; "console" }
        is Message.Error -> m.body.let {
            f += "code" to it.code.wire
            f += "message" to it.message.value
            it.refId?.let { r -> f += "ref" to r.value }
            "error"
        }
        else -> return null
    }
    return "t=${encode(t)}" + f.joinToString("") { (k, v) -> "&$k=${encode(v)}" }
}

private fun lines(framed: Boolean, ids: List<String>) = (if (framed) "v=1\n" else "") + ids.joinToString("") { "$it\n" }

/** A shim response: HTTP status and `text/plain` body. */
data class ShimResponse(val status: Int, val body: String)

class Shim(private val hub: Hub, private val now: () -> Long) {
    private val log = LoggerFactory.getLogger(Shim::class.java)

    /** `GET /stormworks/v1/{endpoint}` from [loopback] peer (anything else: 403). */
    suspend fun handle(loopback: Boolean, endpoint: String, query: String?): ShimResponse {
        if (!loopback) return ShimResponse(403, "")
        val q = query.orEmpty()
        if (q.toByteArray().size > MAX_QUERY_BYTES) return ShimResponse(414, "query too long\n")
        return try {
            val params = parsePairs(q)
            val token = params.remove("token") ?: return ShimResponse(401, "")
            val info = hub.clients.verifyAny(ClientKind.POLARSCRIPT, token) ?: run {
                log.warn("Stormworks shim: authentication failed")
                delay(AUTH_FAIL_DELAY_MS)
                return ShimResponse(401, "")
            }
            try {
                serve(info, endpoint, params)
            } catch (e: ShimException) {
                log.warn("Stormworks shim: bad request client={} error={}", info.name, e.message)
                throw e
            }
        } catch (e: ShimException) {
            ShimResponse(e.status, "${e.message}\n")
        }
    }

    private suspend fun serve(info: ClientInfo, endpoint: String, params: MutableMap<String, String>): ShimResponse {
        val game = info.game ?: throw bad("client has no game")
        val now = now()
        var saveRef: MsgId? = null
        // `v=1` on the lists: the body starts with `v=1`, so an empty list differs from a failed request.
        val framed = when (params.remove("v")) {
            null -> false
            "1" -> if (endpoint == "verified" || endpoint == "admins") true else throw bad("v must be 1 (verified and admins only)")
            else -> throw bad("v must be 1 (verified and admins only)")
        }
        val events = when (endpoint) {
            "poll" -> {
                val batch = params.remove("events").orEmpty()
                params.finish()
                parseEvents(batch, game)
            }
            "warn" -> {
                val msg = moderation(ModAction.WARN, params, game)
                params.finish()
                msg.validate()?.let { throw bad(it) }
                listOf(ShimEvent.Msg(msg))
            }
            "verified", "admins", "save" -> { params.finish(); emptyList() }
            "save_status" -> {
                saveRef = field(null) { MsgId(params.take("ref")) }
                params.finish()
                emptyList()
            }
            else -> return ShimResponse(404, "")
        }
        if (!hub.limits.check(info.name, info.ratePerSec, info.rateBurst, events.size.toLong() + 1)) return ShimResponse(429, "")
        if (endpoint == "save" || endpoint == "save_status") {
            // Asked by the stop script, not by PolarScript: no session, no heartbeat.
            val ref = saveRef
            return ShimResponse(200, if (ref != null) "${hub.saveStatus(game, ref).wire}\n" else "ref=${hub.requestSave(game, now)}\n")
        }
        val queue = hub.queueSession(info, now)
        hub.games.heartbeat(game, now)
        events.forEachIndexed { i, e ->
            when (e) {
                is ShimEvent.Msg -> hub.handle(info, Envelope(MsgId("sw$now-$i"), info.name, e.message), now)
                is ShimEvent.Saved -> hub.saveDone(game, e.refId, e.ok)
            }
        }
        val body = when (endpoint) {
            "poll" -> buildString {
                append("v=1\n")
                for (r in hub.takeSaveRequests(game)) append("t=save&ref=${encode(r.value)}\n")
                for (line in queue.drain(MAX_REPLY_LINES).mapNotNull(::formatCommand)) append(line).append('\n')
            }
            "warn" -> "ok\n"
            "verified" -> lines(framed, internal("verified list") { hub.store.verifiedSteamIds() })
            else -> {
                val ranks = hub.games.config(game)?.adminRanks.orEmpty()
                lines(framed, internal("admin list") { hub.store.steamIdsWithRanks(ranks) })
            }
        }
        return ShimResponse(200, body)
    }

    private suspend fun <T> internal(what: String, block: () -> T): T = try {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { block() }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        log.error("{} failed error={}", what, e.toString())
        throw bad("internal error")
    }
}
