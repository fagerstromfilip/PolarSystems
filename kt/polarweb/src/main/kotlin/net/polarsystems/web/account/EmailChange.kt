package net.polarsystems.web.account

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.FORM
import kotlinx.html.InputType
import kotlinx.html.input
import kotlinx.html.p
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.CodePurpose
import net.polarsystems.web.db.Codes
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.alert
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton

const val EMAIL_CONFIRM_PAGE = "/email-change"

private fun Deps.requestForm(csrf: String, bad: Boolean = false) = tr.accountPage(tr.at("emchange-title")) {
    p { +tr.at("emchange-text") }
    if (bad) alert(AlertKind.ERROR, tr.at("err-email"))
    formCard(EMAIL_PAGE, csrf) {
        field("email", tr.at("field-email"), InputType.email, "email", true, 320)
        primaryButton(tr.at("emchange-submit"))
    }
}

private fun Deps.confirmForm(csrf: String, token: String?, bad: Boolean = false, title: String = "emchange-confirm-title", intro: String? = null) =
    tr.accountPage(tr.at(title)) {
        intro?.let { p { +tr.at(it) } }
        if (bad) alert(AlertKind.ERROR, tr.at("emchange-bad"))
        formCard(EMAIL_CONFIRM_PAGE, csrf) {
            if (token != null) hidden("token", token) else field("code", tr.at("field-code"), InputType.text, "one-time-code", true, 16)
            primaryButton(tr.at("emchange-confirm-submit"))
        }
    }

private fun FORM.hidden(name: String, value: String) = input(type = InputType.hidden, name = name) { this.value = value }

/**
 * Email change. The request (ACCOUNT step-up) sends a code to the new address and a notice to the old one. The change
 * happens only on the confirm POST, from the signed-in account, with the code or link from the new address. The page
 * after the request is the same whether the new address is free or taken.
 */
internal fun Route.emailChangeRoutes(deps: Deps) {
    requireStepUp(StepUpKind.ACCOUNT) {
        get(EMAIL_PAGE) { call.respondPage(deps.requestForm(csrfToken(call))) }

        post(EMAIL_PAGE) {
            val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            val account = deps.accounts.findById(me.accountId) ?: return@post call.respondRedirect("/signin")
            deps.limit(ActionClass.EMAIL_SEND, "emchange:acct:${hex(me.accountId)}", Rules.emailSendAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            val raw = formParams(call, setOf("email"), mapOf("email" to 320))["email"].orEmpty()
            val norm = normaliseEmail(raw)
                ?: return@post call.respondPage(deps.requestForm(csrfToken(call), bad = true), HttpStatusCode.UnprocessableEntity)
            // Taken, or the address it already has: nothing is sent, and the page is the same. The work runs after the response.
            val info = deps.info(call)
            background {
                val quota = deps.takeMailQuota(info, norm)
                if (quota != null && deps.accounts.findByEmail(norm) == null) {
                    val issued = deps.emailCodes.issue(account.id, CodePurpose.EMAIL_CHANGE, norm, displayEmail(raw))
                    deps.sendMail(MailKind.EMAIL_CHANGE_NEW, displayEmail(raw), mapOf("code" to issued.code8, "token" to issued.linkToken), quota)
                    deps.sendMail(MailKind.EMAIL_CHANGE_OLD, account.emailDisplay)
                    deps.auditWith(info, account.id, AuditAction.EMAIL_CHANGE, AuditResult.OK, "requested")
                }
            }
            call.respondPage(deps.confirmForm(csrfToken(call), null, title = "emchange-sent-title", intro = "emchange-sent-text"))
        }
    }

    // The mail link lands here. A link opened while signed out goes to sign-in first; the code is not lost, it is in the mail.
    get(EMAIL_CONFIRM_PAGE) {
        deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val token = call.request.queryParameters["token"]?.take(128)
        call.respondPage(deps.confirmForm(csrfToken(call), token?.takeIf { it.isNotEmpty() }))
    }

    post(EMAIL_CONFIRM_PAGE) {
        val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
        deps.limit(ActionClass.CODE_VERIFY, "emchange:confirm:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
            return@post call.respondLimited(Pages(deps.tr), it)
        }
        val form = formParams(call, setOf("code", "token"), mapOf("code" to 32, "token" to 128))
        val token = form["token"].orEmpty()
        val code = form["code"].orEmpty().filterNot { it.isWhitespace() }
        suspend fun bad() = call.respondPage(deps.confirmForm(csrfToken(call), token.ifEmpty { null }, bad = true), HttpStatusCode.UnprocessableEntity)
        val secret = token.ifEmpty { code }
        // A code is tied to this account by its hash; a link token is any account's, so it is checked against this one below.
        val owner = if (token.isNotEmpty()) null else me.accountId
        val open = if (secret.isEmpty()) null else deps.emailCodes.peek(owner, CodePurpose.EMAIL_CHANGE, secret)
        if (open == null || !open.accountId.contentEquals(me.accountId) || open.newEmailNorm == null) return@post bad()
        val used = deps.emailCodes.consume(owner, CodePurpose.EMAIL_CHANGE, secret)
        val newNorm = used?.newEmailNorm
        // The address is checked at confirm time: taken meanwhile answers like a wrong code.
        if (used == null || newNorm == null || !used.accountId.contentEquals(me.accountId) || !deps.accounts.changeEmail(me.accountId, newNorm, used.newEmailDisplay ?: newNorm)) {
            deps.auditCall(call, me.accountId, AuditAction.EMAIL_CHANGE, AuditResult.FAILED, "confirm")
            return@post bad()
        }
        Codes(deps.db).invalidateAll(me.accountId, deps.clock()) // codes mailed to the old address must not reset anything now
        deps.auditCall(call, me.accountId, AuditAction.EMAIL_CHANGE, AuditResult.OK, "confirmed")
        call.respondPage(deps.tr.accountPage(deps.tr.at("emchange-done-title")) { p { +deps.tr.at("emchange-done-text") } })
    }
}
