package net.polarsystems.polarbot.web

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GuildOAuth
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.visibility.VisibilityService
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// OAuth callback web server (Rust `web/mod.rs`), on `[web] bind` behind nginx at `public_url`.
// Routes: `GET /oauth/callback?code&state`, `GET /healthz` (`ok`), `GET /status` and `GET /status.json` (public status, no personal
// data; HEAD allowed on the last three). 10 s request timeout, no CORS, minimal HTML.
// Pages never reflect request input or internal detail; everything shown is a fixed translated string, HTML-escaped
// anyway. Codes, states and tokens are never logged.

const val REQUEST_TIMEOUT_MS: Long = 10_000

/** Longest `code` we accept (Discord's are ~30 characters). */
internal const val MAX_CODE_LEN = 512

/** Longest scope string we store. */
private const val MAX_SCOPE_LEN = 512

/** Page names used by the callback (each has a `visibility-web-<name>-title` and `-body` key). */
val PAGES: List<String> = listOf("success", "bad-link", "cancelled", "missing-scope", "failed", "unavailable")

private val SECURITY_HEADERS = listOf(
    "Content-Security-Policy" to "default-src 'none'; style-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    "X-Content-Type-Options" to "nosniff",
    "X-Frame-Options" to "DENY",
    // The callback URL carries the code; never leak it in a Referer.
    "Referrer-Policy" to "no-referrer",
    "Cache-Control" to "no-store",
)

/** Escapes text for HTML element content and attribute values. */
fun htmlEscape(s: String): String = buildString(s.length) {
    for (c in s) {
        when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(c)
        }
    }
}

private const val CSS_PATH = "/static/polar.css"
private const val SOURCE_URL = "https://github.com/fagerstromfilip/PolarSystems"

/** The shared stylesheet, bundled from `kt/polar-web-ui` at build time (the bot does not depend on that module). */
private val POLAR_CSS: String? by lazy {
    WebServer::class.java.getResourceAsStream("/static/polar.css")?.use { String(it.readBytes(), Charsets.UTF_8) }
}

/** What the footer's theme links and `data-theme` need from the request; set around [WebServer.respond]. */
internal class ThemeChrome(val theme: String?, val accountBase: String?, val pageUrl: String)

private val themeChrome = ThreadLocal<ThemeChrome?>()

/** `light` or `dark` from the `ps_theme` cookie of a `Cookie` header; anything else is null (follow the system). */
internal fun themeFromCookie(header: String?): String? =
    header?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("ps_theme=") }?.substringAfter('=')?.takeIf { it == "light" || it == "dark" }

/** The account site next to the bot (`https://bot[-testing].host` gives `https://account[-testing].host`); null for any other shape, and then no theme links. */
internal fun accountBaseOf(publicUrl: String): String? =
    Regex("^(https://)bot(-testing)?(\\.[^/]+)/*$").find(publicUrl)?.destructured?.let { (scheme, testing, rest) -> "${scheme}account$testing$rest" }

private fun themeLinks(c: ThemeChrome?): String {
    if (c?.accountBase == null) return ""
    val next = java.net.URLEncoder.encode(c.pageUrl, Charsets.UTF_8)
    return "<nav aria-label=\"Theme\">Theme:" + listOf("light" to "Light", "dark" to "Dark", "system" to "System").joinToString("") { (v, label) ->
        "<a href=\"${c.accountBase}/theme?set=$v&amp;next=$next\"${if ((c.theme ?: "system") == v) " aria-current=\"true\"" else ""}>$label</a>"
    } + "</nav>"
}

/**
 * A page in the shared design: the same markup and class names as `renderPage` in `kt/polar-web-ui` (skip link, header
 * with brand, `main#main`, footer), written by hand so the bot needs neither that module nor kotlinx.html.
 * [bodyHtml] is trusted markup; callers escape their text.
 */
