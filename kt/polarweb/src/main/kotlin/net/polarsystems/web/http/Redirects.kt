package net.polarsystems.web.http

import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.h1
import kotlinx.html.p
import net.polarsystems.i18n.Locale
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.renderPage

/** Route prefixes a `next=` may point at, per site. `/` itself is always allowed. */
private val ALLOWED_PREFIXES: Map<Site, List<String>> = mapOf(
    Site.ACCOUNT to listOf("/security", "/link", "/data", "/welcome"),
    Site.DASH to listOf("/servers", "/games", "/owner"),
)

private const val MAX_NEXT_LENGTH = 512

/**
 * A safe same-host redirect target: [raw] if it is an absolute path (not `//`, not `/\`, no scheme, no `%` escapes, no
 * dot segments, only printable ASCII) under an allowlisted prefix of [site]; otherwise `/`.
 */
fun safeNext(raw: String?, site: Site): String {
    if (raw == null || raw.length > MAX_NEXT_LENGTH) return "/"
    if (!raw.startsWith("/") || raw.startsWith("//") || raw.startsWith("/\\")) return "/"
    if (raw.any { it.code !in 0x21..0x7e || it == '\\' }) return "/"
    val path = raw.substringBefore('?').substringBefore('#')
    if ('%' in path) return "/"
    if (path.split('/').any { it == ".." || it == "." }) return "/"
    if (path == "/") return raw
    val prefixes = ALLOWED_PREFIXES[site] ?: return "/"
    return if (prefixes.any { path == it || path.startsWith("$it/") }) raw else "/"
}

private fun escapeAttr(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * Sends the browser on to [url], which must come from the configured hosts (or be a local path). For GET and HEAD that
 * is a 302. After a POST Chromium applies `form-action 'self'` to the whole redirect chain, so a hop to another host is
 * blocked; there the answer is a small 200 page with a link and a `refresh` meta tag instead (a new navigation, no script).
 */
suspend fun ApplicationCall.respondCrossHostRedirect(url: String, site: Site? = null) {
    if (request.httpMethod == HttpMethod.Get || request.httpMethod == HttpMethod.Head) return respondRedirect(url)
    val (tr, hosts) = application.attributes[RenderKey]
    val target = site ?: hosts.siteFor(runCatching { java.net.URI(url).host }.getOrNull())
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, key, args)
    val html = renderPage(PageMeta(hosts.siteFor(requestHost(this)), t("web-redirect-title")), tr) {
        article {
            h1 { +t("web-redirect-title") }
            p { a(href = url) { +t("web-redirect-link", mapOf("site" to t("web-common-site-${target.name.lowercase()}"))) } }
        }
    }.replaceFirst("<head>", "<head><meta http-equiv=\"refresh\" content=\"0;url=${escapeAttr(url)}\">")
    respondText(html, io.ktor.http.ContentType.Text.Html)
}
