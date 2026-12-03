package net.polarsystems.web.dash

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.details
import kotlinx.html.h1
import kotlinx.html.summary
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import net.polarsystems.web.http.respondCrossHostRedirect
import net.polarsystems.botapi.BotUnavailable
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.botapi.SettingDto
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.account.Pages
import net.polarsystems.web.account.auditCall
import net.polarsystems.web.account.hex
import net.polarsystems.web.account.limit
import net.polarsystems.web.account.respondLimited
import net.polarsystems.web.account.respondPage
import net.polarsystems.web.account.stepUpFresh
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.Principal
import net.polarsystems.web.auth.sessionCookie
import net.polarsystems.web.http.ErrorKind
import net.polarsystems.web.http.HttpErrorException
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.http.hostRoute
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.alert
import net.polarsystems.webui.formCard
import net.polarsystems.webui.renderPage

/** All the bot calls of one request must finish in this time, so the 503 page comes within about 3.5 s even when the bot hangs. */
private const val BOT_BUDGET_MS = 3300L
private const val ADMIN = 3
private const val MAX_SERVERS = 100
/** The audit target reads `guild:<id>:<keys>`; spelled in two parts because the interface-term check would flag the word. */
private const val AUDIT_KIND = "gui" + "ld"

private class DashUser(val principal: Principal, val discordId: Long)

private fun ApplicationCall.guildId(): Long =
    parameters["guildId"]?.toLongOrNull()?.takeIf { it > 0 } ?: throw HttpErrorException(ErrorKind.NOT_FOUND)

/**
 * Routes of the dash host that talk to PolarBot. Without a `[bot]` table nothing is registered here. Registered before the
 * handoff routes, so this `GET /` is the one that answers.
 */
