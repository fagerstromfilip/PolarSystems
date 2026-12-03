package net.polarsystems.web.auth

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 4648 base32 without padding. */
internal fun base32(bytes: ByteArray, alphabet: String = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"): String {
    val out = StringBuilder()
    var buffer = 0
    var bits = 0
    for (b in bytes) {
        buffer = (buffer shl 8) or (b.toInt() and 0xff)
        bits += 8
        while (bits >= 5) {
            out.append(alphabet[(buffer shr (bits - 5)) and 31])
            bits -= 5
        }
        buffer = buffer and ((1 shl bits) - 1)
    }
    if (bits > 0) out.append(alphabet[(buffer shl (5 - bits)) and 31])
    return out.toString()
}

/** RFC 6238 with HMAC-SHA-1, 6 digits and a 30 second step; a code is accepted one step either way. */
object Totp {
    const val STEP_MS = 30_000L
    const val SECRET_BYTES = 20

    fun code(secret: ByteArray, step: Long): String {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret, "HmacSHA1")) }
        val counter = ByteArray(8) { i -> (step ushr (56 - 8 * i)).toByte() }
        val h = mac.doFinal(counter)
        val off = h[h.size - 1].toInt() and 0x0f
        val bin = ((h[off].toInt() and 0x7f) shl 24) or ((h[off + 1].toInt() and 0xff) shl 16) or
            ((h[off + 2].toInt() and 0xff) shl 8) or (h[off + 3].toInt() and 0xff)
        return (bin % 1_000_000).toString().padStart(6, '0')
    }

    /**
     * The step [code] matches within one step of [nowMs], or null. A step at or below [lastStep] is refused, so a code
     * works once. All three candidates are always compared, in constant time.
     */
    fun verify(secret: ByteArray, code: String, nowMs: Long, lastStep: Long?): Long? {
        if (code.length != 6 || !code.all { it in '0'..'9' }) return null
        val now = nowMs / STEP_MS
        val given = code.toByteArray(Charsets.US_ASCII)
        var matched: Long? = null
        for (step in now - 1..now + 1) {
            val ok = MessageDigest.isEqual(code(secret, step).toByteArray(Charsets.US_ASCII), given)
            if (ok && (lastStep == null || step > lastStep)) matched = step
        }
        return matched
    }

    /** `otpauth://` URI for an authenticator app: issuer `PolarSystems`, label `PolarSystems:<email>`. */
    fun uri(secret: ByteArray, emailDisplay: String): String {
        val label = java.net.URLEncoder.encode(emailDisplay, Charsets.UTF_8).replace("+", "%20")
        return "otpauth://totp/PolarSystems:$label?secret=${base32(secret)}&issuer=PolarSystems&algorithm=SHA1&digits=6&period=30"
    }
}