internal fun sharedPage(title: String, bodyHtml: String): String =
    "<!DOCTYPE html>\n<html lang=\"en\"${themeChrome.get()?.theme?.let { " data-theme=\"$it\"" }.orEmpty()}><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<meta name=\"color-scheme\" content=\"light dark\"><title>${htmlEscape(title)}</title>" +
        "<link href=\"$CSS_PATH\" rel=\"stylesheet\"></head>" +
        "<body class=\"site-bot\"><a href=\"#main\" class=\"skip-link\">Skip to main content</a>" +
        "<header class=\"site-header\"><div class=\"bar\"><a href=\"/\" class=\"brand\">PolarSystems<small>PolarBot</small></a></div></header>" +
        "<div class=\"banner\"></div><main id=\"main\">$bodyHtml</main>" +
        "<footer class=\"site-footer\"><div class=\"footer-inner\">" +
        "<p>PolarSystems is free software, released under the AGPL-3.0.</p>" +
        "<nav aria-label=\"Footer\"><ul><li><a href=\"$SOURCE_URL\">Source code</a></li>" +
        "<li><a href=\"https://polarsystems.net/privacy\">Privacy</a></li>" +
        "<li><a href=\"https://polarsystems.net/terms\">Terms</a></li><li><a href=\"https://polarsystems.net/cookies\">Cookies</a></li>" +
        "<li><a href=\"https://polarsystems.net/security\">Security</a></li></ul></nav>" +
        themeLinks(themeChrome.get()) + "</div></footer></body></html>"

/** A response: status, content type, body and, when it may be cached, its `Cache-Control` (default `no-store`). */
class WebResponse(val status: Int, val contentType: String, val body: String, val cacheControl: String? = null)

/** What `/status` and `/status.json` show: nothing about people or servers except how many there are. */
data class StatusSnapshot(
    val version: String,
    val channel: String,
    /** Unix seconds the bot started. */
    val startedAt: Long,
    val guilds: Int,
    /** `null` while the gateway has no measurement yet. */
    val gatewayPingMs: Long?,
)

/** How long a status answer may be cached by clients and nginx. */
const val STATUS_MAX_AGE_SECS = 30

private fun jsonString(s: String): String = buildString(s.length + 2) {
    append('"')
    for (c in s) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }
    append('"')
}

private fun isoUtc(secs: Long): String = java.time.Instant.ofEpochSecond(secs).toString()

/** `3 d 4 h`, `4 h 5 min`, `5 min 2 s`, `7 s`: the two largest non-zero units. */
internal fun humanUptime(secs: Long): String {
    val s = secs.coerceAtLeast(0)
    val parts = listOf(s / 86_400 to "d", s % 86_400 / 3_600 to "h", s % 3_600 / 60 to "min", s % 60 to "s")
    return parts.dropWhile { it.first == 0L }.take(2).filter { it.first > 0 }.ifEmpty { listOf(0L to "s") }.joinToString(" ") { "${it.first} ${it.second}" }
}

/** The `/status.json` body. */
internal fun statusJson(s: StatusSnapshot, now: Long): String = buildString {
    append("{\"version\":").append(jsonString(s.version))
    append(",\"channel\":").append(jsonString(s.channel))
    append(",\"uptimeSecs\":").append((now - s.startedAt).coerceAtLeast(0))
    append(",\"guilds\":").append(s.guilds)
    append(",\"gatewayPingMs\":").append(s.gatewayPingMs?.toString() ?: "null")
    append(",\"startedAt\":").append(jsonString(isoUtc(s.startedAt)))
    append('}')
}

