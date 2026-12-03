package net.polarsystems.web.auth

import net.polarsystems.web.db.Factors
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
const val RECOVERY_CODE_COUNT = 10
private const val CODE_LEN = 10

/**
 * Ten recovery codes per account: 10 Crockford base32 characters each, shown as `XXXXX-XXXXX`, stored only as
 * HMAC-SHA-256([key], "recovery:" + code). A code can be seen once, when it is generated; [generate] replaces every
 * old code in one transaction and [consume] uses a code up with one atomic update.
 */
class RecoveryCodes(
    private val factors: Factors,
    private val key: ByteArray,
    private val clock: () -> Long,
    private val rng: SecureRandom = SecureRandom(),
) {
    /** A new set not yet stored: the codes to show once, and their hashes for [Factors.confirmPending] or [Factors.replaceRecovery]. */
    class Fresh(val shown: List<String>, val hashes: List<ByteArray>)

    fun fresh(): Fresh {
        val raw = LinkedHashSet<String>()
        while (raw.size < RECOVERY_CODE_COUNT) raw += String(CharArray(CODE_LEN) { CROCKFORD[rng.nextInt(32)] })
        return Fresh(raw.map { it.substring(0, 5) + "-" + it.substring(5) }, raw.map(::hash))
    }

    /** New codes replacing the old, or null when the account has no passkey or authenticator app (checked in the write's transaction). */
    fun generateIfFactor(accountId: ByteArray): List<String>? =
        fresh().let { f -> f.shown.takeIf { factors.replaceRecoveryIfFactor(accountId, f.hashes) } }

    fun generate(accountId: ByteArray): List<String> = fresh().also { factors.replaceRecovery(accountId, it.hashes) }.shown

    /** Case-insensitive; ignores `-` and spaces; reads O as 0 and I or L as 1. True for exactly one caller per code. */
    fun consume(accountId: ByteArray, input: String): Boolean {
        val norm = input.uppercase().filter { it != '-' && !it.isWhitespace() }
            .replace('O', '0').replace('I', '1').replace('L', '1')
        if (norm.length != CODE_LEN || !norm.all { it in CROCKFORD }) return false
        return factors.consumeRecovery(accountId, hash(norm), clock())
    }

    fun remaining(accountId: ByteArray): Int = factors.recoveryRemaining(accountId)

    private fun hash(norm: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal("recovery:$norm".toByteArray())
}
