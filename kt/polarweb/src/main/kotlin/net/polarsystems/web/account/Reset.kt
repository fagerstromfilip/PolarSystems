package net.polarsystems.web.account

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.FORM
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.input
import kotlinx.html.p
import net.polarsystems.i18n.Locale
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.Busy
import net.polarsystems.web.auth.CodePurpose
import net.polarsystems.web.auth.PolicyResult
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.DEVICE_COOKIE
import net.polarsystems.web.limit.GuardDecision
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.alert
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton

private fun FORM.hidden(name: String, value: String) = input(type = InputType.hidden, name = name) { this.value = value }

private fun Deps.requestPage(csrf: String) = tr.accountPage(tr.at("reset-title")) {
    p { +tr.at("reset-text") }
    formCard("/reset", csrf) {
        field("email", tr.at("field-email"), InputType.email, "email", true, 320)
        primaryButton(tr.at("reset-submit"))
    }
}

/** The one answer to a reset request: it does not depend on the address (no echo, no difference for known or unknown). */
private fun Deps.sentPage() = tr.accountPage(tr.at("reset-sent-title")) {
    p { +tr.at("reset-sent") }
    p { +tr.at("reset-sent-more") }
    p { a(href = "/reset/confirm") { +tr.at("reset-confirm-title") } }
}

private fun Deps.confirmPage(csrf: String, token: String?, bad: Boolean = false, reasons: List<String> = emptyList()) =
    tr.accountPage(tr.at("reset-confirm-title")) {
        p { +tr.at("reset-confirm-text") }
        if (bad) alert(AlertKind.ERROR, tr.at("reset-bad"))
        formCard("/reset/confirm", csrf) {
            if (token != null) hidden("token", token) else {
                field("email", tr.at("field-email"), InputType.email, "email", true, 320)
                field("code", tr.at("field-code"), InputType.text, "one-time-code", true, 16)
            }
            field("password", tr.at("field-newpassword"), InputType.password, "new-password", true, 8192,
                reasons.takeIf { it.isNotEmpty() }?.joinToString(" ") { tr.t(Locale.EN, it) })
            primaryButton(tr.at("reset-confirm-submit"))
        }
    }

/**
 * Password reset by email. A request always gets the same page. Confirming (code or link) sets the new password, ends
 * every sign-in, mails the change and marks the address verified. It touches no second factor, so the next sign-in
 * still asks for one.
 */
internal fun Route.resetRoutes(deps: Deps) {
    val pages = Pages(deps.tr)

    get("/reset") {
        val token = call.request.queryParameters["token"]?.take(128)?.takeIf { it.isNotEmpty() } // the mail link
        call.respondPage(if (token != null) deps.confirmPage(csrfToken(call), token) else deps.requestPage(csrfToken(call)))
    }

    post("/reset") {
        deps.limit(ActionClass.EMAIL_SEND, "reset:ip:${deps.rateIp(call)}", Rules.signupIp)?.let {
            return@post call.respondLimited(pages, it)
        }
        val norm = normaliseEmail(formParams(call, setOf("email"), mapOf("email" to 320))["email"].orEmpty())
        // Known, unknown, unverified and rate-limited addresses all end on the same page.
        val info = deps.info(call)
        background {
            val quota = norm?.let { deps.takeMailQuota(info, it) }
            if (norm != null && quota != null) {
                val account = deps.accounts.findByEmail(norm)?.takeIf { it.deletedAt == null }
                if (account != null) {
                    val issued = deps.emailCodes.issue(account.id, CodePurpose.RESET)
                    deps.sendMail(MailKind.RESET, account.emailDisplay, mapOf("code" to issued.code8, "token" to issued.linkToken), quota)
                    deps.auditWith(info, account.id, AuditAction.PASSWORD_RESET, AuditResult.OK, "requested")
                }
            }
        }
        call.respondPage(deps.sentPage())
    }

    get("/reset/confirm") {
        val token = call.request.queryParameters["token"]?.take(128)?.takeIf { it.isNotEmpty() }
        call.respondPage(deps.confirmPage(csrfToken(call), token))
    }

    post("/reset/confirm") {
        deps.limit(ActionClass.CODE_VERIFY, "reset:confirm:ip:${deps.rateIp(call)}", Rules.codeVerifyIp)?.let {
            return@post call.respondLimited(pages, it)
        }
        val form = formParams(
            call, setOf("email", "code", "token", "password"),
            mapOf("email" to 320, "code" to 32, "token" to 128, "password" to 8192),
        )
        val token = form["token"].orEmpty()
        val code = form["code"].orEmpty().filterNot { it.isWhitespace() }
        val password = form["password"].orEmpty()
        val emailNorm = form["email"]?.let(::normaliseEmail)
        var codeAccountId: ByteArray? = null
        if (token.isEmpty() && code.isNotEmpty() && emailNorm != null) {
            deps.limit(ActionClass.CODE_VERIFY, "reset:confirm:acct:$emailNorm", Rules.stepUpAccount)?.let {
                return@post call.respondLimited(pages, it)
            }
            codeAccountId = deps.accounts.findByEmail(emailNorm)?.id
        }
        val secret = token.ifEmpty { code }
        suspend fun bad() = call.respondPage(deps.confirmPage(csrfToken(call), token.ifEmpty { null }, bad = true), HttpStatusCode.UnprocessableEntity)
        // Look first, use up later: a refused password must not cost the person their code.
        val open = when {
            secret.isEmpty() -> null
            token.isNotEmpty() -> deps.emailCodes.peek(null, CodePurpose.RESET, secret)
            codeAccountId != null -> deps.emailCodes.peek(codeAccountId, CodePurpose.RESET, secret)
            else -> null
        }
        val account = open?.let { deps.accounts.findById(it.accountId) }?.takeIf { it.deletedAt == null } ?: return@post bad()
        val refused = (deps.passwordPolicy.evaluate(password, account.emailNorm, account.displayName) as? PolicyResult.Refused)?.reasons.orEmpty()
        if (refused.isNotEmpty()) {
            return@post call.respondPage(deps.confirmPage(csrfToken(call), token.ifEmpty { null }, reasons = refused), HttpStatusCode.UnprocessableEntity)
        }
        deps.limit(ActionClass.GENERAL, "argon2:global", Rules.argon2Global)?.let {
            return@post call.respondLimited(pages, it)
        }
        val hash = try {
            deps.hasher.hash(password)
        } catch (_: Busy) {
            return@post call.respondLimited(pages, BUSY_RETRY_SECS)
        }
        val used = deps.emailCodes.consume(if (token.isNotEmpty()) null else codeAccountId, CodePurpose.RESET, secret)
        if (used == null || !used.accountId.contentEquals(account.id) || !deps.accounts.resetPassword(account.id, hash, deps.clock())) return@post bad()
        deps.sessions.endAllExcept(account.id, null)
        // The mailbox is proven, so this browser becomes a trusted device: a user locked out on a new device can sign in.
        val trusted = (deps.signinGuard.check(account.id, call.request.cookies[DEVICE_COOKIE]) as? GuardDecision.Proceed)?.trustedDevice
        deps.setDeviceCookie(call, account.id, trusted)
        deps.auditCall(call, account.id, AuditAction.PASSWORD_RESET, AuditResult.OK, "confirmed")
        deps.sendMail(MailKind.PASSWORD_CHANGED, account.emailDisplay)
        call.respondPage(deps.tr.accountPage(deps.tr.at("reset-done-title")) {
            p { +deps.tr.at("reset-done-text") }
            p { a(href = "/signin") { +deps.tr.at("start-again-link") } }
        })
    }
}
