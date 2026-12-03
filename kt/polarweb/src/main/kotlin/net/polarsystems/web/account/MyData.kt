package net.polarsystems.web.account

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.html.a
import kotlinx.html.p
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.polarsystems.proto.MyDataResult
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.audit.AuditRow
import net.polarsystems.web.db.AccountData
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.manager.ManagerNotFound
import net.polarsystems.webui.formCard
import net.polarsystems.webui.primaryButton

const val DATA_PAGE = "/data"
const val EXPORT_PAGE = "/data/export"
const val EXPORT_FILE = "polarsystems-data.json"

/** Each of the bot and manager sections gets this long; a slow service never fails the export. */
private const val SECTION_BUDGET_MS = 2_000L
private const val MAX_EXPORT_AUDIT = 20_000
private const val AUDIT_PAGE = 1_000

private val PRETTY = Json { prettyPrint = true }
private val UNAVAILABLE: JsonElement = buildJsonObject { put("unavailable", true) }

private fun bytesHex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

private fun ms(v: Long?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)

private fun MyDataResult.json(): JsonElement = buildJsonObject {
    put("links", buildJsonArray {
        links.forEach { l ->
            add(buildJsonObject { put("platform", l.platform.wire); put("account", l.account.value); put("linked_at", l.linkedAt) })
        }
    })
    put("moderation", buildJsonArray {
        moderation.forEach { m ->
            add(buildJsonObject {
                put("action", m.action.wire); put("reason", m.reason.value); put("at", m.at); put("expires_at", ms(m.expiresAt))
            })
        }
    })
}

/** [block]'s answer, or `{"unavailable": true}` when the service is off, down, slow or answers badly. */
private suspend fun section(block: (suspend () -> JsonElement)?): JsonElement {
    if (block == null) return UNAVAILABLE
    return try {
        withTimeoutOrNull(SECTION_BUDGET_MS) { block() } ?: UNAVAILABLE
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        UNAVAILABLE
    }
}

private fun auditJson(rows: List<AuditRow>): JsonArray = buildJsonArray {
    rows.forEach { r ->
        add(buildJsonObject {
            put("seq", r.seq); put("at", r.at); put("action", r.action); put("target", r.target); put("result", r.result)
            put("ip", r.ipDisplay); put("device", r.deviceLabel)
        })
    }
}

/**
 * Everything polarweb knows about the account, plus what PolarBot and the manager give for the linked Discord ID. Never
 * a password hash, token, code, key or secret: the factor rows are described (name, dates, counts), not copied.
 */
internal suspend fun Deps.exportJson(accountId: ByteArray): String {
    val account = accounts.findById(accountId) ?: error("no such account")
    val discord = discordLinks.find(accountId)
    val data = AccountData(db)
    val totp = factors.totp(accountId)
    val rows = ArrayList<AuditRow>()
    while (rows.size < MAX_EXPORT_AUDIT) {
        val page = audit.forAccount(accountId, AUDIT_PAGE, rows.lastOrNull()?.seq)
        rows += page
        if (page.size < AUDIT_PAGE) break
    }
    val (bot, manager) = coroutineScope {
        val b = async { section(if (discord == null || botApi == null) null else ({ botApi.myData(discord) })) }
        val m = async {
            section(if (discord == null || manager == null) null else ({
                try { manager.myData(discord).json() } catch (_: ManagerNotFound) { MyDataResult(emptyList(), emptyList()).json() }
            }))
        }
        b.await() to m.await()
    }
    return PRETTY.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("exported_at", clock())
        put("account", buildJsonObject {
            put("id", bytesHex(accountId)); put("email", account.emailDisplay); put("display_name", account.displayName)
            put("created_at", account.createdAt); put("verified_at", ms(account.verifiedAt))
        })
        put("passkeys", buildJsonArray {
            factors.passkeys(accountId).forEach { p ->
                add(buildJsonObject { put("name", p.name); put("created_at", p.createdAt); put("last_used_at", p.lastUsedAt) })
            }
        })
        put("totp", buildJsonObject { put("on", totp != null); put("since", ms(totp?.createdAt)) })
        put("recovery_codes_left", recovery.remaining(accountId))
        put("signins", buildJsonArray {
            data.signins(accountId).forEach { s ->
                add(buildJsonObject {
                    put("created_at", s.createdAt); put("last_seen_at", s.lastSeenAt); put("ended_at", ms(s.endedAt))
                    put("device", s.deviceLabel); put("ip", s.ipDisplay)
                })
            }
        })
        put("roles", buildJsonArray {
            data.roles(accountId).forEach { r ->
                add(buildJsonObject { put("role", r.role); put("game", r.game?.let(::JsonPrimitive) ?: JsonNull); put("granted_at", r.grantedAt) })
            }
        })
        put("discord_id", discord?.let { JsonPrimitive(it) } ?: JsonNull)
        put("audit", auditJson(rows))
        put("bot", bot)
        put("manager", manager)
    })
}

/** `/data` (what is kept, with the way to the export and the deletion) and the export itself. */
internal fun Route.dataRoutes(deps: Deps) {
    get(DATA_PAGE) {
        val me = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val account = deps.accounts.findById(me.accountId) ?: return@get call.respondRedirect("/signin")
        call.respondPage(deps.tr.accountPage(deps.tr.at("data-title"), deps.noSecondStepBanner(me.accountId)) {
            p { +deps.tr.at("data-text", mapOf("email" to account.emailDisplay)) }
            p { +deps.tr.at("data-retention") }
            p { a(href = EXPORT_PAGE, classes = "btn btn-primary") { +deps.tr.at("data-export-link") } }
            p { a(href = DELETE_PAGE) { +deps.tr.at("data-delete-link") } }
        })
    }

    requireStepUp(StepUpKind.ACCOUNT) {
        get(EXPORT_PAGE) {
            call.respondPage(deps.tr.accountPage(deps.tr.at("export-title")) {
                p { +deps.tr.at("export-text") }
                formCard(EXPORT_PAGE, csrfToken(call)) { primaryButton(deps.tr.at("export-submit")) }
            })
        }

        post(EXPORT_PAGE) {
            val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            deps.limit(ActionClass.GENERAL, "export:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
                return@post call.respondLimited(Pages(deps.tr), it)
            }
            val json = deps.exportJson(me.accountId)
            deps.auditCall(call, me.accountId, AuditAction.EXPORT, AuditResult.OK)
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$EXPORT_FILE\"")
            call.respondText(json, ContentType.Application.Json)
        }
    }

    deleteRoutes(deps)
}
