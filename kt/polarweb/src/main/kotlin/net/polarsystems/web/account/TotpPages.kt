package net.polarsystems.web.account

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.article
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.p
import kotlinx.html.unsafe
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.Totp
import net.polarsystems.web.auth.base32
import net.polarsystems.web.auth.qrSvg
import net.polarsystems.web.db.RemoveTotp
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.alert
import net.polarsystems.webui.codeBlock
import net.polarsystems.webui.dangerButton
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton
import net.polarsystems.webui.renderPage
import java.security.GeneralSecurityException

const val TOTP_SETUP = "/security/totp/setup"
const val TOTP_REPLACE = "/security/totp/replace"

/** The authenticator app as a second step: the code is checked against the sealed secret, and each step works once. */
class TotpVerifier(private val deps: Deps) : SecondStepVerifier {
    override val kind = FactorKind.TOTP

    override fun enabledFor(accountId: ByteArray) = deps.factors.totp(accountId) != null

    override suspend fun verify(accountId: ByteArray, call: ApplicationCall): Boolean {
        val code = stepForm(call)["totp"]?.filterNot { it.isWhitespace() } ?: return false
        val row = deps.factors.totp(accountId) ?: return false
        val secret = try {
            deps.secretBox.open(row.sealed, accountId)
        } catch (_: GeneralSecurityException) {
            return false
        }
        try {
            val step = Totp.verify(secret, code, deps.clock(), row.lastStep) ?: return false
            return deps.factors.claimStep(accountId, step)
        } finally {
            secret.fill(0)
        }
    }
}

/** Pages of the security settings (authenticator app and recovery codes). Every string comes from `web-account.ftl`. */
internal class SecurityPages(private val tr: Translator) {
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-account-$key", args)

    fun page(title: String, body: FlowContent.() -> Unit): String = renderPage(PageMeta(Site.ACCOUNT, title), tr) {
        article {
            h1 { +title }
            body()
        }
    }

    fun start(csrf: String, replace: Boolean) = page(t(if (replace) "totp-replace-title" else "totp-title")) {
        p { +t(if (replace) "totp-replace-text" else "totp-start-text") }
        formCard(if (replace) TOTP_REPLACE else TOTP_SETUP, csrf) { primaryButton(t("totp-start-submit")) }
        if (replace) {
            p { +t("totp-remove-text") }
            formCard("/security/totp/remove", csrf) { dangerButton(t("totp-remove-submit")) }
        }
    }

    /** The only page that ever holds the secret: the response to the POST that generated it. */
    fun secret(csrf: String, secret: ByteArray, email: String, replace: Boolean) = page(t(if (replace) "totp-replace-title" else "totp-title")) {
        p { +t("totp-scan") }
        div { unsafe { +qrSvg(Totp.uri(secret, email), t("totp-qr-label")) } }
        codeBlock(base32(secret).chunked(4).joinToString(" "))
        alert(AlertKind.WARNING, t("totp-once"))
        p { +t("totp-confirm-text") }
        formCard("/security/totp/confirm", csrf) {
            field("totp", t("field-totp"), InputType.text, "one-time-code", true, 16)
            primaryButton(t("totp-confirm-submit"))
        }
    }

    fun failed(csrf: String, textKey: String, replace: Boolean) = page(t(if (replace) "totp-replace-title" else "totp-title")) {
        alert(AlertKind.ERROR, t(textKey))
        formCard(if (replace) TOTP_REPLACE else TOTP_SETUP, csrf) { primaryButton(t("totp-again")) }
    }

    fun done(codes: List<String>?) = page(t("totp-done-title")) {
        p { +t("totp-done-text") }
        if (codes != null) recoveryBlock(codes, "recovery-first-text")
        continueLink()
    }

    fun message(title: String, text: String, kind: AlertKind = AlertKind.INFO) = page(t(title)) { alert(kind, t(text)) }

    /** The new codes, once. */
    fun FlowContent.recoveryBlock(codes: List<String>, textKey: String) {
        p { +t(textKey) }
        codeBlock(codes.joinToString("\n"))
        p { +t("recovery-save") }
    }

    /** The way on from a page that ends a flow, so nobody is left on the one-time codes page with nothing to press. */
    fun FlowContent.continueLink() {
        p { a(href = SECURITY_PAGE, classes = "btn btn-primary") { +t("continue") } }
    }
}

