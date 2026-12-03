package net.polarsystems.web.http

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallFailed
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.response.respond
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.h1
import kotlinx.html.p
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.auth.Busy
import net.polarsystems.web.config.Hosts
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.renderPage
import net.polarsystems.web.LogField
import net.polarsystems.web.WebLog
import net.polarsystems.web.account.withChrome
import java.security.SecureRandom
import kotlin.coroutines.cancellation.CancellationException

enum class ErrorKind(val status: HttpStatusCode, internal val key: String) {
    BAD_REQUEST(HttpStatusCode.BadRequest, "400"),
    FORBIDDEN(HttpStatusCode.Forbidden, "403"),
    FORM_EXPIRED(HttpStatusCode.Forbidden, "403-form"),
    NOT_FOUND(HttpStatusCode.NotFound, "404"),
    TOO_LARGE(HttpStatusCode.PayloadTooLarge, "413"),
    RATE_LIMITED(HttpStatusCode.TooManyRequests, "429"),
    SERVER_ERROR(HttpStatusCode.InternalServerError, "500"),
}

/** Thrown to end a request with an error page; carries no message, so nothing user-supplied can leak into it. */
class HttpErrorException(val kind: ErrorKind) : RuntimeException(null, null, false, false)

/** The site (design and navigation) a request on [host] belongs to; an unknown host never reaches an error page. */
internal fun Hosts.siteFor(host: String?): Site = when (host) {
    dash -> Site.DASH
    docs -> Site.DOCS
    else -> Site.ACCOUNT
}

internal val RenderKey = io.ktor.util.AttributeKey<Pair<Translator, Hosts>>("polarweb.render")

private val random = SecureRandom()

private fun newIncidentId(): String = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }

/** The page for [kind]. [incident] is only shown on the 500 page. */
fun errorPageHtml(kind: ErrorKind, site: Site, tr: Translator, incident: String? = null): String {
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, key, args)
    val title = t("web-error-${kind.key}-title")
    return renderPage(PageMeta(site, title), tr) {
        article {
            h1 { +title }
            p { +t("web-error-${kind.key}-text") }
            if (incident != null) p { +t("web-error-incident", mapOf("id" to incident)) }
            p { a(href = "/") { +t("web-error-home") } }
        }
    }
}

private fun Throwable.httpError(): HttpErrorException? =
    generateSequence(this) { it.cause }.take(8).filterIsInstance<HttpErrorException>().firstOrNull()

private fun statusToKind(status: HttpStatusCode?): ErrorKind? = when (status) {
    HttpStatusCode.BadRequest -> ErrorKind.BAD_REQUEST
    HttpStatusCode.Forbidden -> ErrorKind.FORBIDDEN
    HttpStatusCode.NotFound -> ErrorKind.NOT_FOUND
    HttpStatusCode.PayloadTooLarge -> ErrorKind.TOO_LARGE
    HttpStatusCode.TooManyRequests -> ErrorKind.RATE_LIMITED
    HttpStatusCode.InternalServerError -> ErrorKind.SERVER_ERROR
    else -> null
}

class ErrorPagesConfig {
    lateinit var tr: Translator
    lateinit var hosts: Hosts
}

/**
 * Turns [HttpErrorException]s and unexpected exceptions into error pages (500 with an incident id, logged as
 * `incident=<id>` with the exception class only, since messages can carry secrets), and gives every empty 400, 403,
 * 404, 413, 429 or 500 response the same page. The 421 for an unknown host stays plain text, as no site is known for it.
 */
val ErrorPages = createApplicationPlugin("ErrorPages", ::ErrorPagesConfig) {
    val tr = pluginConfig.tr
    val hosts = pluginConfig.hosts
    application.attributes.put(RenderKey, tr to hosts)
    fun site(call: ApplicationCall) = hosts.siteFor(requestHost(call))

    on(CallFailed) { call, cause ->
        val known = cause.httpError()
        if (known == null && cause is CancellationException) return@on
        // A full hashing queue is a 429 like any other limit, not an incident.
        val busy = known == null && generateSequence(cause) { it.cause }.take(8).any { it is Busy }
        val kind = known?.kind ?: if (busy) ErrorKind.RATE_LIMITED else ErrorKind.SERVER_ERROR
        val incident = if (known == null && !busy) newIncidentId() else null
        if (incident != null) WebLog.error("incident", LogField.INCIDENT to incident, LogField.RESULT to cause.javaClass.name)
        call.respond(
            TextContent(
                withChrome(call, hosts) { errorPageHtml(kind, site(call), tr, incident) },
                ContentType.Text.Html.withCharset(Charsets.UTF_8),
                kind.status,
            ),
        )
    }

    on(ResponseBodyReadyForSend) { call, content ->
        if (content !is OutgoingContent.NoContent) return@on
        val kind = statusToKind(content.status ?: call.response.status()) ?: return@on
        val incident = if (kind == ErrorKind.SERVER_ERROR) newIncidentId().also { WebLog.error("incident", LogField.INCIDENT to it) } else null
        transformBodyTo(
            TextContent(
                withChrome(call, hosts) { errorPageHtml(kind, site(call), tr, incident) },
                ContentType.Text.Html.withCharset(Charsets.UTF_8),
                kind.status,
            ),
        )
    }
}
