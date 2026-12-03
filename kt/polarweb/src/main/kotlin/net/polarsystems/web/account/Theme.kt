package net.polarsystems.web.account

import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import net.polarsystems.web.Deps
import net.polarsystems.web.config.Hosts
import net.polarsystems.web.http.ErrorKind
import net.polarsystems.web.http.HttpErrorException
import net.polarsystems.web.http.all
import net.polarsystems.web.http.appendCookie
import net.polarsystems.web.http.requestHost
import net.polarsystems.web.http.safeNext
import net.polarsystems.webui.PageChrome
import net.polarsystems.webui.Site
import net.polarsystems.webui.pageChrome
import java.net.URI

const val THEME_COOKIE = "ps_theme"
private const val THEME_MAX_AGE = 31_536_000
private const val MAX_NEXT = 512

/**
 * Where `GET /theme` may send the browser: a safe relative path of the account site, or an absolute https URL on one of
 * the configured [hosts] or under [themeDomain] (`.example.net`, which also covers `example.net`); anything else is `/`.
 */
internal fun themeTarget(raw: String?, hosts: Hosts, themeDomain: String?): String {
    if (raw == null || raw.length > MAX_NEXT) return "/"
    if (raw.startsWith("/")) return safeNext(raw, Site.ACCOUNT)
    val uri = runCatching { URI(raw) }.getOrNull() ?: return "/"
    val host = uri.host?.lowercase() ?: return "/"
    if (uri.scheme != "https" || uri.userInfo != null || uri.port != -1) return "/"
    val ok = host in hosts.all() || (themeDomain != null && (host == themeDomain.removePrefix(".") || host.endsWith(themeDomain)))
    return if (ok) uri.toASCIIString() else "/"
}

/** `GET /theme?set=light|dark|system&next=` on the account host: stores the visitor's theme in a cookie, then 303 to `next`. */
internal fun Route.themeRoutes(deps: Deps) {
    get("/theme") {
        val set = call.request.queryParameters["set"]
        if (set !in setOf("light", "dark", "system")) throw HttpErrorException(ErrorKind.BAD_REQUEST)
        call.appendCookie(
            Cookie(
                name = THEME_COOKIE, value = if (set == "system") "" else set!!, path = "/", domain = deps.config.themeDomain,
                maxAge = if (set == "system") 0 else THEME_MAX_AGE, secure = true, httpOnly = true,
                encoding = CookieEncoding.RAW, extensions = mapOf("SameSite" to "Lax"),
            ),
        )
        call.response.header(HttpHeaders.Location, themeTarget(call.request.queryParameters["next"], deps.config.hosts, deps.config.themeDomain))
        call.respond(HttpStatusCode.SeeOther)
    }
}

/** What the page templates need from this request: the cookie's theme, the account base URL, this page's URL (no query). */
internal fun ApplicationCall.chrome(hosts: Hosts): PageChrome {
    val host = requestHost(this)
    val get = request.httpMethod == HttpMethod.Get || request.httpMethod == HttpMethod.Head
    val path = if (get) request.path() else "/"
    return PageChrome(
        request.cookies[THEME_COOKIE]?.takeIf { it == "light" || it == "dark" },
        "https://${hosts.account}",
        host?.let { "https://$it$path" },
    )
}

/**
 * Runs [f] with [call]'s chrome set for pages rendered outside the request's own coroutine (error pages). These return
 * to the host's root, so an error page is the same bytes whatever path was asked for (a 404 must not tell pages apart).
 */
internal fun <T> withChrome(call: ApplicationCall, hosts: Hosts, f: () -> T): T {
    pageChrome.set(call.chrome(hosts).let { c -> c.copy(pageUrl = requestHost(call)?.let { "https://$it/" }) })
    try { return f() } finally { pageChrome.remove() }
}

/** Makes [chrome] visible to every page rendered while a request is handled. */
internal fun Application.installPageChrome(hosts: Hosts) {
    intercept(ApplicationCallPipeline.Plugins) {
        withContext(pageChrome.asContextElement(call.chrome(hosts))) { proceed() }
    }
}
