package net.polarsystems.botapi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The framing and signing of the bot's internal API, used by both sides so there is one implementation.
 * A frame is a 4-byte big-endian length and that many bytes of JSON, [MAX_FRAME] at most.
 */
object BotProtocol {
    const val VERSION = 1
    const val MAX_FRAME = 64 * 1024
    const val MAX_SKEW_MS = 30_000L
    const val MIN_KEY_BYTES = 32

    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val rng = SecureRandom()

    fun nonce(): String = b64.encodeToString(ByteArray(16).also(rng::nextBytes))

    /** The JSON of [e] with every object's keys sorted and no whitespace. The one canonical form that is signed. */
    fun canonical(e: JsonElement): String = StringBuilder().also { writeCanonical(e, it) }.toString()

    private fun writeCanonical(e: JsonElement, out: StringBuilder) {
        when (e) {
            is JsonObject -> {
                out.append('{')
                e.entries.sortedBy { it.key }.forEachIndexed { i, (k, v) ->
                    if (i > 0) out.append(',')
                    out.append(JsonPrimitive(k)).append(':')
                    writeCanonical(v, out)
                }
                out.append('}')
            }
            is JsonArray -> {
                out.append('[')
                e.forEachIndexed { i, v ->
                    if (i > 0) out.append(',')
                    writeCanonical(v, out)
                }
                out.append(']')
            }
            else -> out.append(e.toString())
        }
    }

    /** HMAC-SHA-256 of the canonical form of [obj] without its `mac` member, base64url. */
    fun mac(key: ByteArray, obj: JsonObject): String {
        val unsigned = JsonObject(obj.filterKeys { it != "mac" })
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return b64.encodeToString(m.doFinal(canonical(unsigned).toByteArray(Charsets.UTF_8)))
    }

    /** True when [obj] carries a `mac` equal to the one computed with [key]; the comparison takes constant time. */
    fun verify(key: ByteArray, obj: JsonObject): Boolean {
        val given = (obj["mac"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
        return MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), mac(key, obj).toByteArray(Charsets.UTF_8))
    }

    /** A signed request object. */
    fun request(
        key: ByteArray,
        method: String,
        path: String,
        query: Map<String, String>,
        body: JsonElement?,
        nowMs: Long = System.currentTimeMillis(),
        nonce: String = nonce(),
    ): JsonObject {
        val unsigned = JsonObject(
            mapOf(
                "v" to JsonPrimitive(VERSION),
                "method" to JsonPrimitive(method),
                "path" to JsonPrimitive(path),
                "query" to JsonObject(query.mapValues { JsonPrimitive(it.value) }),
                "ts" to JsonPrimitive(nowMs),
                "nonce" to JsonPrimitive(nonce),
                "body" to (body ?: JsonNull),
            ),
        )
        return JsonObject(unsigned + ("mac" to JsonPrimitive(mac(key, unsigned))))
    }

    /** The answer a server sends: `{status, body, mac}`, the mac over `{status, body, nonce}` of the request it answers. */
    fun response(key: ByteArray, nonce: String, status: Int, body: JsonElement): JsonObject {
        val unsigned = JsonObject(mapOf("status" to JsonPrimitive(status), "body" to body, "nonce" to JsonPrimitive(nonce)))
        return JsonObject(mapOf("status" to JsonPrimitive(status), "body" to body, "mac" to JsonPrimitive(mac(key, unsigned))))
    }

    /** True when [answer] carries the mac [response] would give for [nonce]; constant time. A replay for another nonce fails. */
    fun verifyResponse(key: ByteArray, nonce: String, answer: JsonObject): Boolean {
        val status = answer["status"] ?: return false
        val body = answer["body"] ?: return false
        val unsigned = JsonObject(mapOf("status" to status, "body" to body, "nonce" to JsonPrimitive(nonce), "mac" to (answer["mac"] ?: return false)))
        return verify(key, unsigned)
    }

    const val MAX_DEPTH = 16

    /** Parses [text] after refusing arrays/objects nested deeper than [MAX_DEPTH] (a scan, so no deep recursion ever happens). */
    fun parseBounded(text: String): JsonElement {
        var depth = 0
        var inString = false
        var escaped = false
        for (c in text) {
            if (inString) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '[', '{' -> if (++depth > MAX_DEPTH) throw IllegalArgumentException("nested too deep")
                ']', '}' -> depth--
            }
        }
        return json.parseToJsonElement(text)
    }

    class FrameTooLarge : java.io.IOException("frame too large")

    /** Largest accepted answer; requests are limited to [MAX_FRAME]. */
    const val MAX_ANSWER = 4 * 1024 * 1024

    /** Reads one frame; [FrameTooLarge] before reading the body when the announced length is over [max]. */
    fun readFrame(input: InputStream, max: Int = MAX_FRAME): ByteArray {
        val n = DataInputStream(input).readInt()
        if (n < 0 || n > max) throw FrameTooLarge()
        return DataInputStream(input).readNBytes(n).also { if (it.size != n) throw java.io.EOFException() }
    }

    fun writeFrame(out: OutputStream, payload: ByteArray) {
        val n = payload.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        out.write(payload)
        out.flush()
    }

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
}