/** The `/status` page: fixed English text and the same numbers; no script and no inline style (the CSP forbids both; only the shared stylesheet loads). */
internal fun statusHtml(s: StatusSnapshot, now: Long): String {
    fun row(label: String, value: String) = "<dt>${htmlEscape(label)}</dt><dd>${htmlEscape(value)}</dd>"
    return sharedPage(
        "PolarBot status",
        "<h1>PolarBot status</h1><p>PolarBot is running.</p><dl>" +
            row("Version", s.version) + row("Channel", s.channel) +
            row("Uptime", humanUptime(now - s.startedAt)) + row("Running since", isoUtc(s.startedAt)) +
            row("Servers", s.guilds.toString()) +
            row("Gateway ping", s.gatewayPingMs?.let { "$it ms" } ?: "not measured yet") +
            "</dl><p><a href=\"/status.json\">status.json</a></p>",
    )
}

fun fixedPage(status: Int, title: String, body: String): WebResponse {
    val t = htmlEscape(title)
    val b = htmlEscape(body)
    return WebResponse(
        status,
        "text/html; charset=utf-8",
        sharedPage(title, "<h1>$t</h1><p>$b</p>"),
    )
}

/** `code`, `state` and `error` from the query string. */
data class CallbackParams(val code: String? = null, val state: String? = null, val error: String? = null)

private fun hexValue(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}

/** `application/x-www-form-urlencoded` decoding as the WHATWG URL spec (Rust `form_urlencoded`): lenient about bad `%`. */
internal fun formDecode(s: String): String {
    val bytes = s.replace('+', ' ').toByteArray()
    val out = ByteArrayOutputStream(bytes.size)
    var i = 0
    while (i < bytes.size) {
        val b = bytes[i]
        if (b == '%'.code.toByte() && i + 2 < bytes.size) {
            val hi = hexValue(bytes[i + 1].toInt().toChar())
            val lo = hexValue(bytes[i + 2].toInt().toChar())
            if (hi >= 0 && lo >= 0) {
                out.write(hi * 16 + lo)
                i += 3
                continue
            }
        }
        out.write(b.toInt())
        i++
    }
    // Invalid UTF-8 becomes U+FFFD, as Rust's `String::from_utf8_lossy`.
    return String(out.toByteArray(), Charsets.UTF_8)
}

/** A repeated `code`, `state` or `error` makes the whole query invalid (`null`), so there is no ambiguity. */
fun parseParams(query: String): CallbackParams? {
    var p = CallbackParams()
    for (pair in query.split('&')) {
        if (pair.isEmpty()) continue
        val eq = pair.indexOf('=')
        val k = formDecode(if (eq < 0) pair else pair.substring(0, eq))
        val v = formDecode(if (eq < 0) "" else pair.substring(eq + 1))
        p = when (k) {
            "code" -> if (p.code != null) return null else p.copy(code = v)
            "state" -> if (p.state != null) return null else p.copy(state = v)
            "error" -> if (p.error != null) return null else p.copy(error = v)
            else -> p
        }
    }
    return p
}

/** Discord's codes are short URL-safe tokens. */
fun validCode(code: String): Boolean = code.isNotEmpty() && code.length <= MAX_CODE_LEN &&
    code.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_.~" }

/**
 * `GET /oauth/callback?code&state`: verify the signed state (and use it up), exchange the code, require the scope,
 * store the encrypted refresh token and queue a sync.
 */
