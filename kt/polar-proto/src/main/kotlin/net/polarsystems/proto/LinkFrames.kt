package net.polarsystems.proto

// The frames of PolarManager <-> PolarBot pairing and linked sessions (`wss://<bot>/v1/manager`). The MANAGER dials out, so it
// works behind NAT. They are plain JSON objects `{"t": "<type>", ...}` and not part of the game protocol (`Message`): once a link
// is up, the ordinary envelopes run over the same socket. Strict like the rest: unknown types, fields or shapes are errors.
//
//   pairing:  manager: pair_begin -> bot: pair_code -> (an Admin redeems the code in Discord) -> bot: pair_offer
//             -> manager: pair_accept {token} | pair_reject -> bot: pair_done {link_id} | pair_error
//   session:  manager: link_hello {link_id, token} -> bot: link_welcome | link_denied; then game envelopes.
//   either side may send link_revoked and close.

const val MAX_LINK_FRAME_BYTES = 4096
const val LINK_CODE_LEN = 12
const val LINK_CODE_SECS = 600L
private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

/** The code alphabet: no 0/O/1/I, so a code read aloud or from a screenshot survives. 12 characters are 60 bits. */
fun isLinkCode(s: String) = s.length == LINK_CODE_LEN && s.all { it in CODE_ALPHABET }
fun linkCodeAlphabet(): String = CODE_ALPHABET
fun isLinkId(s: String) = s.length == 16 && s.all { it in '0'..'9' || it in 'a'..'f' }
fun isLinkToken(s: String) = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

class LinkFrameException(message: String) : Exception(message)

sealed interface LinkFrame {
    data class PairBegin(val managerName: String, val grant: List<Capability>, val software: String) : LinkFrame
    data class PairCode(val code: String, val expiresSecs: Long) : LinkFrame
    data class PairOffer(val guildId: String, val guildName: String, val userId: String) : LinkFrame
    data class PairAccept(val token: String) : LinkFrame
    data object PairReject : LinkFrame
    data class PairDone(val linkId: String) : LinkFrame
    data class PairError(val reason: String) : LinkFrame
    data class LinkHello(val linkId: String, val token: String) : LinkFrame
    data class LinkWelcome(val guildId: String) : LinkFrame
    data object LinkDenied : LinkFrame
    data object LinkRevoked : LinkFrame
}

private fun fail(msg: String): Nothing = throw LinkFrameException(msg)

fun LinkFrame.encode(): String {
    val b = StringBuilder("{\"t\":")
    fun str(k: String, v: String) { b.append(",\"").append(k).append("\":"); b.jsonString(v) }
    when (this) {
        is LinkFrame.PairBegin -> { b.jsonString("pair_begin"); str("manager_name", managerName); b.append(",\"grant\":[").append(grant.joinToString(",") { "\"${it.wire}\"" }).append(']'); str("software", software) }
        is LinkFrame.PairCode -> { b.jsonString("pair_code"); str("code", code); b.append(",\"expires_secs\":").append(expiresSecs) }
        is LinkFrame.PairOffer -> { b.jsonString("pair_offer"); str("guild_id", guildId); str("guild_name", guildName); str("user_id", userId) }
        is LinkFrame.PairAccept -> { b.jsonString("pair_accept"); str("token", token) }
        LinkFrame.PairReject -> b.jsonString("pair_reject")
        is LinkFrame.PairDone -> { b.jsonString("pair_done"); str("link_id", linkId) }
        is LinkFrame.PairError -> { b.jsonString("pair_error"); str("reason", reason) }
        is LinkFrame.LinkHello -> { b.jsonString("link_hello"); str("link_id", linkId); str("token", token) }
        is LinkFrame.LinkWelcome -> { b.jsonString("link_welcome"); str("guild_id", guildId) }
        LinkFrame.LinkDenied -> b.jsonString("link_denied")
        LinkFrame.LinkRevoked -> b.jsonString("link_revoked")
    }
    return b.append('}').toString().also { if (it.length > MAX_LINK_FRAME_BYTES) fail("frame too large") }
}

private val NAME = Regex("[a-z0-9][a-z0-9_-]{0,31}")

fun decodeLinkFrame(text: String): LinkFrame {
    if (text.length > MAX_LINK_FRAME_BYTES) fail("frame too large")
    val o = try { parseJson(text) as? JValue.Obj ?: fail("not an object") } catch (e: JsonSyntaxException) { fail("not JSON") }
    val f = o.fields
    fun s(k: String, max: Int): String {
        val v = (f[k] as? JValue.Str)?.value ?: fail("missing or invalid `$k`")
        if (v.isEmpty() || v.length > max || v.any { it.isISOControl() }) fail("invalid `$k`")
        return v
    }
    fun only(vararg keys: String) { if (f.keys.any { it != "t" && it !in keys }) fail("unknown field") }
    return when (val t = (f["t"] as? JValue.Str)?.value ?: fail("missing `t`")) {
        "pair_begin" -> {
            only("manager_name", "grant", "software")
            val name = s("manager_name", 32).also { if (!NAME.matches(it)) fail("invalid `manager_name`") }
            val grant = ((f["grant"] as? JValue.Arr)?.items ?: fail("missing `grant`")).map { v ->
                val w = (v as? JValue.Str)?.value ?: fail("invalid `grant`")
                Capability.entries.firstOrNull { it.wire == w } ?: fail("unknown capability")
            }
            if (grant.size > MAX_CAPABILITIES) fail("too many capabilities")
            LinkFrame.PairBegin(name, grant.distinct(), s("software", 64))
        }
        "pair_code" -> { only("code", "expires_secs"); LinkFrame.PairCode(s("code", LINK_CODE_LEN).also { if (!isLinkCode(it)) fail("invalid `code`") }, (f["expires_secs"] as? JValue.Num)?.raw?.toLongOrNull() ?: fail("invalid `expires_secs`")) }
        "pair_offer" -> {
            only("guild_id", "guild_name", "user_id")
            fun id(k: String) = s(k, 20).also { if (!it.all { c -> c in '0'..'9' }) fail("invalid `$k`") }
            LinkFrame.PairOffer(id("guild_id"), s("guild_name", 100), id("user_id"))
        }
        "pair_accept" -> { only("token"); LinkFrame.PairAccept(s("token", 64).also { if (!isLinkToken(it)) fail("invalid `token`") }) }
        "pair_reject" -> { only(); LinkFrame.PairReject }
        "pair_done" -> { only("link_id"); LinkFrame.PairDone(s("link_id", 16).also { if (!isLinkId(it)) fail("invalid `link_id`") }) }
        "pair_error" -> { only("reason"); LinkFrame.PairError(s("reason", 200)) }
        "link_hello" -> { only("link_id", "token"); LinkFrame.LinkHello(s("link_id", 16).also { if (!isLinkId(it)) fail("invalid `link_id`") }, s("token", 64).also { if (!isLinkToken(it)) fail("invalid `token`") }) }
        "link_welcome" -> { only("guild_id"); LinkFrame.LinkWelcome(s("guild_id", 20)) }
        "link_denied" -> { only(); LinkFrame.LinkDenied }
        "link_revoked" -> { only(); LinkFrame.LinkRevoked }
        else -> fail("unknown type `${t.take(32)}`")
    }
}