internal fun Route.totpRoutes(deps: Deps) {
    val pages = SecurityPages(deps.tr)

    requireStepUp(StepUpKind.ACCOUNT) {
        for (path in listOf(TOTP_SETUP, TOTP_REPLACE)) {
            get(path) {
                val p = deps.principal(call) ?: return@get
                val has = deps.factors.totp(p.accountId) != null
                if (has != (path == TOTP_REPLACE)) return@get call.respondRedirect(if (has) TOTP_REPLACE else TOTP_SETUP)
                call.respondPage(pages.start(csrfToken(call), has))
            }

            // Generates the secret. It is sealed into totp_pending and shown in this one response, never again.
            post(path) {
                val p = deps.principal(call) ?: return@post
                val has = deps.factors.totp(p.accountId) != null
                if (has != (path == TOTP_REPLACE)) return@post call.redirectSeeOther(if (has) TOTP_REPLACE else TOTP_SETUP)
                deps.limit(ActionClass.STEP_UP, "totp:setup:${hex(p.accountId)}", Rules.stepUpAccount)?.let {
                    return@post call.respondLimited(Pages(deps.tr), it)
                }
                val account = deps.accounts.findById(p.accountId) ?: return@post call.respondRedirect("/signin")
                val secret = ByteArray(Totp.SECRET_BYTES).also(java.security.SecureRandom()::nextBytes)
                deps.factors.putPending(p.accountId, deps.secretBox.seal(secret, p.accountId), deps.clock())
                try {
                    call.respondPage(pages.secret(csrfToken(call), secret, account.emailDisplay, has))
                } finally {
                    secret.fill(0)
                }
            }
        }

        post("/security/totp/confirm") {
            val p = deps.principal(call) ?: return@post
            val replace = deps.factors.totp(p.accountId) != null
            deps.limit(ActionClass.STEP_UP, "totp:confirm:${hex(p.accountId)}", Rules.stepUpAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            val code = formParams(call, setOf("totp"), mapOf("totp" to 16))["totp"].orEmpty().filterNot { it.isWhitespace() }
            val sealed = deps.factors.pending(p.accountId, deps.clock())
                ?: return@post call.respondPage(pages.failed(csrfToken(call), "totp-expired", replace), HttpStatusCode.UnprocessableEntity)
            val secret = try {
                deps.secretBox.open(sealed, p.accountId)
            } catch (_: GeneralSecurityException) {
                return@post call.respondPage(pages.failed(csrfToken(call), "totp-expired", replace), HttpStatusCode.UnprocessableEntity)
            }
            val step = try {
                Totp.verify(secret, code, deps.clock(), null)
            } finally {
                secret.fill(0)
            }
            if (step == null) {
                // The secret was shown once; a wrong code ends this setup, as the page says.
                deps.factors.deletePending(p.accountId, sealed)
                return@post call.respondPage(pages.failed(csrfToken(call), "totp-bad", replace), HttpStatusCode.UnprocessableEntity)
            }
            // The first second factor brings the first recovery codes, stored in the same transaction as the factor.
            val first = if (deps.secondSteps.hasSecondFactor(p.accountId)) null else deps.recovery.fresh()
            val replaced = deps.factors.confirmPending(p.accountId, sealed, step, deps.clock(), first?.hashes)
                ?: return@post call.respondPage(pages.failed(csrfToken(call), "totp-expired", replace), HttpStatusCode.UnprocessableEntity)
            deps.auditCall(call, p.accountId, if (replaced) AuditAction.TOTP_REPLACE else AuditAction.TOTP_ADD, AuditResult.OK)
            val account = deps.accounts.findById(p.accountId)
            if (account != null) deps.sendMail(MailKind.FACTOR_CHANGED, account.emailDisplay)
            if (first != null) deps.auditCall(call, p.accountId, AuditAction.RECOVERY_REGENERATE, AuditResult.OK)
            call.respondPage(pages.done(first?.shown))
        }

        post("/security/totp/remove") {
            val p = deps.principal(call) ?: return@post
            deps.limit(ActionClass.STEP_UP, "totp:remove:${hex(p.accountId)}", Rules.stepUpAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            when (deps.factors.removeTotp(p.accountId)) {
                RemoveTotp.NONE -> call.redirectSeeOther(TOTP_SETUP)
                RemoveTotp.LAST_FACTOR -> {
                    deps.auditCall(call, p.accountId, AuditAction.TOTP_REMOVE, AuditResult.DENIED)
                    call.respondPage(pages.message("totp-remove-title", "totp-last-factor", AlertKind.ERROR), HttpStatusCode.Conflict)
                }
                RemoveTotp.REMOVED -> {
                    deps.auditCall(call, p.accountId, AuditAction.TOTP_REMOVE, AuditResult.OK)
                    deps.accounts.findById(p.accountId)?.let { deps.sendMail(MailKind.FACTOR_CHANGED, it.emailDisplay) }
                    call.respondPage(pages.message("totp-removed-title", "totp-removed-text"))
                }
            }
        }
    }
}