class CallbackHandler(
    private val vis: VisibilityService,
    private val oauth: OAuthRepo,
    private val tr: Translator,
    private val applicationId: Long,
    private val now: () -> Long = ::nowUnix,
) {
    private val log = LoggerFactory.getLogger(CallbackHandler::class.java)

    internal val publicUrl: String get() = vis.web.publicUrl

    /** A page from the `visibility-web-<name>-title` / `-body` keys. */
    fun page(status: Int, name: String): WebResponse =
        fixedPage(status, tr.t(Locale.EN, "visibility-web-$name-title"), tr.t(Locale.EN, "visibility-web-$name-body"))

    suspend fun handle(query: String?): WebResponse {
        val secrets = vis.secrets ?: return page(503, "unavailable")
        val params = parseParams(query.orEmpty()) ?: return page(400, "bad-link")
        val now = now()
        val rawState = params.state ?: return page(400, "bad-link")
        val state = try {
            verifyState(secrets.oauthKey, rawState, now)
        } catch (_: OAuthException) {
            log.info("OAuth callback with an invalid or expired state")
            return page(400, "bad-link")
        }
        val guild = state.guild
        if (params.error != null) {
            log.info("OAuth authorization cancelled guild={}", guild)
            return page(400, "cancelled")
        }
        val code = params.code?.takeIf(::validCode) ?: return page(400, "bad-link")
        // The MAC identifies the state; it is the last `.`-separated part of a verified state.
        if (!vis.consumeState(rawState.substringAfterLast('.'), state.expiresAt, now)) {
            log.info("OAuth state reused guild={}", guild)
            return page(400, "bad-link")
        }

        val tokens = try {
            vis.oauthHttp.exchangeCode(applicationId, secrets.clientSecret, vis.web.publicUrl, code)
        } catch (e: OAuthException) {
            log.warn("OAuth code exchange failed guild={} error={}", guild, e.message)
            return page(502, "failed")
        }
        if (!tokens.hasRequiredScope()) {
            log.info("OAuth authorization without the required scope guild={}", guild)
            return page(400, "missing-scope")
        }
        val sealed = try {
            encryptRefreshToken(secrets.oauthKey, guild, tokens.refreshToken)
        } catch (e: OAuthException) {
            log.error("cannot encrypt refresh token guild={} error={}", guild, e.message)
            return page(500, "failed")
        }
        // Store the granted scopes, bounded; the required one is known to be among them.
        val scope = if (tokens.scope.toByteArray().size <= MAX_SCOPE_LEN) tokens.scope else SCOPE
        val row = GuildOAuth(guild, sealed.ciphertext, sealed.nonce, state.user, scope, now)
        try {
            withContext(Dispatchers.IO) { oauth.upsertGuildOAuth(row) }
        } catch (e: Exception) {
            log.error("cannot store OAuth authorization guild={} error={}", guild, e.toString())
            return page(500, "failed")
        }
        vis.clearRevoked(guild)
        log.info("command visibility authorized guild={} user={}", guild, java.lang.Long.toUnsignedString(state.user))
        vis.requestSync(guild)
        return page(200, "success")
    }
}

/** Whether the web server runs: with OAuth credentials (the callback), or without them when `[web]` is in the config (just `/status`, `/status.json`, `/healthz`). */
fun webServerWanted(hasOAuthSecrets: Boolean, web: net.polarsystems.polarbot.config.WebConfig): Boolean = hasOAuthSecrets || web.configured

/** The methods each served path allows. HEAD on the callback is 405 because handling it would consume the state and exchange the code. */
private val ROUTES: Map<String, List<String>> = mapOf(
    "/oauth/callback" to listOf("GET"),
    "/healthz" to listOf("GET", "HEAD"),
    "/status" to listOf("GET", "HEAD"),
    "/status.json" to listOf("GET", "HEAD"),
    CSS_PATH to listOf("GET", "HEAD"),
)

/**
 * The HTTP server. Serves exactly `GET /oauth/callback`, `GET /healthz`, `GET /status`, `GET /status.json` and `GET /static/polar.css` (HEAD too on all but the
 * callback, without a body); other paths are 404, other methods on those paths 405. Without [status] (or without OAuth credentials
 * for the callback, which then answers 503) the matching pages say so. Every response carries the security headers; none carries CORS headers.
 */
