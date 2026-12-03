package net.polarsystems.web.link

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.h2
import kotlinx.html.hiddenInput
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.proto.FieldError
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.proto.MinecraftUuid
import net.polarsystems.proto.MyLink
import net.polarsystems.proto.SteamId
import net.polarsystems.web.Deps
import net.polarsystems.web.account.Pages
import net.polarsystems.web.account.StepUpKind
import net.polarsystems.web.account.accountPage
import net.polarsystems.web.account.auditCall
import net.polarsystems.web.account.hex
import net.polarsystems.web.account.limit
import net.polarsystems.web.account.principal
import net.polarsystems.web.account.redirectSeeOther
import net.polarsystems.web.account.requireStepUp
import net.polarsystems.web.account.respondLimited
import net.polarsystems.web.account.respondPage
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.http.ErrorKind
import net.polarsystems.web.http.HttpErrorException
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.manager.ManagerForbidden
import net.polarsystems.web.manager.ManagerNotFound
import net.polarsystems.web.manager.ManagerUnavailable
import net.polarsystems.webui.Banner
import net.polarsystems.webui.dangerButton
import net.polarsystems.webui.field
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton
import java.time.Instant
import java.time.ZoneOffset

private const val GAMES_PAGE = "/link/games"
private const val REMOVE_PAGE = "/link/games/remove"
private val CODE = Regex("[0-9]{10}")

/** The pages of the game account link. Only the accounts the manager lists are shown; the Discord ID never is. */
internal class GameLinkPages(private val tr: Translator) {
    private fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-account-games-$key", args)

    private fun platform(p: LinkPlatform) = t("platform-${p.wire}")

    fun needDiscord() = tr.accountPage(t("title")) {
        p { +t("need-discord") }
        p { a(href = "/link", classes = "btn btn-primary") { +t("need-discord-link") } }
    }

    fun overview(csrf: String, links: List<MyLink>, banner: Banner?, bad: String? = null) = tr.accountPage(t("title"), banner) {
        p { +t("text") }
        formCard(GAMES_PAGE, csrf) {
            field("code", t("code"), InputType.text, "off", true, 10, bad)
            p { +t("code-help") }
            primaryButton(t("submit"))
        }
        h2 { +t("list-title") }
        if (links.isEmpty()) p { +t("none") } else ul {
            links.forEach { l ->
                li {
                    +t("line", mapOf("platform" to platform(l.platform), "account" to l.account.value, "since" to day(l.linkedAt)))
                    +" "
                    a(href = "$REMOVE_PAGE?platform=${l.platform.wire}&account=${l.account.value}") { +t("remove") }
                }
            }
        }
    }

    fun confirmRemove(csrf: String, platform: LinkPlatform, account: String) = tr.accountPage(t("remove-title")) {
        p { +t("remove-text", mapOf("platform" to platform(platform), "account" to account)) }
        formCard(REMOVE_PAGE, csrf) {
            hiddenInput(name = "platform") { value = platform.wire }
            hiddenInput(name = "account") { value = account }
            dangerButton(t("remove-submit"))
        }
        p { a(href = GAMES_PAGE) { +t("cancel") } }
    }

    fun removeForbidden() = tr.accountPage(t("remove-title")) {
        p { +t("remove-forbidden") }
        p { a(href = GAMES_PAGE) { +t("back") } }
    }

    fun unavailable() = tr.accountPage(t("unavailable-title")) {
        p { +t("unavailable-text") }
        p { a(href = GAMES_PAGE) { +t("back") } }
    }

    fun wrong() = t("code-wrong")
    fun malformed() = t("code-bad")

    private fun day(seconds: Long) = Instant.ofEpochSecond(seconds).atZone(ZoneOffset.UTC).toLocalDate().toString()
}

/** The game account's kind and id from a form or query, or null when they are not a valid pair. */
private fun parseAccount(platform: String?, account: String?): Pair<LinkPlatform, String>? {
    val kind = LinkPlatform.entries.firstOrNull { it.wire == platform } ?: return null
    val id = account ?: return null
    return try {
        if (kind == LinkPlatform.MINECRAFT) MinecraftUuid(id) else SteamId(id)
        kind to id
    } catch (_: FieldError) {
        null
    }
}

