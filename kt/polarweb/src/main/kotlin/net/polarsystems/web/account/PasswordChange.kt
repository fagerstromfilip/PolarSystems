package net.polarsystems.web.account

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.InputType
import kotlinx.html.p
import net.polarsystems.i18n.Locale
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.Busy
import net.polarsystems.web.auth.PolicyResult
import net.polarsystems.web.db.Codes
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton

private fun Deps.passwordForm(csrf: String, reasons: List<String> = emptyList()) = tr.accountPage(tr.at("pwchange-title")) {
    p { +tr.at("pwchange-text") }
    formCard(PASSWORD_PAGE, csrf) {
        field("password", tr.at("field-newpassword"), InputType.password, "new-password", true, 8192,
            reasons.takeIf { it.isNotEmpty() }?.joinToString(" ") { tr.t(Locale.EN, it) })
        primaryButton(tr.at("pwchange-submit"))
    }
}

/** Password change after an ACCOUNT step-up. The policy applies, every other sign-in ends, and a mail and an audit entry follow. */
internal fun Route.passwordChangeRoutes(deps: Deps) {
    requireStepUp(StepUpKind.ACCOUNT) {
        get(PASSWORD_PAGE) { call.respondPage(deps.passwordForm(csrfToken(call))) }

        post(PASSWORD_PAGE) {
            val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            val account = deps.accounts.findById(me.accountId) ?: return@post call.respondRedirect("/signin")
            deps.limit(net.polarsystems.web.limit.ActionClass.STEP_UP, "pwchange:acct:${hex(me.accountId)}", net.polarsystems.web.limit.Rules.stepUpAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            val password = formParams(call, setOf("password"), mapOf("password" to 8192))["password"].orEmpty()
            val refused = (deps.passwordPolicy.evaluate(password, account.emailNorm, account.displayName) as? PolicyResult.Refused)?.reasons.orEmpty()
            if (refused.isNotEmpty()) return@post call.respondPage(deps.passwordForm(csrfToken(call), refused), HttpStatusCode.UnprocessableEntity)
            deps.limit(net.polarsystems.web.limit.ActionClass.GENERAL, "argon2:global", net.polarsystems.web.limit.Rules.argon2Global)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            val hash = try {
                deps.hasher.hash(password)
            } catch (_: Busy) {
                return@post call.respondLimited(Pages(deps.tr), BUSY_RETRY_SECS)
            }
            if (!deps.accounts.setPassword(account.id, hash)) return@post call.respondRedirect("/signin")
            Codes(deps.db).invalidateAll(account.id, deps.clock()) // an open reset link must not undo this change
            deps.sessions.endAllExcept(account.id, me.signinId)
            deps.auditCall(call, account.id, AuditAction.PASSWORD_CHANGE, AuditResult.OK)
            deps.sendMail(MailKind.PASSWORD_CHANGED, account.emailDisplay)
            call.respondPage(deps.tr.accountPage(deps.tr.at("pwchange-done-title"), deps.noSecondStepBanner(account.id)) { p { +deps.tr.at("pwchange-done-text") } })
        }
    }
}