class WebServer(
    private val callback: CallbackHandler,
    private val timeoutMs: Long = REQUEST_TIMEOUT_MS,
    private val status: (() -> StatusSnapshot)? = null,
    private val now: () -> Long = ::nowUnix,
) {
    private val log = LoggerFactory.getLogger(WebServer::class.java)
    private var server: HttpServer? = null
    private var executor: ExecutorService? = null

    /** The bound address (after [start]). */
    val address: InetSocketAddress? get() = server?.address

    /** [cookie] is the request's `Cookie` header. Theme links return to `/status`: the one bot page that can be opened again. */
    internal suspend fun respond(method: String, path: String, query: String?, cookie: String? = null): WebResponse {
        val publicUrl = callback.publicUrl.trimEnd('/')
        val chrome = ThemeChrome(themeFromCookie(cookie), accountBaseOf(publicUrl), "$publicUrl/status")
        return withContext(themeChrome.asContextElement(chrome)) { route(method, path, query) }
    }

    private suspend fun route(method: String, path: String, query: String?): WebResponse {
        val allowed = ROUTES[path] ?: return fixedPage(404, "Not found", "")
        if (method !in allowed) return WebResponse(405, "text/plain; charset=utf-8", "")
        if (path == "/healthz") return WebResponse(200, "text/plain; charset=utf-8", "ok")
        if (path == CSS_PATH) {
            val css = POLAR_CSS ?: return fixedPage(404, "Not found", "")
            return WebResponse(200, "text/css; charset=utf-8", css, "public, max-age=86400")
        }
        if (path == "/status" || path == "/status.json") {
            val snapshot = try {
                status?.invoke()
            } catch (e: Exception) {
                log.warn("status unavailable error={}", e.toString())
                null
            } ?: return fixedPage(404, "Not found", "")
            val cache = "max-age=$STATUS_MAX_AGE_SECS"
            return if (path == "/status") {
                WebResponse(200, "text/html; charset=utf-8", statusHtml(snapshot, now()), cache)
            } else {
                WebResponse(200, "application/json; charset=utf-8", statusJson(snapshot, now()), cache)
            }
        }
        return withTimeoutOrNull(timeoutMs) { callback.handle(query) } ?: run {
            log.warn("web request timed out")
            fixedPage(504, "Timed out", "Please try again.")
        }
    }

    private fun handle(ex: HttpExchange) {
        ex.use {
            val resp = try {
                runBlocking { respond(ex.requestMethod, ex.requestURI.rawPath ?: "", ex.requestURI.rawQuery, ex.requestHeaders.getFirst("Cookie")) }
            } catch (e: Exception) {
                log.error("web request failed error={}", e.toString())
                fixedPage(500, "Something went wrong", "")
            }
            val h = ex.responseHeaders
            SECURITY_HEADERS.forEach { (k, v) -> h.set(k, v) }
            resp.cacheControl?.let { h.set("Cache-Control", it) }
            if (resp.status == 405) h.set("Allow", (ROUTES[ex.requestURI.rawPath] ?: listOf("GET")).joinToString(","))
            h.set("Content-Type", resp.contentType)
            val body = resp.body.toByteArray()
            if (ex.requestMethod == "HEAD" || body.isEmpty()) {
                ex.sendResponseHeaders(resp.status, -1)
            } else {
                ex.sendResponseHeaders(resp.status, body.size.toLong())
                ex.responseBody.write(body)
            }
        }
    }

    /** Binds [addr] and starts serving; throws if the address cannot be bound. */
    fun start(addr: InetSocketAddress) {
        if (!addr.address.isLoopbackAddress) {
            log.warn("web server is not bound to loopback; it should sit behind nginx addr={}", addr)
        }
        val s = HttpServer.create(addr, 0)
        val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "polarbot-web").apply { isDaemon = true } }
        s.executor = pool
        s.createContext("/") { handle(it) }
        s.start()
        server = s
        executor = pool
        log.info("web server listening addr={}", s.address)
    }

    /** Stops accepting, gives running requests up to a second, then closes. */
    fun stop() {
        server?.stop(1)
        executor?.shutdown()
        executor?.awaitTermination(2, TimeUnit.SECONDS)
        server = null
        executor = null
    }
}
