package net.polarsystems.web.auth

import net.polarsystems.web.config.WEB_TUNING
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.web.WebLog
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.GZIPInputStream
import kotlin.coroutines.cancellation.CancellationException

interface PwnedCheck {
    suspend fun isPwned(password: String): Boolean
}

internal fun sha1Hex(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }

/** The bundled 100,000 most common passwords (`common-passwords.txt.gz`, see NOTICE.md), held as SHA-1 hex. */
class CommonList : PwnedCheck {
    private val hashes: Set<String> by lazy {
        val stream = CommonList::class.java.getResourceAsStream("/common-passwords.txt.gz")
            ?: throw IllegalStateException("missing resource common-passwords.txt.gz")
        GZIPInputStream(stream).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotEmpty() }.mapTo(HashSet(200_000)) { sha1Hex(it) }
        }
    }

    override suspend fun isPwned(password: String): Boolean = sha1Hex(password) in hashes
}

/**
 * Have I Been Pwned range API (k-anonymity): only the first 5 hex characters of the SHA-1 leave the server, with
 * `Add-Padding: true`. Any error, timeout or odd answer uses [fallback] and logs `hibp-fallback` (never the password).
 */
class HibpPwned(
    private val http: HttpClient,
    private val fallback: PwnedCheck,
    private val baseUrl: String = "https://api.pwnedpasswords.com",
    private val timeout: Duration = Duration.ofSeconds(WEB_TUNING["password.pwned_timeout_secs"]),
) : PwnedCheck {
    override suspend fun isPwned(password: String): Boolean {
        val sha = sha1Hex(password)
        return try {
            // null is this call's own timeout; a cancellation or timeout from the caller still passes through.
            val body = range(sha.substring(0, 5))
            if (body == null) {
                WebLog.event("hibp-fallback")
                fallback.isPwned(password)
            } else {
                inRange(sha.substring(5), body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            WebLog.event("hibp-fallback")
            fallback.isPwned(password)
        }
    }

    private suspend fun range(prefix: String): String? {
        val request = HttpRequest.newBuilder(URI.create("${baseUrl.trimEnd('/')}/range/$prefix"))
            .header("Add-Padding", "true").timeout(timeout).GET().build()
        var stream: InputStream? = null
        try {
            return withTimeoutOrNull(timeout.toMillis()) {
                val response = http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).await()
                stream = response.body()
                if (response.statusCode() != 200) throw IllegalStateException("status")
                runInterruptible(Dispatchers.IO) {
                    val bytes = stream!!.readNBytes(MAX_BODY + 1)
                    if (bytes.size > MAX_BODY) throw IllegalStateException("too large")
                    String(bytes, Charsets.US_ASCII)
                }
            }
        } finally {
            runCatching { stream?.close() }
        }
    }

    /** Lines are `SUFFIX:COUNT`; padding lines have count 0 and are not matches. Every line is compared, in constant time. */
    private fun inRange(suffix: String, body: String): Boolean {
        val want = suffix.toByteArray(Charsets.US_ASCII)
        var found = false
        for (line in body.lineSequence()) {
            val (s, count) = line.trim().split(':', limit = 2).let { it[0] to it.getOrElse(1) { "0" } }
            val same = MessageDigest.isEqual(s.uppercase().toByteArray(Charsets.US_ASCII), want)
            if (same && count.trim().toLongOrNull().let { it != null && it > 0 }) found = true
        }
        return found
    }

    private companion object {
        const val MAX_BODY = 1 shl 20
    }
}
