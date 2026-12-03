package net.polarsystems.web.account

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import kotlinx.html.FORM
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.h1
import kotlinx.html.input
import kotlinx.html.p
import net.polarsystems.web.http.respondCrossHostRedirect
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.Banner
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.alert
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton
import net.polarsystems.webui.renderPage
import net.polarsystems.webui.secondaryButton

const val PASSKEY_PAGE = "/security/passkeys"
const val AUTHENTICATOR_PAGE = "/security/totp/setup"

/** Pages of the account site's sign-up and sign-in flows. Every string comes from `web-account.ftl`. */
class Pages(private val tr: Translator) {
    private fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-account-$key", args)

    private fun page(title: String, banner: Banner? = null, passkey: Boolean = false, body: FlowContent.() -> Unit): String =
        renderPage(PageMeta(Site.ACCOUNT, title, passkeyScript = passkey, banner = banner), tr) {
            article {
                h1 { +title }
                body()
            }
        }

    private fun FORM.hidden(name: String, value: String) = input(type = InputType.hidden, name = name) { this.value = value }

    private fun FORM.typed(kind: FactorKind) = when (kind) {
        FactorKind.PASSWORD -> field("password", t("field-password"), InputType.password, "current-password", false, 8192)
        FactorKind.TOTP -> field("totp", t("field-totp"), InputType.text, "one-time-code", false, 16)
        FactorKind.RECOVERY -> field("recovery", t("field-recovery"), InputType.text, "off", false, 64)
        FactorKind.PASSKEY -> Unit
    }

    /** The new-password field of the verify forms. [reasons] are the `pw-*` keys a refused password gave. */
    private fun FORM.newPassword(reasons: List<String>) =
        field("password", t("field-newpassword"), InputType.password, "new-password", true, 8192,
            reasons.takeIf { it.isNotEmpty() }?.joinToString(" ") { tr.t(Locale.EN, it) })

    /** "Check your inbox" with the code and password form. The same page for a new and an existing address. */
    fun inbox(csrf: String, email: String, bad: Boolean = false, pwReasons: List<String> = emptyList()) = page(t("inbox-title")) {
        p { +t("inbox-text", mapOf("email" to email)) }
        p { +t("verify-rules") }
        if (bad) alert(AlertKind.ERROR, t("verify-bad"))
        formCard("/verify", csrf) {
            hidden("email", email)
            field("code", t("field-code"), InputType.text, "one-time-code", true, 16)
            newPassword(pwReasons)
            primaryButton(t("verify-submit"))
        }
    }

    /** Opened from the mail link: a confirm form, because only a POST uses the token up. */
    fun verifyLink(csrf: String, token: String, pwReasons: List<String> = emptyList()) = page(t("verify-title")) {
        p { +t("verify-link-text") }
        p { +t("verify-rules") }
        formCard("/verify", csrf) {
            hidden("token", token)
            newPassword(pwReasons)
            primaryButton(t("verify-submit"))
        }
    }

    fun verifyForm(csrf: String, bad: Boolean = false) = page(t("verify-title")) {
        p { +t("verify-text") }
        p { +t("verify-rules") }
        if (bad) alert(AlertKind.ERROR, t("verify-bad"))
        formCard("/verify", csrf) {
            field("email", t("field-email"), InputType.email, "email", true, 320)
            field("code", t("field-code"), InputType.text, "one-time-code", true, 16)
            newPassword(emptyList())
            primaryButton(t("verify-submit"))
        }
    }

    fun secondStepPush(csrf: String, displayName: String) = page(t("second-title")) {
        p { +t("second-welcome", mapOf("name" to displayName)) }
        p { +t("second-text") }
        p { a(href = PASSKEY_PAGE, classes = "btn btn-primary") { +t("second-passkey") } }
        p { a(href = AUTHENTICATOR_PAGE) { +t("second-totp") } }
        p { +t("second-skip-text") }
        formCard("/welcome/second-step", csrf) { secondaryButton(t("second-skip")) }
    }

