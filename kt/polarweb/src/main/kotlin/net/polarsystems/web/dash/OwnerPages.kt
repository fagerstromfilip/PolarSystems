package net.polarsystems.web.dash

import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.p
import net.polarsystems.web.http.respondCrossHostRedirect
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.account.hex
import net.polarsystems.web.account.limit
import net.polarsystems.web.account.normaliseEmail
import net.polarsystems.web.account.redirectSeeOther
import net.polarsystems.web.account.respondLimited
import net.polarsystems.web.account.respondPage
import net.polarsystems.web.account.stepUpFresh
import net.polarsystems.web.account.Pages
import net.polarsystems.web.account.auditCall
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.audit.AuditRow
import net.polarsystems.web.audit.VerifyResult
import net.polarsystems.web.auth.Principal
import net.polarsystems.web.auth.sessionCookie
import net.polarsystems.web.db.GAME_ID
import net.polarsystems.web.db.GrantResult
import net.polarsystems.web.db.AccountData
import net.polarsystems.web.db.AccountOverview
import net.polarsystems.web.db.Roles
import net.polarsystems.web.http.ErrorKind
import net.polarsystems.web.http.HttpErrorException
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.http.hostRoute
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.metrics.RouteStat
import net.polarsystems.web.metrics.Metrics
import net.polarsystems.web.limit.Rules
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.NavItem
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.alert
import net.polarsystems.webui.dataTable
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton
import net.polarsystems.webui.renderPage
import net.polarsystems.webui.secondaryButton
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private const val PAGE_ROWS = 50
private const val ACCOUNTS_PAGE = "/owner/accounts"
private const val AUDIT_PAGE = "/owner/audit"
private const val METRICS_PAGE = "/owner/metrics"
private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)
private fun stamp(ms: Long) = STAMP.format(Instant.ofEpochMilli(ms))

private class OwnerPages(private val tr: Translator) {
    private fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-dash-owner-$key", args)

    private fun page(current: String, title: String, body: kotlinx.html.FlowContent.() -> Unit) =
        renderPage(
            PageMeta(
                Site.DASH, title,
                nav = listOf(
                    NavItem(t("accounts-link"), ACCOUNTS_PAGE, current == ACCOUNTS_PAGE),
                    NavItem(t("audit-link"), AUDIT_PAGE, current == AUDIT_PAGE),
                    NavItem(t("metrics-link"), METRICS_PAGE, current == METRICS_PAGE),
                ),
            ),
            tr,
        ) {
            article {
                h1 { +title }
                body()
            }
        }

    private fun factors(a: AccountOverview) =
        listOfNotNull(
            t("factor-passkey").takeIf { a.passkeys }, t("factor-totp").takeIf { a.totp }, t("factor-recovery").takeIf { a.recovery },
        ).ifEmpty { listOf(t("none")) }.joinToString(", ")

    private fun roles(a: AccountOverview) =
        (listOfNotNull(t("role-owner").takeIf { a.isOwner }) +
            a.grants.map { if (it == "*") t("role-all") else t("role-game", mapOf("game" to it)) }).ifEmpty { listOf(t("none")) }.joinToString(", ")

    /** [error] is a `err-*` key; [done] is `grant` or `revoke`. */
    fun accounts(csrf: String, rows: List<AccountOverview>, more: Long?, error: String? = null, done: String? = null) =
        page(ACCOUNTS_PAGE, t("accounts-title")) {
            done?.let { if (it == "grant" || it == "revoke") alert(AlertKind.SUCCESS, t("done-$it")) }
            error?.let { alert(AlertKind.ERROR, t(it)) }
            dataTable(
                t("accounts-label"),
                listOf("col-email", "col-created", "col-verified", "col-factors", "col-roles").map(::t),
                rows.map { listOf(it.emailDisplay, stamp(it.createdAt), it.verifiedAt?.let(::stamp) ?: t("no"), factors(it), roles(it)) },
            )
            more?.let { p { a(href = "$ACCOUNTS_PAGE?before=$it") { +t("older") } } }
            h2 { +t("roles-title") }
            p { +t("roles-text") }
            for (action in listOf("grant", "revoke")) {
                formCard("/owner/roles/$action", csrf) {
                    field("email", t("field-email"), InputType.email, "off", true, 320)
                    field("game", t("field-game"), InputType.text, "off", false, 64)
                    if (action == "grant") primaryButton(t("grant")) else secondaryButton(t("revoke"))
                }
            }
        }

