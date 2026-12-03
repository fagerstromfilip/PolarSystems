package net.polarsystems.web.account

import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.p
import kotlinx.html.summary
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.audit.AuditRow
import net.polarsystems.web.auth.SigninId
import net.polarsystems.web.auth.SigninView
import net.polarsystems.web.db.PasskeyRow
import net.polarsystems.web.http.csrfToken
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.Banner
import net.polarsystems.webui.BadgeKind
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.badge
import net.polarsystems.webui.dangerButton
import net.polarsystems.webui.dataTable
import net.polarsystems.webui.formCard
import net.polarsystems.webui.renderPage
import net.polarsystems.webui.secondaryButton
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

const val SECURITY_PAGE = "/security"
const val PASSWORD_PAGE = "/security/password"
const val EMAIL_PAGE = "/security/email"
private const val AUDIT_ROWS = 50

internal fun Translator.at(key: String, args: Map<String, Any> = emptyMap()) = t(Locale.EN, "web-account-$key", args)

/** An account-site page with a title; [banner] is the "no second factor" warning where it applies. */
internal fun Translator.accountPage(title: String, banner: Banner? = null, body: FlowContent.() -> Unit): String =
    renderPage(PageMeta(Site.ACCOUNT, title, banner = banner), this) {
        article {
            h1 { +title }
            body()
        }
    }

internal fun Deps.noSecondStepBanner(accountId: ByteArray): Banner? =
    if (secondSteps.hasSecondFactor(accountId)) null else Banner(AlertKind.WARNING, tr.at("banner-no-second-step"))

private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)
private fun stamp(ms: Long) = STAMP.format(Instant.ofEpochMilli(ms))
private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().toString()

private fun actionText(name: String) = name.lowercase().replace('_', ' ').replace("signin", "sign in").replace("signout", "sign out")

private class Overview(
    val passkeys: List<PasskeyRow>, val totpSince: Long?, val recoveryLeft: Int,
    val signins: List<SigninView>, val current: SigninId, val activity: List<AuditRow>,
)

private class OverviewPage(private val tr: Translator) {
    private fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.at(key, args)

    fun render(csrf: String, banner: Banner?, o: Overview) = tr.accountPage(t("sec-title"), banner) {
        h2 { +t("sec-factors") }
        if (o.passkeys.isEmpty()) p { +t("sec-passkeys-none") }
        o.passkeys.forEach { p { +t("sec-passkey-line", mapOf("name" to it.name, "added" to day(it.createdAt), "used" to day(it.lastUsedAt))) } }
        p { a(href = PASSKEY_PAGE) { +t("sec-passkeys-manage") } }
        p { +if (o.totpSince != null) t("sec-totp-on", mapOf("since" to day(o.totpSince))) else t("sec-totp-off") }
        p { a(href = TOTP_SETUP) { +t("sec-totp-manage") } }
        p { +t("sec-recovery-count", mapOf("count" to o.recoveryLeft)) }
        p { a(href = RECOVERY_PAGE) { +t("sec-recovery-manage") } }

        h2 { +t("sec-change") }
        p { a(href = PASSWORD_PAGE) { +t("sec-change-password") } }
        p { a(href = EMAIL_PAGE) { +t("sec-change-email") } }
        p { a(href = "/data") { +t("sec-delete") } }

        // Closed until chosen: where you are signed in, and the activity log.
        details {
            summary { +t("sec-advanced") }
            h2 { +t("sec-signins") }
            o.signins.forEach { s ->
                div("card") {
                    p { +t("sec-signin-line", mapOf("device" to s.deviceLabel, "ip" to s.ipDisplay, "created" to stamp(s.createdAt), "seen" to stamp(s.lastSeenAt))) }
                    if (s.id == o.current) badge(t("sec-this-device"), BadgeKind.OK)
                    else formCard("/security/signins/${hex(s.id.bytes)}/end", csrf) { secondaryButton(t("sec-end")) }
                }
            }
            if (o.signins.size > 1) formCard("/security/signins/end-others", csrf) { dangerButton(t("sec-end-others")) }

            h2 { +t("sec-activity") }
            dataTable(
                t("sec-activity-label"),
                listOf("sec-col-when", "sec-col-what", "sec-col-result", "sec-col-ip", "sec-col-device").map(::t),
                o.activity.map { listOf(stamp(it.at), actionText(it.action), it.result.lowercase(), it.ipDisplay, it.deviceLabel) },
            )
        }
    }
}

private fun fromHex(s: String): ByteArray? =
    if (s.length == 32 && s.all { it in '0'..'9' || it in 'a'..'f' }) ByteArray(16) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() } else null

/** `/security`: what protects the account, where it is signed in, and what happened lately. Shows no secret, code or hash. */
internal fun Route.securityRoutes(deps: Deps) {
    val page = OverviewPage(deps.tr)

    get(SECURITY_PAGE) {
        val p = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val overview = Overview(
            deps.factors.passkeys(p.accountId), deps.factors.totp(p.accountId)?.createdAt, deps.recovery.remaining(p.accountId),
            deps.sessions.list(p.accountId), p.signinId, deps.audit.forAccount(p.accountId, AUDIT_ROWS),
        )
        call.respondPage(page.render(csrfToken(call), deps.noSecondStepBanner(p.accountId), overview))
    }

    post("/security/signins/end-others") {
        val p = deps.principal(call) ?: return@post call.respondRedirect("/signin")
        deps.sessions.endAllExcept(p.accountId, p.signinId)
        deps.auditCall(call, p.accountId, AuditAction.SESSION_REVOKE, AuditResult.OK, "others")
        call.redirectSeeOther(SECURITY_PAGE)
    }

    post("/security/signins/{id}/end") {
        val p = deps.principal(call) ?: return@post call.respondRedirect("/signin")
        val id = fromHex(call.parameters["id"].orEmpty())?.let(::SigninId)
        // Only this account's own, still open sign-ins; any other id answers like an ended one.
        if (id != null && deps.sessions.list(p.accountId).any { it.id == id }) {
            deps.sessions.end(id)
            deps.auditCall(call, p.accountId, AuditAction.SESSION_REVOKE, AuditResult.OK, "one")
            if (id == p.signinId) {
                call.clearCookie(net.polarsystems.web.auth.ACCOUNT_COOKIE)
                return@post call.redirectSeeOther("/signin")
            }
        }
        call.redirectSeeOther(SECURITY_PAGE)
    }

    passwordChangeRoutes(deps)
    emailChangeRoutes(deps)
}
