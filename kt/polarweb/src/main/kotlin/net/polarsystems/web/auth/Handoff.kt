package net.polarsystems.web.auth

import net.polarsystems.web.config.WEB_TUNING
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import net.polarsystems.web.http.respondCrossHostRedirect
import net.polarsystems.web.http.appendCookie
import net.polarsystems.web.account.staticRoutes
import net.polarsystems.web.config.Hosts
import net.polarsystems.web.db.Sessions
import net.polarsystems.web.http.CsrfBinding
import net.polarsystems.web.http.hostFor
import net.polarsystems.web.http.hostRoute
import net.polarsystems.web.http.requestHost
import net.polarsystems.web.http.safeNext
import net.polarsystems.webui.Site
import java.security.SecureRandom

val HANDOFF_TTL_MS: Long get() = WEB_TUNING["sessions.handoff_secs"] * 1000

const val HANDOFF_COOKIE = "__Host-ps_handoff"

/**
 * One-time codes (60 s) that move a sign-in from account to dash. Only SHA-256 of a code is stored. A code is made for the
 * browser that asked for it: the dash host puts a random nonce in `__Host-ps_handoff` and sends SHA-256 of it along, so a
 * code that someone else's browser holds (login CSRF) cannot be redeemed in this one.
 */
class Handoff(private val store: Sessions, private val clock: () -> Long, private val rng: SecureRandom = SecureRandom()) {
    /** [nonceHash] is SHA-256 of the dash browser's nonce (32 bytes). */
    fun issue(signinId: SigninId, nonceHash: ByteArray): String {
        require(nonceHash.size == 32) { "nonce hash must be 32 bytes" }
        val code = newToken(rng)
        store.insertHandoff(sha256(code), signinId.bytes, nonceHash, clock() + HANDOFF_TTL_MS)
        return code
    }

    fun newNonce(): String = newToken(rng)

    /** The sign-in the code belongs to; null if unknown, used, expired, made for another browser or the sign-in has ended. Atomic and single use. */
    fun redeem(code: String?, nonce: String?): SigninId? {
        if (code == null || code.length > 64 || nonce == null || nonce.length > 64) return null
        return store.redeemHandoff(sha256(code), sha256(nonce), clock())?.let(::SigninId)
    }
}

fun ApplicationCall.sessionCookie(site: Site): String? = request.cookies[cookieName(site)]

fun ApplicationCall.setSessionCookie(site: Site, token: String) {
    appendCookie(
        Cookie(
            name = cookieName(site),
            value = token,
            path = "/",
            secure = true,
            httpOnly = true,
            encoding = CookieEncoding.RAW,
            extensions = mapOf("SameSite" to "Lax", "Max-Age" to SESSION_MAX_AGE_SECS.toString()),
        ),
    )
}

/** Ties CSRF tokens to the hash of the valid session cookie of the site the request is for. */
fun sessionCsrfBinding(sessions: SessionService, hosts: Hosts): CsrfBinding = CsrfBinding { call ->
    val site = if (requestHost(call) == hosts.hostFor(Site.DASH)) Site.DASH else Site.ACCOUNT
    val token = call.sessionCookie(site)
    if (token != null && sessions.resolve(token, site) != null) sha256(token) else null
}

private fun url(host: String, path: String, vararg params: Pair<String, String>) =
    "https://$host$path?" + params.joinToString("&") { "${it.first}=${it.second.encodeURLParameter()}" }

private val NONCE_HASH_LEN = 43 // base64url of 32 bytes

private fun nonceHashParam(raw: String?): ByteArray? {
    if (raw == null || raw.length != NONCE_HASH_LEN) return null
    return try { java.util.Base64.getUrlDecoder().decode(raw).takeIf { it.size == 32 } } catch (_: IllegalArgumentException) { null }
}

/**
 * Handoff routes. URLs are built from the configured hosts only, never from the request's Host. Dash pages send people to
 * account `/handoff` without a nonce; account bounces them through dash `/handoff/start`, which sets the nonce cookie in
 * that browser and comes back with its hash.
 */
fun Route.handoffRoutes(sessions: SessionService, handoff: Handoff, hosts: Hosts) {
    val account = hosts.hostFor(Site.ACCOUNT)!!
    val dash = hosts.hostFor(Site.DASH)!!
    hostRoute(Site.ACCOUNT) {
        get("/handoff") {
            val next = safeNext(call.request.queryParameters["next"], Site.DASH)
            val principal = sessions.resolve(call.sessionCookie(Site.ACCOUNT), Site.ACCOUNT)
            val nonceHash = nonceHashParam(call.request.queryParameters["h"])
            when {
                principal == null -> call.respondRedirect("/")
                nonceHash == null -> call.respondCrossHostRedirect(url(dash, "/handoff/start", "next" to next))
                else -> call.respondCrossHostRedirect(url(dash, "/handoff/redeem", "code" to handoff.issue(principal.signinId, nonceHash), "next" to next))
            }
        }
    }
    hostRoute(Site.DASH) {
        staticRoutes()
        get("/handoff/start") {
            val next = safeNext(call.request.queryParameters["next"], Site.DASH)
            val nonce = handoff.newNonce()
            call.appendCookie(
                Cookie(
                    name = HANDOFF_COOKIE, value = nonce, path = "/", secure = true, httpOnly = true, maxAge = (HANDOFF_TTL_MS * 2 / 1000).toInt(),
                    encoding = CookieEncoding.RAW, extensions = mapOf("SameSite" to "Lax"),
                ),
            )
            call.respondCrossHostRedirect(url(account, "/handoff", "next" to next, "h" to b64url.encodeToString(sha256(nonce))))
        }
        get("/handoff/redeem") {
            val next = safeNext(call.request.queryParameters["next"], Site.DASH)
            val signin = handoff.redeem(call.request.queryParameters["code"], call.request.cookies[HANDOFF_COOKIE])
            val token = signin?.let { sessions.attach(it, Site.DASH) }
            call.appendCookie(Cookie(name = HANDOFF_COOKIE, value = "", path = "/", secure = true, httpOnly = true, maxAge = 0, encoding = CookieEncoding.RAW, extensions = mapOf("SameSite" to "Lax")))
            if (token == null) call.respondRedirect("/") else {
                call.setSessionCookie(Site.DASH, token)
                call.respondRedirect(next)
            }
        }
        get("/") {
            if (sessions.resolve(call.sessionCookie(Site.DASH), Site.DASH) == null) {
                call.respondCrossHostRedirect(url(account, "/handoff", "next" to "/"))
            } else call.respondText("dash")
        }
    }
}
