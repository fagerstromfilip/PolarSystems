package net.polarsystems.polarbot.internalapi

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import net.polarsystems.botapi.BotProtocol

/** A request that passed every check. The bot never trusts anything in it about who the actor is allowed to be. */
data class ApiRequest(val method: String, val path: String, val query: Map<String, String>, val body: JsonElement?, val nonce: String = "")

/** Why a frame was refused. Only this name is logged, never a value from the frame. */
enum class Refusal { MALFORMED, VERSION, MAC, TIMESTAMP, NONCE, REPLAY, BUSY }

sealed interface Checked {
    data class Ok(val request: ApiRequest) : Checked
    data class Refused(val reason: Refusal) : Checked
}

/**
 * Checks a request frame: signature first (constant time), then the clock, then the nonce. The nonce is remembered only
 * after the signature held, so only a holder of the key can fill the set; a full set refuses new requests until old nonces expire.
 */
class RequestVerifier(
    private val key: ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxNonces: Int = 10_000,
    // Longer than twice the clock window, so a nonce is remembered for as long as its request could still be fresh.
    private val nonceTtlMs: Long = 2 * BotProtocol.MAX_SKEW_MS + 1_000,
) {
    private val seen = LinkedHashMap<String, Long>()

    fun check(frame: ByteArray): Checked {
        val obj = try {
            BotProtocol.parseBounded(frame.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return Checked.Refused(Refusal.MALFORMED)
        if (!BotProtocol.verify(key, obj)) return Checked.Refused(Refusal.MAC)
        val ts = obj.prim("ts")?.takeIf { !it.isString }?.let { runCatching { it.long }.getOrNull() }
            ?: return Checked.Refused(Refusal.MALFORMED)
        val nonce = obj.prim("nonce")?.takeIf { it.isString }?.content?.takeIf { it.length in 16..64 }
            ?: return Checked.Refused(Refusal.MALFORMED)
        val method = obj.prim("method")?.takeIf { it.isString }?.content
        val path = obj.prim("path")?.takeIf { it.isString }?.content
        val query = (obj["query"] as? JsonObject)?.let { q ->
            q.mapValues { (_, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return Checked.Refused(Refusal.MALFORMED) }
        }
        if (method == null || path == null || query == null) return Checked.Refused(Refusal.MALFORMED)
        if (obj.prim("v")?.takeIf { !it.isString }?.content != BotProtocol.VERSION.toString()) return Checked.Refused(Refusal.VERSION)
        val now = clock()
        if (ts !in now - BotProtocol.MAX_SKEW_MS..now + BotProtocol.MAX_SKEW_MS) return Checked.Refused(Refusal.TIMESTAMP)
        synchronized(seen) {
            val it = seen.entries.iterator()
            while (it.hasNext() && now - it.next().value > nonceTtlMs) it.remove()
            if (nonce in seen) return Checked.Refused(Refusal.REPLAY)
            if (seen.size >= maxNonces) return Checked.Refused(Refusal.BUSY)
            seen[nonce] = now
        }
        val body = obj["body"]?.takeIf { it !is JsonNull }
        return Checked.Ok(ApiRequest(method, path, query, body, nonce))
    }

    private fun JsonObject.prim(k: String) = this[k] as? JsonPrimitive
}

/** `{"status":…,"body":…,"mac":…}` as the frame payload, the mac bound to the request's [nonce]. */
fun answerFrame(key: ByteArray, nonce: String, status: Int, body: JsonElement): ByteArray =
    BotProtocol.response(key, nonce, status, body).toString().toByteArray(Charsets.UTF_8)

/**
 * The same body for every refusal, so a caller learns nothing about which check failed. Not signed: a refused request has no
 * verified nonce, and the client treats any non-200 as unavailable anyway.
 */
fun refusalFrame(): ByteArray =
    JsonObject(mapOf("status" to JsonPrimitive(400), "body" to JsonObject(mapOf("error" to JsonPrimitive("refused"))))).toString().toByteArray(Charsets.UTF_8)