    fun audit(csrf: String, rows: List<AuditRow>, more: Long?, verified: VerifyResult? = null) =
        page(AUDIT_PAGE, t("audit-title")) {
            verified?.let { if (it.ok) alert(AlertKind.SUCCESS, t("audit-ok")) else alert(AlertKind.ERROR, t("audit-bad", mapOf("seq" to (it.firstBadSeq ?: 0L)))) }
            formCard("/owner/audit/verify", csrf) { secondaryButton(t("audit-verify")) }
            if (rows.isEmpty()) p { +t("audit-empty") } else dataTable(
                t("audit-label"),
                listOf("seq", "when", "what", "result", "who", "target", "ip", "device").map { t("audit-col-$it") },
                rows.map {
                    listOf(
                        it.seq.toString(), stamp(it.at), it.action.lowercase().replace('_', ' '), it.result.lowercase(),
                        it.accountRef?.let { r -> hex(r).take(8) } ?: "-", it.target, it.ipDisplay, it.deviceLabel,
                    )
                },
            )
            more?.let { p { a(href = "$AUDIT_PAGE?before=$it") { +t("older") } } }
        }

    /** Per window (hours): the busiest routes with error shares and latency, then the 500s by exception class. */
    fun metrics(routes: List<Pair<Int, List<RouteStat>>>, errors: List<Pair<Int, List<Pair<String, Long>>>>) =
        page(METRICS_PAGE, t("metrics-title")) {
            p { +t("metrics-text") }
            fun pct(n: Long, of: Long) = "%.1f%%".format(java.util.Locale.ROOT, 100.0 * n / of)
            for ((hours, rows) in routes) {
                h2 { +t("metrics-window-$hours") }
                if (rows.isEmpty()) p { +t("metrics-empty") } else dataTable(
                    t("metrics-window-$hours"),
                    listOf("host", "route", "count", "client", "server", "avg", "max").map { t("metrics-col-$it") },
                    rows.map { listOf(it.host, it.route, it.count.toString(), pct(it.client, it.count), pct(it.server, it.count), "${it.totalMs / it.count} ms", "${it.maxMs} ms") },
                )
            }
            for ((hours, rows) in errors) {
                h2 { +t("metrics-errors-$hours") }
                if (rows.isEmpty()) p { +t("metrics-none") } else dataTable(t("metrics-errors-$hours"), listOf("class", "count").map { t("metrics-col-$it") }, rows.map { listOf(it.first, it.second.toString()) })
            }
        }
}

private fun OwnerPages.metricsPage(m: Metrics) = m.flush().let { metrics(listOf(24 to m.topRoutes(24), 7 * 24 to m.topRoutes(7 * 24)), listOf(24 to m.topErrors(24), 7 * 24 to m.topErrors(7 * 24))) }

private fun ApplicationCall.before(): Long? = request.queryParameters["before"]?.toLongOrNull()?.takeIf { it > 0 }

/**
 * Owner pages of the dash host: the account list, the audit log with a chain check, and the game-admin role. Only for an
 * owner with a passkey or authenticator app; everyone else, signed in or not, gets 404 (never 403). Every POST also needs a
 * fresh, strong step-up, which sends the person to the account site and back.
 */
