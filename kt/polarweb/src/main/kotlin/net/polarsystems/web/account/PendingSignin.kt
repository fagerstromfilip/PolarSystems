package net.polarsystems.web.account

import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.server.application.ApplicationCall
import net.polarsystems.web.http.appendCookie
import net.polarsystems.web.auth.b64url
import net.polarsystems.web.auth.sha256
import net.polarsystems.web.limit.DeviceId
import java.security.SecureRandom

const val PENDING_COOKIE = "__Host-ps_pending"
const val PENDING_TTL_MS = 5 * 60_000L
const val PENDING_MAX_ATTEMPTS = 5
private const val MAX_PENDING = 10_000

/** A sign-in that passed the password and waits for the second step. [trusted] is the device cookie's device, if it counted. */
class Pending(val accountId: ByteArray, val trusted: DeviceId?, val expiresAt: Long, var wrong: Int = 0)

/**
 * In-memory store of sign-ins between the password and the second step, keyed by SHA-256 of the `__Host-ps_pending`
 * cookie value. A pending sign-in lasts 5 minutes and allows [PENDING_MAX_ATTEMPTS] tries. Bounded:
 * when full, the oldest goes. Lost on restart, which only means starting again from the password.
 */
class PendingSignins(private val clock: () -> Long, private val rng: SecureRandom = SecureRandom()) {
    private val map = object : LinkedHashMap<String, Pending>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pending>) = size > MAX_PENDING
    }

    private fun key(token: String) = b64url.encodeToString(sha256(token))

    /** The cookie value for a new pending sign-in. */
    fun create(accountId: ByteArray, trusted: DeviceId?): String {
        val token = b64url.encodeToString(ByteArray(32).also(rng::nextBytes))
        synchronized(map) { map[key(token)] = Pending(accountId, trusted, clock() + PENDING_TTL_MS) }
        return token
    }

    fun get(token: String?): Pending? {
        if (token == null || token.length > 64) return null
        return synchronized(map) {
            val p = map[key(token)] ?: return null
            if (clock() >= p.expiresAt) { map.remove(key(token)); null } else p
        }
    }

    /**
     * Counts a try before it is checked, so parallel requests cannot all get a free guess. Returns how many tries are used
     * now; null when the sign-in is gone or had none left (it is dropped then). A try that was not a real guess is [refund]ed.
     */
    fun begin(token: String): Int? = synchronized(map) {
        val p = map[key(token)] ?: return null
        if (p.wrong >= PENDING_MAX_ATTEMPTS) { map.remove(key(token)); return null }
        ++p.wrong
    }

    fun refund(token: String) {
        synchronized(map) { map[key(token)]?.let { if (it.wrong > 0) it.wrong-- } }
    }

    fun drop(token: String) {
        synchronized(map) { map.remove(key(token)) }
    }
}

fun ApplicationCall.pendingCookie(): String? = request.cookies[PENDING_COOKIE]

fun ApplicationCall.setPendingCookie(token: String) {
    appendCookie(
        Cookie(
            name = PENDING_COOKIE, value = token, path = "/", secure = true, httpOnly = true,
            maxAge = (PENDING_TTL_MS / 1000).toInt(), encoding = CookieEncoding.RAW, extensions = mapOf("SameSite" to "Lax"),
        ),
    )
}

fun ApplicationCall.clearCookie(name: String) {
    appendCookie(
        Cookie(name = name, value = "", path = "/", secure = true, httpOnly = true, maxAge = 0, encoding = CookieEncoding.RAW, extensions = mapOf("SameSite" to "Lax")),
    )
}