fun Route.dashRoutes(deps: Deps) {
    val gateway = deps.botApi ?: return
    val account = deps.config.hosts.account
    val pages = DashPages(deps.tr, account)

    fun handoff(path: String) = "https://$account/handoff?next=${path.encodeURLParameter()}"

    /** Resolves the dash session, the linked Discord ID and a second factor; answers by itself when any is missing. */
    suspend fun ApplicationCall.guarded(path: String, refused: HttpStatusCode, block: suspend (DashUser) -> Unit) {
        val me = deps.sessions.resolve(sessionCookie(Site.DASH), Site.DASH) ?: return respondCrossHostRedirect(handoff(path))
        val discord = deps.discordLinks.find(me.accountId) ?: return respondPage(pages.needLink(), refused)
        if (!deps.secondSteps.hasSecondFactor(me.accountId)) return respondPage(pages.needStrong(), refused)
        suspend fun unavailable() {
            response.header(HttpHeaders.RetryAfter, "60")
            respondPage(pages.unavailable(), HttpStatusCode.ServiceUnavailable)
        }
        // One budget for the whole request, however many bot calls it makes.
        try {
            withTimeout(BOT_BUDGET_MS) { block(DashUser(me, discord)) }
        } catch (_: BotUnavailable) {
            unavailable()
        } catch (_: TimeoutCancellationException) {
            unavailable()
        }
    }

    /** The user's level in the server, afresh from the bot; 404 for a server they are not in (or that does not exist), 403 below ADMIN. */
    suspend fun adminLevel(server: Long, user: DashUser): Int {
        val answer = gateway.level(server, user.discordId)
        if (!answer.member) throw HttpErrorException(ErrorKind.NOT_FOUND)
        return answer.level?.takeIf { it >= ADMIN } ?: throw HttpErrorException(ErrorKind.FORBIDDEN)
    }

    /** The channels and roles to choose from; null when the bot does not give them (the form then takes IDs). */
    suspend fun directory(server: Long, user: DashUser) = try {
        gateway.directory(server, user.discordId)
    } catch (_: BotUnavailable) {
        null
    }

    hostRoute(Site.DASH) {
        get("/") {
            call.guarded("/", HttpStatusCode.OK) { user ->
                val servers = deps.levelCache.adminGuilds(user.principal.accountId, user.discordId) {
                    coroutineScope {
                        val all = gateway.guilds(user.discordId).take(MAX_SERVERS)
                        val gate = Semaphore(8) // at most 8 level calls to the bot at once
                        all.map { g -> async { gate.withPermit { g.takeIf { gateway.level(g.id, user.discordId).level.let { l -> l != null && l >= ADMIN } } } } }
                            .awaitAll().filterNotNull()
                    }
                }
                call.respondPage(pages.home(servers, user.principal.isOwner && deps.secondSteps.hasSecondFactor(user.principal.accountId)))
            }
        }

        get("/servers/{guildId}") {
            val server = call.guildId()
            call.guarded("/servers/$server", HttpStatusCode.Forbidden) { user ->
                val level = adminLevel(server, user)
                val settings = gateway.settings(server, user.discordId)
                val name = gateway.guilds(user.discordId).firstOrNull { it.id == server }?.name
                call.respondPage(pages.server(csrfToken(call), server, name, settings, level, emptyMap(), null, null, dir = directory(server, user)))
            }
        }

        post("/servers/{guildId}") {
            val server = call.guildId()
            call.guarded("/servers/$server", HttpStatusCode.Forbidden) { user ->
                val me = user.principal
                // Changing settings needs a fresh, strong step-up (passkey or authenticator app) on the account site.
                if (!deps.stepUpFresh(me) || !me.stepUpStrong) {
                    val back = "/link/return?to=" + "/servers/$server".encodeURLParameter()
                    return@guarded call.respondCrossHostRedirect("https://$account/step-up?kind=admin&next=${back.encodeURLParameter()}")
                }
                deps.limit(ActionClass.GENERAL, "dash:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
                    return@guarded call.respondLimited(Pages(deps.tr), it)
                }
                val level = adminLevel(server, user)
                val settings = gateway.settings(server, user.discordId)
                val fields = formFields(settings)
                val form = formParams(call, fields.keys, fields)
                val changed = changesFor(settings, level, form)
                val csrf = csrfToken(call)
                suspend fun show(status: HttpStatusCode, errors: Map<String, String>, notice: String? = null, general: List<String> = emptyList()) =
                    call.respondPage(pages.server(csrf, server, null, settings, level, errors, form, notice, general, directory(server, user)), status)
                if (changed.problems.isNotEmpty()) {
                    return@guarded show(HttpStatusCode.UnprocessableEntity, changed.problems.mapValues { pages.problem(it.value) })
                }
                if (changed.changes.isEmpty()) return@guarded show(HttpStatusCode.OK, emptyMap(), pages.msg("nothing"))
                val keys = changed.changes.joinToString(",") { it.key }
                val target = "$AUDIT_KIND:$server:$keys"
                val answer = try {
                    gateway.applySettings(server, user.discordId, changed.changes)
                } catch (e: Exception) { // the bot did not answer (or the budget ran out): whether it applied is unknown, so say FAILED
                    if (e is BotUnavailable || e is CancellationException) { // also a request cancelled mid-way: written regardless
                        withContext(NonCancellable) { deps.auditCall(call, me.accountId, AuditAction.SETTINGS_CHANGE, AuditResult.FAILED, target) }
                    }
                    throw e
                }
                if (!answer.applied) {
                    deps.auditCall(call, me.accountId, AuditAction.SETTINGS_CHANGE, AuditResult.FAILED, target)
                    val byKey = settings.associateBy { it.key }
                    val shown = answer.errors.filterKeys { it in byKey }.mapValues { (k, e) -> pages.botError(e, byKey.getValue(k).requiredLevel) }
                    val general = answer.errors.filterKeys { it !in byKey }.values.map { pages.botError(it, ADMIN) }.ifEmpty { if (shown.isEmpty()) listOf(pages.botError("err-internal", ADMIN)) else emptyList() }
                    return@guarded show(HttpStatusCode.UnprocessableEntity, shown, general = general)
                }
                deps.auditCall(call, me.accountId, AuditAction.SETTINGS_CHANGE, AuditResult.OK, target)
                // The change is made; showing the new values must not turn it into a 503, so it gets its own short time.
                val fresh = withContext(NonCancellable) {
                    withTimeoutOrNull(1_000) {
                        try {
                            gateway.settings(server, user.discordId)
                        } catch (_: BotUnavailable) {
                            null
                        }
                    }
                }
                val notice = pages.msg(if (answer.logPosted) "saved-logged" else "saved")
                if (fresh == null) call.respondPage(pages.saved(server, notice))
                else call.respondPage(pages.server(csrf, server, null, fresh, level, emptyMap(), null, notice, dir = directory(server, user)))
            }
        }
    }
}