fun Route.ownerRoutes(deps: Deps) {
    val account = deps.config.hosts.account
    val pages = OwnerPages(deps.tr)

    /** The owner behind the dash session; 404 without a session and for anyone who is no owner with a second factor. */
    suspend fun ApplicationCall.owner(path: String, block: suspend (Principal) -> Unit) {
        val me = deps.sessions.resolve(sessionCookie(Site.DASH), Site.DASH) ?: throw HttpErrorException(ErrorKind.NOT_FOUND)
        if (!me.isOwner || !deps.secondSteps.hasSecondFactor(me.accountId)) throw HttpErrorException(ErrorKind.NOT_FOUND)
        block(me)
    }

    /** Like [owner], plus a fresh and strong step-up (else on to the account site for one) and a per-account rate limit. */
    suspend fun ApplicationCall.ownerPost(path: String, block: suspend (Principal) -> Unit) = owner(path) { me ->
        if (!deps.stepUpFresh(me) || !me.stepUpStrong) {
            val back = "/link/return?to=" + path.encodeURLParameter()
            return@owner respondCrossHostRedirect("https://$account/step-up?kind=admin&next=${back.encodeURLParameter()}")
        }
        deps.limit(ActionClass.GENERAL, "owner:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
            return@owner respondLimited(Pages(deps.tr), it)
        }
        block(me)
    }

    fun accountsPage(csrf: String, before: Long?, error: String? = null, done: String? = null): String {
        val rows = AccountData(deps.db).overview(before, PAGE_ROWS + 1)
        return pages.accounts(csrf, rows.take(PAGE_ROWS), rows.getOrNull(PAGE_ROWS - 1)?.takeIf { rows.size > PAGE_ROWS }?.rowid, error, done)
    }

    fun auditPage(csrf: String, before: Long?, verified: VerifyResult? = null): String {
        val rows = deps.audit.all(PAGE_ROWS + 1, before)
        return pages.audit(csrf, rows.take(PAGE_ROWS), rows.getOrNull(PAGE_ROWS - 1)?.takeIf { rows.size > PAGE_ROWS }?.seq, verified)
    }

    hostRoute(Site.DASH) {
        get(ACCOUNTS_PAGE) {
            call.owner(ACCOUNTS_PAGE) { call.respondPage(accountsPage(csrfToken(call), call.before(), done = call.request.queryParameters["done"])) }
        }

        get(AUDIT_PAGE) {
            call.owner(AUDIT_PAGE) { call.respondPage(auditPage(csrfToken(call), call.before())) }
        }

        get(METRICS_PAGE) {
            call.owner(METRICS_PAGE) { call.respondPage(pages.metricsPage(deps.metrics)) }
        }

        post("/owner/audit/verify") {
            call.ownerPost(AUDIT_PAGE) {
                formParams(call, emptySet(), emptyMap())
                call.respondPage(auditPage(csrfToken(call), null, deps.audit.verify()))
            }
        }

        for (action in listOf("grant", "revoke")) {
            post("/owner/roles/$action") {
                call.ownerPost(ACCOUNTS_PAGE) {
                    val form = formParams(call, setOf("email", "game"), mapOf("email" to 512, "game" to 128))
                    suspend fun refuse(key: String) = call.respondPage(accountsPage(csrfToken(call), null, error = key), HttpStatusCode.UnprocessableEntity)
                    val target = normaliseEmail(form["email"].orEmpty())?.let(deps.accounts::findByEmail)?.takeIf { it.deletedAt == null }
                        ?: return@ownerPost refuse("err-account")
                    val game = form["game"]?.trim()?.takeIf { it.isNotEmpty() }
                    if (game != null && !GAME_ID.matches(game)) return@ownerPost refuse("err-game")
                    val label = (if (game == null) "game_admin" else "game_admin:$game")
                    val roles = Roles(deps.db)
                    if (action == "grant") {
                        when (roles.grantGameAdmin(target.id, game, deps.clock())) {
                            GrantResult.NEEDS_FACTOR -> {
                                deps.auditCall(call, target.id, AuditAction.ROLE_GRANT, AuditResult.DENIED, label)
                                return@ownerPost refuse("err-factor")
                            }
                            GrantResult.ALREADY -> return@ownerPost refuse("err-already")
                            GrantResult.GRANTED -> Unit
                        }
                        deps.auditCall(call, target.id, AuditAction.ROLE_GRANT, AuditResult.OK, label)
                    } else {
                        if (!roles.revokeGameAdmin(target.id, game)) return@ownerPost refuse("err-not-granted")
                        deps.auditCall(call, target.id, AuditAction.ROLE_REVOKE, AuditResult.OK, label)
                    }
                    call.redirectSeeOther("$ACCOUNTS_PAGE?done=$action")
                }
            }
        }
    }
}
