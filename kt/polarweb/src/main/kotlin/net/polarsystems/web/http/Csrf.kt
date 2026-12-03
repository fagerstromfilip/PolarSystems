package net.polarsystems.web.http

import io.ktor.http.ContentType
import io.ktor.http.BadContentTypeFormatException
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLDecodeException
import io.ktor.http.renderSetCookieHeader
import io.ktor.http.decodeURLQueryComponent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.contentType
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receive
import io.ktor.util.AttributeKey
import net.polarsystems.web.Keys
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The part of a signed-in session a CSRF token is tied to: the hash of the session token, or null when the request
 * has no session. Task 12 supplies the real one; until then every token is tied to the pre-session cookie.
 */
fun interface CsrfBinding {
    fun sessionTokenHash(call: ApplicationCall): ByteArray?
}

/**
 * Adds a `Set-Cookie` without Ktor's `$x-enc` attribute (it emits it for every encoding but URI). Values are base64url or hex,
 * so they are written raw.
 */
fun ApplicationCall.appendCookie(c: Cookie) {
    response.headers.append(
        HttpHeaders.SetCookie,
        renderSetCookieHeader(
            c.name, c.value, CookieEncoding.RAW, c.maxAge, c.expires, c.domain, c.path, c.secure, c.httpOnly, c.extensions, includeEncoding = false,
        ),
    )
}

const val PRE_SESSION_COOKIE = "__Host-ps_pre"
const val CSRF_FIELD = "_csrf"
const val CSRF_HEADER = "X-CSRF-Token"

private class CsrfSettings(val keys: Keys, val binding: CsrfBinding?)

private val SettingsKey = AttributeKey<CsrfSettings>("polarweb.csrf.settings")
private val PreSessionKey = AttributeKey<ByteArray>("polarweb.csrf.preSession")
private val FormFieldsKey = AttributeKey<List<Pair<String, String>>>("polarweb.formFields")

private val random = SecureRandom()
private val b64 = Base64.getUrlEncoder().withoutPadding()
private val b64d = Base64.getUrlDecoder()
private const val PRE_SESSION_BYTES = 32

private fun ApplicationCall.settings(): CsrfSettings =
    application.attributes.getOrNull(SettingsKey) ?: error("CsrfProtection is not installed")

/** The pre-session value from this call (set earlier in the call, or sent as the cookie), if well-formed. */
private fun ApplicationCall.preSessionBytes(): ByteArray? {
    attributes.getOrNull(PreSessionKey)?.let { return it }
    val raw = request.cookies[PRE_SESSION_COOKIE] ?: return null
    val bytes = try {
        b64d.decode(raw)
    } catch (_: IllegalArgumentException) {
        return null
    }
    return bytes.takeIf { it.size == PRE_SESSION_BYTES }
}

/**
 * Gives a visitor without a session a `__Host-ps_pre` cookie (32 random bytes) so the form can carry a CSRF token.
 * Call it on the GET of the sign-in and sign-up forms; a request that already has one is left alone.
 */
fun ensurePreSession(call: ApplicationCall) {
    if (call.preSessionBytes() != null) return
    val bytes = ByteArray(PRE_SESSION_BYTES).also(random::nextBytes)
    call.attributes.put(PreSessionKey, bytes)
    call.appendCookie(
        Cookie(
            name = PRE_SESSION_COOKIE,
            value = b64.encodeToString(bytes),
            path = "/",
            secure = true,
            httpOnly = true,
            encoding = CookieEncoding.RAW,
            extensions = mapOf("SameSite" to "Lax"),
        ),
    )
}

private fun hmac(key: ByteArray, label: String, binding: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    mac.update(label.toByteArray(Charsets.UTF_8))
    return mac.doFinal(binding)
}

private fun expectedToken(call: ApplicationCall, create: Boolean): ByteArray? {
    val s = call.settings()
    s.binding?.sessionTokenHash(call)?.let { return hmac(s.keys.session, "csrf:sess:", it) }
    if (create) ensurePreSession(call)
    return call.preSessionBytes()?.let { hmac(s.keys.session, "csrf:pre:", it) }
}

/**
 * The token for the hidden `_csrf` field of a form on this page: HMAC-SHA-256 (session key) over `csrf:sess:` plus the
 * session token hash, or `csrf:pre:` plus the pre-session cookie when there is no session (set on demand).
 */
