package net.polarsystems.web.auth

import net.polarsystems.web.config.WEB_TUNING
import com.nulabinc.zxcvbn.Zxcvbn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

const val PASSWORD_MAX_BYTES = 8192
val PASSWORD_MIN_CODEPOINTS: Int get() = WEB_TUNING["password.min_length"].toInt()
private const val ESTIMATOR_CODEPOINTS = 256
private const val MIN_IDENTITY_PART = 3

sealed interface PolicyResult {
    data object Ok : PolicyResult

    /** [reasons] are i18n keys (`web-account.ftl`): `pw-too-short`, `pw-too-long`, `pw-weak`, `pw-contains-identity`, `pw-breached`. */
    data class Refused(val reasons: List<String>) : PolicyResult
}

/**
 * The password rules. The password is NFC-normalised for the length count and the identity check only; it is never
 * trimmed or changed. The estimator sees at most the first 256 code points (it is quadratic). The breach check runs only
 * when nothing else refused the password.
 */
class PasswordPolicy(private val pwned: PwnedCheck) {
    suspend fun evaluate(password: String, email: String, displayName: String): PolicyResult {
        // A UTF-16 char is at least one byte, so this also bounds the work below.
        if (password.length > PASSWORD_MAX_BYTES || password.toByteArray(Charsets.UTF_8).size > PASSWORD_MAX_BYTES) {
            return PolicyResult.Refused(listOf("pw-too-long"))
        }
        val reasons = mutableListOf<String>()
        val nfc = Normalizer.normalize(password, Normalizer.Form.NFC)
        if (nfc.codePointCount(0, nfc.length) < PASSWORD_MIN_CODEPOINTS) reasons += "pw-too-short"
        val head = password.substring(0, password.offsetByCodePoints(0, minOf(ESTIMATOR_CODEPOINTS, password.codePointCount(0, password.length))))
        val parts = identityParts(email, displayName)
        if (withContext(Dispatchers.Default) { zxcvbn.measure(head, parts).score } < 4) reasons += "pw-weak"
        val lower = nfc.lowercase(Locale.ROOT)
        if (parts.any { it in lower }) reasons += "pw-contains-identity"
        if (reasons.isEmpty() && pwned.isPwned(password)) reasons += "pw-breached"
        return if (reasons.isEmpty()) PolicyResult.Ok else PolicyResult.Refused(reasons)
    }

    /** Lowercase pieces of 3 or more characters: the whole local part, the domain and its labels (not the last), the display name and its words. */
    private fun identityParts(email: String, displayName: String): List<String> {
        val at = email.lastIndexOf('@')
        val local = if (at >= 0) email.substring(0, at) else email
        val domain = if (at >= 0) email.substring(at + 1) else ""
        val labels = domain.split('.').dropLast(1)
        val split = Regex("[^\\p{L}\\p{N}]+")
        return (listOf(local, domain, displayName) + local.split(split) + labels + displayName.split(split))
            .map { Normalizer.normalize(it, Normalizer.Form.NFC).lowercase(Locale.ROOT).trim() }
            .filter { it.codePointCount(0, it.length) >= MIN_IDENTITY_PART }
            .distinct()
    }

    private companion object {
        val zxcvbn = Zxcvbn()
    }
}
