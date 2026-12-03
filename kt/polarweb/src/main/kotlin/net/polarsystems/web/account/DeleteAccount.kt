package net.polarsystems.web.account

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.checkBoxInput
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.label
import kotlinx.html.p
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.ACCOUNT_COOKIE
import net.polarsystems.web.auth.deviceLabel
import net.polarsystems.web.db.AccountData
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.manager.ManagerForbidden
import net.polarsystems.web.manager.ManagerNotFound
import net.polarsystems.web.manager.ManagerUnavailable
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.alert
import net.polarsystems.webui.dangerButton
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard

const val DELETE_PAGE = "/data/delete"
private const val UNLINK_BUDGET_MS = 10_000L

private enum class Refusal { EMAIL, OWNER, UNLINK, FORBIDDEN }

private fun Deps.deleteForm(csrf: String, hasLinks: Boolean, refusal: Refusal? = null): String =
    tr.accountPage(tr.at("delete-title")) {
        p { +tr.at("delete-text") }
        when (refusal) {
            Refusal.OWNER -> alert(AlertKind.ERROR, tr.at("delete-owner"))
            Refusal.UNLINK -> alert(AlertKind.ERROR, tr.at("delete-unlink-failed"))
            Refusal.FORBIDDEN -> alert(AlertKind.ERROR, tr.at("delete-unlink-forbidden"))
            else -> Unit
        }
        formCard(DELETE_PAGE, csrf) {
            field("email", tr.at("delete-email"), InputType.email, "off", true, 320, tr.at("delete-email-bad").takeIf { refusal == Refusal.EMAIL })
            if (hasLinks) div("field") {
                checkBoxInput(name = "unlink") { id = "f-unlink"; value = "1"; checked = true }
                label { attributes["for"] = "f-unlink"; +tr.at("delete-unlink") }
            }
            dangerButton(tr.at("delete-submit"))
        }
        p { a(href = DATA_PAGE) { +tr.at("delete-cancel") } }
    }

/**
 * Account deletion after an ACCOUNT step-up and the typed email. With "Also unlink my game accounts" ticked (the default),
 * every game account is unlinked in the manager first; one refusal (an active ban or mute) or an unreachable manager stops
 * everything, and unticking the box deletes anyway and keeps the links. Owners cannot delete here: the CLI demotes them.
 */
internal fun Route.deleteRoutes(deps: Deps) {
    val manager = deps.manager

    requireStepUp(StepUpKind.ACCOUNT) {
        get(DELETE_PAGE) {
            val me = deps.principal(call) ?: return@get call.respondRedirect("/signin")
            call.respondPage(deps.deleteForm(csrfToken(call), manager != null && deps.discordLinks.find(me.accountId) != null))
        }

        post(DELETE_PAGE) {
            val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            val account = deps.accounts.findById(me.accountId) ?: return@post call.respondRedirect("/signin")
            val discord = deps.discordLinks.find(me.accountId)
            val hasLinks = manager != null && discord != null
            suspend fun refuse(r: Refusal, status: HttpStatusCode = HttpStatusCode.UnprocessableEntity) =
                call.respondPage(deps.deleteForm(csrfToken(call), hasLinks, r), status)
            deps.limit(ActionClass.STEP_UP, "delete:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            val form = formParams(call, setOf("email", "unlink"), mapOf("email" to 512, "unlink" to 8))
            if (me.isOwner) {
                deps.auditCall(call, account.id, AuditAction.ACCOUNT_DELETE, AuditResult.DENIED, "owner")
                return@post refuse(Refusal.OWNER)
            }
            if (normaliseEmail(form["email"].orEmpty()) != account.emailNorm) return@post refuse(Refusal.EMAIL)

            val unlinking = hasLinks && form["unlink"] != null
            var removed = 0
            if (unlinking) {
                var stopped: Refusal? = null
                try {
                    withTimeout(UNLINK_BUDGET_MS) {
                        val links = try { manager!!.myData(discord!!).links } catch (_: ManagerNotFound) { emptyList() }
                        for (l in links) { manager!!.linkRemove(discord!!, l.platform, l.account.value); removed++ }
                    }
                } catch (_: ManagerForbidden) { // a ban or mute is in force
                    stopped = Refusal.FORBIDDEN
                } catch (_: ManagerUnavailable) {
                    stopped = Refusal.UNLINK
                } catch (_: TimeoutCancellationException) {
                    stopped = Refusal.UNLINK
                }
                if (stopped != null) { // nothing was deleted; unlinking again is harmless, so the person can retry
                    deps.auditCall(call, account.id, AuditAction.ACCOUNT_DELETE, AuditResult.FAILED, "unlink:$removed")
                    return@post refuse(stopped)
                }
            }

            // Delete first: only the request that really removed the row writes the audit entry (already under the
            // pseudonym) and sends the mail, so a double submit does neither twice nor leaves a raw account id behind.
            val pseudonym = deps.audit.pseudonym(account.id)
            if (!AccountData(deps.db).deleteAccount(account.id, pseudonym)) return@post call.respondRedirect("/signin")
            deps.audit.record(pseudonym, AuditAction.ACCOUNT_DELETE, if (unlinking) "unlinked:$removed" else null, AuditResult.OK, deps.shownIp(call), deviceLabel(call.request.headers[HttpHeaders.UserAgent]))
            deps.sendMail(MailKind.ACCOUNT_DELETED, account.emailDisplay)
            call.clearCookie(ACCOUNT_COOKIE)
            call.respondPage(deps.tr.accountPage(deps.tr.at("deleted-title")) {
                p { +deps.tr.at("deleted-text") }
            })
        }
    }
}
