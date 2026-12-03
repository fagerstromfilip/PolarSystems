package net.polarsystems.web.account

import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.uri
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.FORM
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.checkBoxInput
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.auth.sessionCookie
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.http.requestHost
import net.polarsystems.web.http.respondCrossHostRedirect
import net.polarsystems.web.http.safeNext
import net.polarsystems.web.http.siteFor
import net.polarsystems.webui.PRIVACY_URL
import net.polarsystems.webui.Site
import net.polarsystems.webui.TERMS_URL
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton

/** The version of the privacy policy and terms (`site/www/privacy.md`, `terms.md`). Change it with the texts: everyone is asked again. */
const val TERMS_VERSION = "2026-11-17"

const val ACCEPT_PAGE = "/accept-terms"

/** Pages a signed-in person who has not accepted the current version may still reach (and `/static/`). */
private val OPEN_PATHS = setOf(ACCEPT_PAGE, "/signout", "/theme", "/favicon.ico", "/healthz")

/** The required, unticked checkbox with links to the policy and terms; [bad] shows the error under it. */
internal fun FORM.termsBox(tr: Translator, bad: Boolean) {
    div("field") {
        checkBoxInput(name = "terms") {
            id = "f-terms"; value = "1"; required = true
            if (bad) { attributes["aria-invalid"] = "true"; attributes["aria-describedby"] = "f-terms-error" }
        }
        label {
            attributes["for"] = "f-terms"
            +"${tr.at("terms-accept")} "
            a(href = PRIVACY_URL, target = "_blank") { attributes["rel"] = "noopener"; +tr.at("terms-privacy") }
            +" ${tr.at("terms-and")} "
            a(href = TERMS_URL, target = "_blank") { attributes["rel"] = "noopener"; +tr.at("terms-terms") }
        }
        if (bad) p("field-error") { id = "f-terms-error"; +tr.at("terms-error") }
    }
}

/** The sign-up page: name, email and the terms box (replaces `Pages.signup`, which lives in a file this job does not own). */
internal fun Deps.signupPage(csrf: String, nameBad: Boolean = false, emailBad: Boolean = false, termsBad: Boolean = false) =
    tr.accountPage(tr.at("signup-title")) {
        p { +tr.at("signup-intro") }
        formCard("/signup", csrf) {
            field("display_name", tr.at("field-name"), InputType.text, "nickname", true, 256, tr.at("err-name").takeIf { nameBad })
            field("email", tr.at("field-email"), InputType.email, "email", true, 320, tr.at("err-email").takeIf { emailBad })
            termsBox(tr, termsBad)
            primaryButton(tr.at("signup-submit"))
        }
        p { a(href = "/signin") { +tr.at("signup-have") } }
    }

private fun Deps.acceptPage(csrf: String, next: String, bad: Boolean = false) = tr.accountPage(tr.at("accept-title")) {
    p { +tr.at("accept-text") }
    formCard(ACCEPT_PAGE, csrf) {
        input(type = InputType.hidden, name = "next") { value = next }
        termsBox(tr, bad)
        primaryButton(tr.at("accept-submit"))
    }
}

/** `GET`/`POST /accept-terms`: the page for a signed-in person who has not accepted [TERMS_VERSION]. */
internal fun Route.termsRoutes(deps: Deps) {
    get(ACCEPT_PAGE) {
        if (deps.principal(call) == null) return@get call.redirectSeeOther("/signin")
        call.respondPage(deps.acceptPage(csrfToken(call), safeNext(call.request.queryParameters["next"], Site.ACCOUNT)))
    }
    post(ACCEPT_PAGE) {
        val me = deps.principal(call) ?: return@post call.redirectSeeOther("/signin")
        val form = formParams(call, setOf("terms", "next"), mapOf("terms" to 8, "next" to 512))
        val next = safeNext(form["next"], Site.ACCOUNT)
        if (form["terms"] != "1") return@post call.respondPage(deps.acceptPage(csrfToken(call), next, bad = true), HttpStatusCode.UnprocessableEntity)
        deps.accounts.acceptTerms(me.accountId, TERMS_VERSION, deps.clock())
        call.redirectSeeOther(next)
    }
}

/**
 * Sends a signed-in person who has not accepted [TERMS_VERSION] to `/accept-terms` on the account host, from every
 * account page and every dash page (static files, sign-out and the accept page itself stay open).
 */
internal fun Application.installTermsGate(deps: Deps) = install(
    createApplicationPlugin("TermsGate") {
        onCall { call ->
            val path = call.request.path()
            if (path in OPEN_PATHS || path.startsWith("/static/")) return@onCall
            val hosts = deps.config.hosts
            val site = hosts.siteFor(requestHost(call))
            val accountId = when (site) {
                Site.ACCOUNT -> deps.principal(call)?.accountId
                Site.DASH -> deps.sessions.resolve(call.sessionCookie(Site.DASH), Site.DASH)?.accountId
                else -> null
            } ?: return@onCall
            if (deps.accounts.termsVersion(accountId) == TERMS_VERSION) return@onCall
            if (site == Site.DASH) return@onCall call.respondCrossHostRedirect("https://${hosts.account}$ACCEPT_PAGE", Site.ACCOUNT)
            val back = if (call.request.httpMethod == HttpMethod.Get) "?next=" + java.net.URLEncoder.encode(call.request.uri, Charsets.UTF_8) else ""
            call.redirectSeeOther(ACCEPT_PAGE + back)
        }
    },
)