    /** The sign-in form. [failed] is the one message for an unknown email, a wrong password and a paused sign-in. */
    fun signin(csrf: String, failed: Boolean = false, passkeyFailed: Boolean = false) = page(t("signin-title"), passkey = true) {
        if (failed) alert(AlertKind.ERROR, t("signin-failed"))
        if (passkeyFailed) alert(AlertKind.ERROR, t("passkey-signin-failed"))
        formCard("/signin", csrf) {
            field("email", t("field-email"), InputType.email, "email", true, 320)
            field("password", t("field-password"), InputType.password, "current-password", true, 8192)
            primaryButton(t("signin-submit"))
        }
        passkeySignin(csrf)
        p { a(href = "/reset") { +t("signin-forgot") } }
        p { a(href = "/signup") { +t("signin-new") } }
    }

    private fun FlowContent.passkeySignin(csrf: String, extra: List<Pair<String, String>> = emptyList(), action: String = "/signin/passkey", options: String = "/signin/passkey/options") =
        passkeyForm(csrf, "get", action, options, t("passkey-signin-submit"), t("passkey-error"), extra)

    fun secondStep(csrf: String, offered: List<FactorKind>, bad: Boolean = false) = page(t("signin-second-title"), passkey = FactorKind.PASSKEY in offered) {
        p { +t("signin-second-text") }
        if (bad) alert(AlertKind.ERROR, t("signin-second-bad"))
        if (offered.any { it.field != null }) formCard("/signin/second-step", csrf) {
            offered.forEach { typed(it) }
            primaryButton(t("signin-second-submit"))
        }
        if (FactorKind.PASSKEY in offered) passkeySignin(csrf)
    }

    fun startAgain() = page(t("start-again-title")) {
        p { +t("start-again-text") }
        p { a(href = "/signin") { +t("start-again-link") } }
    }

    /** [offered] are the ways through that exist for this account; with none typed, the page says what is needed. */
    fun stepUp(csrf: String, next: String, offered: List<FactorKind>, bad: Boolean = false) = page(t("stepup-title"), passkey = FactorKind.PASSKEY in offered) {
        val typedKinds = offered.filter { it.field != null }
        if (typedKinds.isEmpty() && FactorKind.PASSKEY !in offered) {
            alert(AlertKind.WARNING, t("stepup-need-strong"))
            return@page
        }
        p { +t("stepup-text") }
        if (bad) alert(AlertKind.ERROR, t("stepup-bad"))
        if (typedKinds.isNotEmpty()) formCard("/step-up", csrf) {
            hidden("next", next)
            typedKinds.forEach { typed(it) }
            primaryButton(t("stepup-submit"))
        }
        if (FactorKind.PASSKEY in offered) {
            passkeySignin(csrf, listOf("next" to next), "/step-up/passkey", "/step-up/passkey/options")
        }
    }

    /** The 429 page: when to try again, and nothing more. */
    fun limited(retryAfterSecs: Long) = page(t("limited-title")) {
        p { +t("limited-text", mapOf("minutes" to maxOf(1L, (retryAfterSecs + 59) / 60).toString())) }
    }
}

suspend fun ApplicationCall.respondPage(html: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(html, ContentType.Text.Html, status)

/** 303 See Other: the browser follows a POST with a GET. */
suspend fun ApplicationCall.redirectSeeOther(location: String) {
    // These lead on to the dash host: after a POST, Chromium would block that hop (form-action 'self').
    if (location.startsWith("/handoff") || location.startsWith("/link/return")) return respondCrossHostRedirect(location, Site.DASH)
    response.header(HttpHeaders.Location, location)
    respond(HttpStatusCode.SeeOther)
}

/** 429 with `Retry-After` and the page that says when to try again. */
suspend fun ApplicationCall.respondLimited(pages: Pages, retryAfterSecs: Long) {
    response.header(HttpHeaders.RetryAfter, retryAfterSecs.toString())
    respondPage(pages.limited(retryAfterSecs), HttpStatusCode.TooManyRequests)
}
