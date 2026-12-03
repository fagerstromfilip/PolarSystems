package net.polarsystems.web.account

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.p
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.alert
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton

const val RECOVERY_PAGE = "/security/recovery"

/** A recovery code as a second step. Using one sends the `RECOVERY_USED` mail and writes the audit entry. */
class RecoveryVerifier(private val deps: Deps) : SecondStepVerifier {
    override val kind = FactorKind.RECOVERY

    override fun enabledFor(accountId: ByteArray) = deps.recovery.remaining(accountId) > 0

    override suspend fun verify(accountId: ByteArray, call: ApplicationCall): Boolean {
        val input = stepForm(call)["recovery"] ?: return false
        if (!deps.recovery.consume(accountId, input)) return false
        deps.auditCall(call, accountId, AuditAction.RECOVERY_USED, AuditResult.OK)
        deps.accounts.findById(accountId)?.let { deps.sendMail(MailKind.RECOVERY_USED, it.emailDisplay) }
        return true
    }
}

private fun Deps.hasRealFactor(accountId: ByteArray) = factors.totp(accountId) != null || factors.passkeyCount(accountId) > 0

internal fun Route.recoveryRoutes(deps: Deps) {
    val pages = SecurityPages(deps.tr)

    // Only the number of codes left is ever shown; the codes themselves cannot be read back.
    get(RECOVERY_PAGE) {
        val p = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val csrf = csrfToken(call)
        call.respondPage(
            pages.page(pages.t("recovery-title")) {
                p { +pages.t("recovery-count", mapOf("count" to deps.recovery.remaining(p.accountId))) }
                p { +pages.t("recovery-text") }
                if (!deps.hasRealFactor(p.accountId)) {
                    alert(AlertKind.WARNING, pages.t("recovery-need-factor"))
                } else {
                    alert(AlertKind.WARNING, pages.t("recovery-warning"))
                    formCard("$RECOVERY_PAGE/regenerate", csrf) { primaryButton(pages.t("recovery-submit")) }
                }
            },
        )
    }

    requireStepUp(StepUpKind.ACCOUNT) {
        post("$RECOVERY_PAGE/regenerate") {
            val p = deps.principal(call) ?: return@post
            deps.limit(ActionClass.STEP_UP, "recovery:regen:${hex(p.accountId)}", Rules.stepUpAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            if (!deps.hasRealFactor(p.accountId)) {
                return@post call.respondPage(pages.message("recovery-title", "recovery-need-factor", AlertKind.WARNING), HttpStatusCode.Conflict)
            }
            // The factor check is made again inside the write, so a factor removed meanwhile cannot leave codes as the only way in.
            val codes = deps.recovery.generateIfFactor(p.accountId)
                ?: return@post call.respondPage(pages.message("recovery-title", "recovery-need-factor", AlertKind.WARNING), HttpStatusCode.Conflict)
            deps.auditCall(call, p.accountId, AuditAction.RECOVERY_REGENERATE, AuditResult.OK)
            deps.accounts.findById(p.accountId)?.let { deps.sendMail(MailKind.RECOVERY_REGENERATED, it.emailDisplay) }
            call.respondPage(pages.page(pages.t("recovery-new-title")) { with(pages) { recoveryBlock(codes, "recovery-new-text"); continueLink() } })
        }
    }
}