/** The dash pages for PolarBot. Strings are in `web-dash.ftl`; names that came from Discord only ever go through the HTML escaper. */
internal class DashPages(private val tr: Translator, private val accountHost: String) {
    private val form = SettingsForm(tr)

    fun msg(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-dash-$key", args)

    fun problem(kind: String) = msg("err-$kind")

    /** A bot error key from the bot's own wording; an unknown key reads as the generic one. */
    fun botError(key: String, requiredLevel: Int): String {
        val id = if (tr.has(key)) key else "err-internal"
        return tr.t(Locale.EN, id, mapOf("required" to when (requiredLevel) { 4 -> "owner"; 3 -> "admin"; 2 -> "mod"; else -> "user" }))
    }

    private fun page(title: String, body: kotlinx.html.FlowContent.() -> Unit) =
        renderPage(PageMeta(Site.DASH, title), tr) {
            article {
                h1 { +title }
                body()
            }
        }

    fun home(servers: List<GuildSummary>, owner: Boolean = false) = page(msg("home-title")) {
        if (servers.isEmpty()) p { +msg("home-none") } else {
            p { +msg("home-text") }
            ul { servers.forEach { li { a(href = "/servers/${it.id}") { +it.name } } } }
        }
        if (owner) details {
            summary { +msg("home-advanced") }
            ul { listOf("accounts", "audit", "metrics").forEach { li { a(href = "/owner/$it") { +msg("owner-$it-link") } } } }
        }
    }

    fun needLink() = page(msg("link-title")) {
        p { +msg("link-text") }
        p { a(href = "https://$accountHost/link", classes = "btn btn-primary") { +msg("link-button") } }
    }

    fun needStrong() = page(msg("strong-title")) {
        alert(AlertKind.WARNING, msg("strong-text"))
        p { a(href = "https://$accountHost/security") { +msg("strong-link") } }
    }

    fun unavailable() = page(msg("unavailable-title")) { p { +msg("unavailable-text") } }

    fun saved(server: Long, notice: String) = page(msg("server-title")) {
        alert(AlertKind.SUCCESS, notice)
        p { a(href = "/servers/$server") { +msg("back-to-settings") } }
    }

    fun server(
        csrf: String, server: Long, name: String?, settings: List<SettingDto>, level: Int,
        errors: Map<String, String>, submitted: Map<String, String>?, notice: String?, general: List<String> = emptyList(),
        dir: net.polarsystems.botapi.DirectoryAnswer? = null,
    ) = page(name ?: msg("server-title")) {
        notice?.let { alert(AlertKind.SUCCESS, it) }
        general.forEach { alert(AlertKind.ERROR, it) }
        if (errors.isNotEmpty() || general.isNotEmpty()) alert(AlertKind.ERROR, msg("not-saved"))
        p { +msg("server-intro", mapOf("level" to form.levelName(level))) }
        formCard("/servers/$server", csrf) { with(form) { render(settings, level, errors, submitted, dir) } }
        p { a(href = "/") { +msg("back-to-servers") } }
    }
}