/** Linking game accounts with a code from the game. Without a `[manager]` table these routes do not exist (404). */
internal fun Route.gameLinkRoutes(deps: Deps) {
    val manager = deps.manager ?: return
    val pages = GameLinkPages(deps.tr)

    suspend fun io.ktor.server.application.ApplicationCall.unavailable() {
        response.header(HttpHeaders.RetryAfter, "60")
        respondPage(pages.unavailable(), HttpStatusCode.ServiceUnavailable)
    }

    /** The person's linked game accounts; none when the manager does not know the person. */
    suspend fun linksOf(discord: Long) = try {
        manager.myData(discord).links
    } catch (_: ManagerNotFound) {
        emptyList()
    }

    get(GAMES_PAGE) {
        val me = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val discord = deps.discordLinks.find(me.accountId) ?: return@get call.respondPage(pages.needDiscord())
        try {
            call.respondPage(pages.overview(csrfToken(call), linksOf(discord), null))
        } catch (_: ManagerUnavailable) {
            call.unavailable()
        }
    }

    post(GAMES_PAGE) {
        val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
        val discord = deps.discordLinks.find(me.accountId) ?: return@post call.respondPage(pages.needDiscord(), HttpStatusCode.UnprocessableEntity)
        val code = formParams(call, setOf("code"), mapOf("code" to 32))["code"].orEmpty().trim()
        suspend fun refuse(text: String) = try {
            call.respondPage(pages.overview(csrfToken(call), linksOf(discord), null, text), HttpStatusCode.UnprocessableEntity)
        } catch (_: ManagerUnavailable) {
            call.unavailable()
        }
        if (!CODE.matches(code)) return@post refuse(pages.malformed())
        // The manager limits guesses per Discord account too; this keeps one account from hammering it.
        deps.limit(ActionClass.GENERAL, "gamelink:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
            return@post call.respondLimited(Pages(deps.tr), it)
        }
        val linked = try {
            manager.linkConfirm(discord, code)
        } catch (_: ManagerUnavailable) {
            return@post call.unavailable()
        }
        deps.auditCall(call, me.accountId, AuditAction.GAME_LINK, if (linked) AuditResult.OK else AuditResult.DENIED)
        if (linked) call.redirectSeeOther(GAMES_PAGE) else refuse(pages.wrong())
    }

    requireStepUp(StepUpKind.ACCOUNT) {
        get(REMOVE_PAGE) {
            val (platform, account) = parseAccount(call.request.queryParameters["platform"], call.request.queryParameters["account"])
                ?: throw HttpErrorException(ErrorKind.NOT_FOUND)
            call.respondPage(pages.confirmRemove(csrfToken(call), platform, account))
        }

        post(REMOVE_PAGE) {
            val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            val form = formParams(call, setOf("platform", "account"), mapOf("platform" to 16, "account" to 64))
            val (platform, account) = parseAccount(form["platform"], form["account"]) ?: throw HttpErrorException(ErrorKind.BAD_REQUEST)
            val discord = deps.discordLinks.find(me.accountId) ?: return@post call.redirectSeeOther(GAMES_PAGE)
            deps.limit(ActionClass.GENERAL, "gamelink:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            val removed = try {
                manager.linkRemove(discord, platform, account)
            } catch (_: ManagerForbidden) { // a ban or mute is in force
                deps.auditCall(call, me.accountId, AuditAction.GAME_UNLINK, AuditResult.DENIED, platform.wire)
                return@post call.respondPage(pages.removeForbidden(), HttpStatusCode.Forbidden)
            } catch (_: ManagerUnavailable) {
                deps.auditCall(call, me.accountId, AuditAction.GAME_UNLINK, AuditResult.FAILED, platform.wire)
                return@post call.unavailable()
            }
            deps.auditCall(call, me.accountId, AuditAction.GAME_UNLINK, if (removed) AuditResult.OK else AuditResult.DENIED, platform.wire)
            call.redirectSeeOther(GAMES_PAGE)
        }
    }
}
