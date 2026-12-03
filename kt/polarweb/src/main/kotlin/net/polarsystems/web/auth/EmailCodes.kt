package net.polarsystems.web.auth

import net.polarsystems.web.config.WEB_TUNING
import net.polarsystems.web.db.Codes
import java.security.SecureRandom
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.sql.SQLException
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private fun SQLException.isUniqueViolation() =
    (this as? SQLiteException)?.resultCode.let { it == SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY || it == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE }

val EMAIL_CODE_TTL_MS: Long get() = WEB_TUNING["signin.email_code_minutes"] * 60_000

enum class CodePurpose(val db: String) { VERIFY("verify"), RESET("reset"), EMAIL_CHANGE("email-change") }

class IssuedCode(val code8: String, val linkToken: String) {
    override fun toString() = "IssuedCode(redacted)"
}

class Consumed(val accountId: ByteArray, val newEmailNorm: String?, val newEmailDisplay: String? = null)

/**
 * Single-use emailed proofs: an 8-digit code (typed on the page, so the account is known) and a 256-bit link token.
 * Both are stored as HMAC-SHA-256 under [key] (the session key) with the label `email-code:`; they expire after 15 minutes
 * and each account and purpose keeps at most 3 open issues. [consume] is one atomic UPDATE.
 */
class EmailCodes(
    private val codes: Codes,
    key: ByteArray,
    private val clock: () -> Long,
    private val rng: SecureRandom = SecureRandom(),
) {
    // Both this label and `recovery:` (RecoveryCodes) hang on the same session_key: rotating it invalidates every open email code and every recovery code.
    private val hmacKey = SecretKeySpec(key.copyOf(), "HmacSHA256")

    fun issue(accountId: ByteArray, purpose: CodePurpose, newEmailNorm: String? = null, newEmailDisplay: String? = null): IssuedCode {
        val now = clock()
        var attempt = 0
        while (true) {
            val code = "%08d".format(Locale.ROOT, rng.nextInt(100_000_000))
            val token = newToken(rng)
            try {
                codes.insertIssue(accountId, purpose.db, newEmailNorm, codeHash(accountId, code), tokenHash(token), now, now + EMAIL_CODE_TTL_MS, newEmailDisplay)
                return IssuedCode(code, token)
            } catch (e: SQLException) {
                // Only a repeated hash (same code for this account, or a repeated token) is worth another try; anything else is real.
                if (!e.isUniqueViolation() || ++attempt >= 5) throw e
            }
        }
    }

    /** Null when the value is unknown, already used, expired, for another purpose or (for a code) another account. */
    fun consume(accountId: ByteArray?, purpose: CodePurpose, codeOrToken: String): Consumed? {
        val hash = hashOf(accountId, codeOrToken) ?: return null
        return codes.consume(hash, accountId, purpose.db, clock())?.let { Consumed(it.accountId, it.newEmailNorm, it.newEmailDisplay) }
    }

    /** What [consume] would return, without using the value up. */
    fun peek(accountId: ByteArray?, purpose: CodePurpose, codeOrToken: String): Consumed? {
        val hash = hashOf(accountId, codeOrToken) ?: return null
        return codes.peek(hash, accountId, purpose.db, clock())?.let { Consumed(it.accountId, it.newEmailNorm, it.newEmailDisplay) }
    }

    private fun hashOf(accountId: ByteArray?, codeOrToken: String): ByteArray? {
        val s = codeOrToken.trim()
        if (s.isEmpty() || s.length > 64) return null
        val isCode = s.length == 8 && s.all { it in '0'..'9' }
        return if (isCode) codeHash(accountId ?: return null, s) else tokenHash(s)
    }

    private fun hmac(vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(hmacKey)
        update("email-code:".toByteArray())
        for (p in parts) update(p)
        doFinal()
    }

    /** The account is part of a code's hash, so two accounts can hold the same 8 digits. Tokens never contain `:`. */
    private fun codeHash(accountId: ByteArray, code: String) = hmac(accountId, ":".toByteArray(), code.toByteArray())
    private fun tokenHash(token: String) = hmac(token.toByteArray())
}
