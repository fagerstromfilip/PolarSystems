package net.polarsystems.web.auth

import net.polarsystems.web.config.WEB_TUNING
import net.polarsystems.web.db.Sessions
import net.polarsystems.webui.Site
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

const val ACCOUNT_COOKIE = "__Host-ps_account"
const val DASH_COOKIE = "__Host-ps_dash"
val IDLE_MS: Long get() = WEB_TUNING["sessions.idle_hours"] * 3_600_000
val TOTAL_MS: Long get() = WEB_TUNING["sessions.total_days"] * 86_400_000
const val TOUCH_INTERVAL_MS = 60_000L
val SESSION_MAX_AGE_SECS: Long get() = WEB_TUNING["sessions.total_days"] * 86_400

class SigninId(val bytes: ByteArray) {
    override fun equals(other: Any?) = other is SigninId && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
}

class NewSession(val token: String, val signinId: SigninId)
class Principal(val accountId: ByteArray, val signinId: SigninId, val stepUpAt: Long?, val isOwner: Boolean, val stepUpStrong: Boolean = false)
class SigninView(val id: SigninId, val deviceLabel: String, val ipDisplay: String, val createdAt: Long, val lastSeenAt: Long, val stepUpAt: Long?)

internal val b64url: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
internal fun sha256(s: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
internal fun newToken(rng: SecureRandom): String = b64url.encodeToString(ByteArray(32).also(rng::nextBytes))

internal fun Site.key(): String = when (this) {
    Site.ACCOUNT -> "account"
    Site.DASH -> "dash"
    else -> throw IllegalArgumentException("no sessions for $this")
}

fun cookieName(site: Site): String = if (site == Site.DASH) DASH_COOKIE else ACCOUNT_COOKIE

/** Sign-ins and their per-site sessions. Times come from [clock] (unix ms). Only SHA-256 of a token is stored. */
class SessionService(private val store: Sessions, private val clock: () -> Long, private val rng: SecureRandom = SecureRandom()) {
    fun startSignin(accountId: ByteArray, deviceLabel: String, ipDisplay: String, site: Site): NewSession {
        val id = ByteArray(16).also(rng::nextBytes)
        val token = newToken(rng)
        store.insertSignin(id, accountId, clock(), deviceLabel, ipDisplay, site.key(), sha256(token))
        return NewSession(token, SigninId(id))
    }

    /** Null when the token is unknown, for another site, ended, 12 h idle or 30 days old. Updates last-seen at most once a minute. */
    fun resolve(token: String?, site: Site): Principal? {
        if (token == null || token.length > 64) return null
        val hash = sha256(token)
        val row = store.find(hash, site.key()) ?: return null
        val now = clock()
        if (now - row.sessionLastSeenAt > IDLE_MS || now - row.signinCreatedAt > TOTAL_MS) return null
        if (now - row.sessionLastSeenAt >= TOUCH_INTERVAL_MS) store.touch(hash, row.signinId, now)
        return Principal(row.accountId, SigninId(row.signinId), row.stepUpAt, row.isOwner, row.stepUpStrong)
    }

    /** A fresh token for [site] replacing the old one; the 30-day cap still counts from the sign-in. */
    fun rotate(principal: Principal, site: Site): String {
        val token = newToken(rng)
        check(store.replaceSession(principal.signinId.bytes, site.key(), sha256(token), clock())) { "sign-in has ended" }
        return token
    }

    /** A session for [site] on an existing, active sign-in (the dash side of a handoff); null if it has ended. */
    fun attach(signinId: SigninId, site: Site): String? {
        val token = newToken(rng)
        return token.takeIf { store.attachSession(signinId.bytes, site.key(), sha256(token), clock()) }
    }

    fun markStepUp(principal: Principal, strong: Boolean) = store.markStepUp(principal.signinId.bytes, clock(), strong)

    fun end(signinId: SigninId) = store.end(signinId.bytes, clock())

    fun endAllExcept(accountId: ByteArray, keep: SigninId?) = store.endAllExcept(accountId, keep?.bytes, clock())

    fun list(accountId: ByteArray): List<SigninView> =
        store.list(accountId).map { SigninView(SigninId(it.id), it.deviceLabel, it.ipDisplay, it.createdAt, it.lastSeenAt, it.stepUpAt) }
}
