package net.polarsystems.web.dash

import io.ktor.http.HttpHeaders
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.html.ButtonType
import kotlinx.html.FormMethod
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.button
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import net.polarsystems.web.http.respondCrossHostRedirect
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.GameInfo
import net.polarsystems.proto.GameState
import net.polarsystems.proto.ServerStatus
import net.polarsystems.web.Deps
import net.polarsystems.web.account.Pages
import net.polarsystems.web.account.auditCall
import net.polarsystems.web.account.hex
import net.polarsystems.web.account.limit
import net.polarsystems.web.account.redirectSeeOther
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
import net.polarsystems.web.manager.CONTROL_TIMEOUT_MS
import net.polarsystems.web.manager.ManagerNotFound
import net.polarsystems.web.manager.ManagerTimeout
import net.polarsystems.web.manager.ManagerUnavailable
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.alert
import net.polarsystems.webui.codeBlock
import net.polarsystems.webui.formCard
import net.polarsystems.webui.renderPage

/** All the manager calls of one request must finish in this time, so the 503 page comes within about 3.5 s. */
private const val MANAGER_BUDGET_MS = 3300L
/** A control action has its own, longer wait (the client times out first, at 20 s). */
private const val CONTROL_BUDGET_MS = CONTROL_TIMEOUT_MS + 5_000L
private const val LOG_LINES = 200
private val GAME_ID = Regex("[a-z0-9_-]{1,32}")

/** The games a `game_admin` may manage: all of them (a grant with no game) or the named ones. */
private class Grants(val all: Boolean, val games: Set<String>) {
    val any get() = all || games.isNotEmpty()
    fun allows(game: String) = all || game in games
}

private fun Deps.grantsOf(accountId: ByteArray): Grants = db.read { c ->
    c.prepareStatement("SELECT game FROM role_grants WHERE account_id = ? AND role = 'game_admin'").use { st ->
        st.setBytes(1, accountId)
        st.executeQuery().use { rs ->
            var all = false
            val games = HashSet<String>()
            while (rs.next()) {
                val game = rs.getString(1)
                if (game == null) all = true else games += game
            }
            Grants(all, games)
        }
    }
}

private fun ApplicationCall.gameId(): String =
    parameters["id"]?.takeIf { GAME_ID.matches(it) } ?: throw HttpErrorException(ErrorKind.NOT_FOUND)

private fun ControlAction.audit() = when (this) {
    ControlAction.START -> AuditAction.GAME_START
    ControlAction.STOP -> AuditAction.GAME_STOP
    else -> AuditAction.GAME_RESTART
}

/**
 * Game-server pages of the dash host, for accounts with a `game_admin` grant and a second factor. Without a `[manager]`
 * table nothing is registered (404). Every reason to refuse looks like a missing page, so nothing reveals which game
 * servers exist. Starting, stopping and restarting also need `can_control` and a fresh, strong step-up.
 */