fun csrfToken(call: ApplicationCall): String = b64.encodeToString(expectedToken(call, create = true)!!)

class CsrfConfig {
    lateinit var keys: Keys
    var binding: CsrfBinding? = null
}

private fun parseForm(bytes: ByteArray): List<Pair<String, String>> {
    val text = String(bytes, Charsets.UTF_8)
    if (text.isEmpty()) return emptyList()
    return text.split('&').filter { it.isNotEmpty() }.map { pair ->
        val eq = pair.indexOf('=')
        val name = if (eq < 0) pair else pair.substring(0, eq)
        val value = if (eq < 0) "" else pair.substring(eq + 1)
        try {
            name.decodeURLQueryComponent(plusIsSpace = true) to value.decodeURLQueryComponent(plusIsSpace = true)
        } catch (_: URLDecodeException) {
            throw HttpErrorException(ErrorKind.BAD_REQUEST)
        }
    }
}

private fun constantTimeEquals(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

private fun tokenMatches(call: ApplicationCall, presented: String?): Boolean {
    val expected = expectedToken(call, create = false) ?: return false
    val got = try {
        b64d.decode(presented ?: return false)
    } catch (_: IllegalArgumentException) {
        return false
    }
    return constantTimeEquals(expected, got)
}

/**
 * On every request that is not GET or HEAD: `Sec-Fetch-Site` (when sent) must be `same-origin`, `Origin` must be
 * present and equal `https://<Host>`, and the token must match [csrfToken], from the `_csrf` form field or, for
 * `fetch` requests without a form body, the `X-CSRF-Token` header. Any failure is a 403 "form expired" page that
 * echoes nothing. Urlencoded bodies are parsed here (within the body limit) for [formParams].
 */
val CsrfProtection = createApplicationPlugin("CsrfProtection", ::CsrfConfig) {
    application.attributes.put(SettingsKey, CsrfSettings(pluginConfig.keys, pluginConfig.binding))
    onCall { call ->
        val method = call.request.httpMethod
        if (method == HttpMethod.Get || method == HttpMethod.Head) return@onCall
        val expired = HttpErrorException(ErrorKind.FORM_EXPIRED)
        val headers = call.request.headers
        headers["Sec-Fetch-Site"]?.let { if (it != "same-origin") throw expired }
        val host = headers[HttpHeaders.Host]?.trim()?.lowercase() ?: throw expired
        if (headers[HttpHeaders.Origin] != "https://$host") throw expired

        var fieldToken: String? = null
        val type = try {
            call.request.contentType().withoutParameters()
        } catch (_: BadContentTypeFormatException) {
            throw HttpErrorException(ErrorKind.BAD_REQUEST)
        }
        if (type == ContentType.Application.FormUrlEncoded) {
            val fields = parseForm(call.receive<ByteArray>())
            call.attributes.put(FormFieldsKey, fields)
            fieldToken = fields.filter { it.first == CSRF_FIELD }.singleOrNull()?.second
        }
        val presented = headers[CSRF_HEADER] ?: fieldToken
        if (!tokenMatches(call, presented)) throw expired
    }
}

/**
 * The submitted form fields, each at most its `maxLen` characters. Unknown fields, repeated fields and over-long
 * values are a 400. `_csrf` has been checked already and is not returned. Only fields that were sent appear.
 */
fun formParams(call: ApplicationCall, allowed: Set<String>, maxLen: Map<String, Int>): Map<String, String> {
    require(allowed.all { it in maxLen } && CSRF_FIELD !in allowed) { "every allowed field needs a length cap" }
    val fields = call.attributes.getOrNull(FormFieldsKey) ?: throw HttpErrorException(ErrorKind.BAD_REQUEST)
    val out = LinkedHashMap<String, String>()
    for ((name, value) in fields) {
        if (name == CSRF_FIELD) continue
        if (name !in allowed) throw HttpErrorException(ErrorKind.BAD_REQUEST)
        if (value.length > maxLen.getValue(name)) throw HttpErrorException(ErrorKind.BAD_REQUEST)
        if (out.put(name, value) != null) throw HttpErrorException(ErrorKind.BAD_REQUEST)
    }
    return out
}