fun Route.gameRoutes(deps: Deps) {
    val manager = deps.manager ?: return
    val canControl = deps.config.manager?.canControl == true
    val account = deps.config.hosts.account
    val pages = GamePages(deps.tr)

    fun handoff(path: String) = "https://$account/handoff?next=${path.encodeURLParameter()}"

    suspend fun ApplicationCall.guarded(path: String, game: String?, budgetMs: Long = MANAGER_BUDGET_MS, block: suspend (Principal) -> Unit) {
        val me = deps.sessions.resolve(sessionCookie(Site.DASH), Site.DASH) ?: return respondCrossHostRedirect(handoff(path))
        if (!deps.secondSteps.hasSecondFactor(me.accountId)) throw HttpErrorException(ErrorKind.NOT_FOUND)
        val grants = deps.grantsOf(me.accountId)
        if (!grants.any || (game != null && !grants.allows(game))) throw HttpErrorException(ErrorKind.NOT_FOUND)
        suspend fun unavailable() {
            response.header(HttpHeaders.RetryAfter, "60")
            respondPage(pages.unavailable(), io.ktor.http.HttpStatusCode.ServiceUnavailable)
        }
        try {
            withTimeout(budgetMs) { block(me) }
        } catch (_: ManagerUnavailable) {
            unavailable()
        } catch (_: TimeoutCancellationException) {
            unavailable()
        } catch (_: ManagerNotFound) {
            throw HttpErrorException(ErrorKind.NOT_FOUND)
        }
    }

    hostRoute(Site.DASH) {
        get("/games") {
            call.guarded("/games", null) { me ->
                val grants = deps.grantsOf(me.accountId)
                call.respondPage(pages.list(manager.games().filter { grants.allows(it.id.value) }))
            }
        }

        get("/games/{id}") {
            val id = call.gameId()
            call.guarded("/games/$id", id) {
                val (status, lines) = coroutineScope {
                    val s = async { manager.status(id) }
                    val l = async { manager.logTail(id, LOG_LINES) }
                    s.await() to l.await()
                }
                call.respondPage(pages.detail(csrfToken(call), id, status, lines, canControl, call.request.queryParameters["done"]))
            }
        }

        for (action in listOf(ControlAction.START, ControlAction.STOP, ControlAction.RESTART)) {
            post("/games/{id}/${action.wire}") {
                val id = call.gameId()
                call.guarded("/games/$id", id, CONTROL_BUDGET_MS) { me ->
                    formParams(call, emptySet(), emptyMap()) // the form has no fields but the CSRF token
                    if (!canControl) {
                        deps.auditCall(call, me.accountId, action.audit(), AuditResult.DENIED, id)
                        throw HttpErrorException(ErrorKind.FORBIDDEN)
                    }
                    if (!deps.stepUpFresh(me) || !me.stepUpStrong) {
                        val back = "/link/return?to=" + "/games/$id".encodeURLParameter()
                        return@guarded call.respondCrossHostRedirect("https://$account/step-up?kind=admin&next=${back.encodeURLParameter()}")
                    }
                    deps.limit(ActionClass.GENERAL, "game:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
                        return@guarded call.respondLimited(Pages(deps.tr), it)
                    }
                    val answer = try {
                        manager.control(id, action)
                    } catch (e: Exception) { // no answer: whether it happened is unknown, so the entry says FAILED
                        if (e is ManagerUnavailable || e is CancellationException) {
                            // Written even when the handler is cancelled (browser gone, budget out).
                            val target = if (e is ManagerTimeout || e is CancellationException) "$id:timeout" else id
                            withContext(NonCancellable) { deps.auditCall(call, me.accountId, action.audit(), AuditResult.FAILED, target) }
                        }
                        if (e is ManagerTimeout) return@guarded call.redirectSeeOther("/games/$id?done=timeout")
                        throw e
                    }
                    val failed = answer.message != null || answer.state == GameState.UNKNOWN
                    deps.auditCall(call, me.accountId, action.audit(), if (failed) AuditResult.FAILED else AuditResult.OK, id)
                    call.redirectSeeOther("/games/$id?done=${if (failed) "failed" else action.wire}")
                }
            }
        }
    }
}

/** The pages. Strings are in `web-dash.ftl`; everything that came from the manager only ever goes through the HTML escaper. */
internal class GamePages(private val tr: Translator) {
    private fun msg(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-dash-games-$key", args)

    private fun page(title: String, body: kotlinx.html.FlowContent.() -> Unit) =
        renderPage(PageMeta(Site.DASH, title), tr) {
            article {
                h1 { +title }
                body()
            }
        }

    private fun state(s: GameState) = msg("state-${s.wire}")

    fun unavailable() = page(msg("unavailable-title")) { p { +msg("unavailable-text") } }

    fun list(rows: List<GameInfo>) = page(msg("title")) {
        if (rows.isEmpty()) p { +msg("none") } else {
            p { +msg("text") }
            ul { rows.forEach { li { a(href = "/games/${it.id.value}") { +"${it.id.value} (${state(it.state)})" } } } }
        }
    }

    fun detail(csrf: String, id: String, status: ServerStatus, lines: List<String>, canControl: Boolean, done: String?) =
        page(msg("detail-title", mapOf("id" to id))) {
            when (done) {
                "start", "stop", "restart" -> alert(AlertKind.SUCCESS, msg("done-$done"))
                "failed" -> alert(AlertKind.ERROR, msg("done-failed"))
                "timeout" -> alert(AlertKind.WARNING, msg("done-timeout"))
            }
            p { +msg("state", mapOf("state" to state(status.state))) }
            status.players?.let { n ->
                p { +(status.maxPlayers?.let { msg("players-max", mapOf("count" to n, "max" to it)) } ?: msg("players", mapOf("count" to n))) }
            }
            if (canControl) p { +msg("control-help") } else alert(AlertKind.INFO, msg("control-off"))
            for (action in listOf(ControlAction.START, ControlAction.STOP, ControlAction.RESTART)) {
                formCard("/games/$id/${action.wire}", csrf) {
                    button(type = ButtonType.submit, classes = "btn " + if (action == ControlAction.START) "btn-primary" else "btn-secondary") {
                        if (!canControl) attributes["disabled"] = "disabled"
                        +msg(action.wire)
                    }
                }
            }
            form(action = "/games/$id", method = FormMethod.get, classes = "formcard card") {
                button(type = ButtonType.submit, classes = "btn btn-secondary") { +msg("refresh") }
            }
            h2 { +msg("log-title") }
            if (lines.isEmpty()) p { +msg("log-empty") } else codeBlock(lines.joinToString("\n"))
            p { a(href = "/games") { +msg("back") } }
        }
}
