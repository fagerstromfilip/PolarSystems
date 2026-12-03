package net.polarsystems.polarbot.internalapi

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.polarsystems.botapi.ApplyAnswer
import net.polarsystems.botapi.ApplyRequest
import net.polarsystems.botapi.BotProtocol
import net.polarsystems.botapi.Diff
import net.polarsystems.botapi.DirectoryAnswer
import net.polarsystems.botapi.NamedId
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.botapi.LevelAnswer
import net.polarsystems.botapi.SettingDto
import net.polarsystems.polarbot.db.MY_DATA_LIMIT
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.PrivacyRepo
import net.polarsystems.polarbot.db.TicketsRepo
import net.polarsystems.polarbot.commands.configRequiredLevel
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.settings.ApplyResult
import net.polarsystems.polarbot.settings.Change
import net.polarsystems.polarbot.settings.LevelOf
import net.polarsystems.polarbot.settings.GuildInfo
import net.polarsystems.polarbot.settings.SettingsRegistry

/** What the handlers ask Discord (the JDA cache). `null` / empty: the user is not a member. */
interface Directory {
    /** The user's `/perms` level in the server from their live roles, or null when they are not a member of it. */
    fun level(guild: Long, user: Long): Level?

    /** The level as a function of the stored role levels, for use inside the write transaction (null: not a member). */
    fun resolver(guild: Long, user: Long): LevelOf? = level(guild, user)?.let { l -> { _ -> l } }
    fun guildExists(guild: Long): Boolean
    fun guilds(user: Long): List<GuildSummary>
    fun guildName(guild: Long): String?
}

class Response(val status: Int, val body: JsonElement)

private val NOT_FOUND = Response(404, JsonObject(mapOf("error" to JsonPrimitive("not found"))))
private val FORBIDDEN = Response(403, JsonObject(mapOf("error" to JsonPrimitive("forbidden"))))
private val BAD_REQUEST = Response(400, JsonObject(mapOf("error" to JsonPrimitive("bad request"))))

/**
 * The five endpoints. The request never says what level the actor has: it is computed here from the actor's live roles and
 * handed to [SettingsRegistry.apply], so the dashboard can do exactly what the slash commands let that user do.
 */
class Handlers(
    private val directory: Directory,
    private val registry: SettingsRegistry,
    private val privacy: PrivacyRepo,
    private val notes: NotesRepo,
    private val tickets: TicketsRepo,
    private val dashboardLog: DashboardLog,
    private val info: GuildInfo,
    private val logTimeoutMs: Long = 2_000,
) {
    suspend fun handle(req: ApiRequest): Response {
        val json = BotProtocol.json
        val q = req.query
        return when (req.method to req.path) {
            "GET" to "/v1/level" -> {
                val guild = q.long("guild") ?: return BAD_REQUEST
                val user = q.long("user") ?: return BAD_REQUEST
                val level = directory.level(guild, user)
                ok(json.encodeToJsonElement(LevelAnswer.serializer(), LevelAnswer(level?.value, level != null)))
            }
            "GET" to "/v1/guilds" -> {
                val user = q.long("user") ?: return BAD_REQUEST
                ok(json.encodeToJsonElement(ListSerializer(GuildSummary.serializer()), directory.guilds(user)))
            }
            "GET" to "/v1/settings" -> {
                val guild = q.long("guild") ?: return BAD_REQUEST
                val actor = q.long("user") ?: return BAD_REQUEST
                if (!directory.guildExists(guild)) return NOT_FOUND
                // Same bar as `/config view`: the requester's live level, never a claim.
                if ((directory.level(guild, actor)?.value ?: -1) < configRequiredLevel("view").value) return FORBIDDEN
                val dtos = registry.view(guild).map {
                    SettingDto(it.key, it.group, it.type.name.lowercase(), it.value, it.allowed ?: JsonNull, it.requiredLevel.value, it.labelKey, it.helpKey)
                }
                ok(json.encodeToJsonElement(ListSerializer(SettingDto.serializer()), dtos))
            }
            "GET" to "/v1/directory" -> {
                val guild = q.long("guild") ?: return BAD_REQUEST
                val actor = q.long("user") ?: return BAD_REQUEST
                if (!directory.guildExists(guild)) return NOT_FOUND
                // Same bar as `/config view`: the requester's live level, never a claim.
                if ((directory.level(guild, actor)?.value ?: -1) < configRequiredLevel("view").value) return FORBIDDEN
                fun named(l: List<Pair<Long, String>>) = l.map { NamedId(it.first, it.second) }
                ok(json.encodeToJsonElement(DirectoryAnswer.serializer(), DirectoryAnswer(named(info.channels(guild)), named(info.roles(guild)))))
            }
            "POST" to "/v1/settings" -> {
                val guild = q.long("guild") ?: return BAD_REQUEST
                val body = req.body ?: return BAD_REQUEST
                val parsed = try {
                    json.decodeFromJsonElement(ApplyRequest.serializer(), body)
                } catch (_: IllegalArgumentException) {
                    return BAD_REQUEST
                }
                if (!directory.guildExists(guild)) return NOT_FOUND
                val level = directory.resolver(guild, parsed.actorUser)
                    ?: return ok(answer(ApplyAnswer(false, mapOf("actor_user" to "err-target-not-member"))))
                val result = registry.apply(guild, level, parsed.changes.map { Change(it.key, it.value) })
                val answer = when (result) {
                    is ApplyResult.Rejected -> ApplyAnswer(false, result.errors)
                    is ApplyResult.Applied -> ApplyAnswer(true, diffs = result.diff.map { Diff(it.key, it.old, it.new) })
                }
                // The change is committed: a slow log channel gets its own, shorter timeout and only costs `logPosted`, never the answer.
                val posted = answer.applied && answer.diffs.isNotEmpty() &&
                    (withTimeoutOrNull(logTimeoutMs) { dashboardLog.post(guild, parsed.actorUser, answer.diffs) } ?: false)
                ok(answer(answer.copy(logPosted = posted)))
            }
            "GET" to "/v1/my-data" -> ok(myData(q.long("user") ?: return BAD_REQUEST))
            else -> NOT_FOUND
        }
    }

    private fun answer(a: ApplyAnswer) = BotProtocol.json.encodeToJsonElement(ApplyAnswer.serializer(), a)

    private fun ok(body: JsonElement) = Response(200, body)

    private fun Map<String, String>.long(k: String): Long? = this[k]?.toLongOrNull()?.takeIf { it > 0 }

    /** The rows `/privacy my-data` shows: the user's own, across every server, from the same repository queries. */
    private fun myData(user: Long): JsonObject {
        val (punTotal, puns) = privacy.myPunishments(user, MY_DATA_LIMIT)
        val myNotes = notes.myNotes(user, MY_DATA_LIMIT)
        val (ticketTotal, tix) = tickets.myTickets(user, MY_DATA_LIMIT)
        fun guild(id: Long) = arrayOf("guild" to JsonPrimitive(id), "guild_name" to (directory.guildName(id)?.let(::JsonPrimitive) ?: JsonNull))
        fun section(total: Long, items: List<JsonObject>, vararg extra: Pair<String, JsonElement>) =
            JsonObject(mapOf("total" to JsonPrimitive(total), "items" to JsonArray(items)) + extra)
        return JsonObject(
            mapOf(
                "punishments" to section(
                    punTotal,
                    puns.map { JsonObject(mapOf(*guild(it.guild), "kind" to JsonPrimitive(it.kind.wire), "reason" to (it.reason?.let(::JsonPrimitive) ?: JsonNull), "created_at" to JsonPrimitive(it.createdAt))) },
                ),
                "notes" to section(
                    myNotes.aboutTotal,
                    myNotes.about.map { JsonObject(mapOf(*guild(it.guild), "text" to JsonPrimitive(it.text), "created_at" to JsonPrimitive(it.createdAt))) },
                    "authored_total" to JsonPrimitive(myNotes.authoredTotal),
                ),
                "tickets" to section(
                    ticketTotal,
                    tix.map {
                        JsonObject(
                            mapOf(
                                *guild(it.guild), "status" to JsonPrimitive(it.status.wire), "opened_at" to JsonPrimitive(it.openedAt),
                                "closed_at" to (it.closedAt?.let(::JsonPrimitive) ?: JsonNull),
                                "close_reason" to (it.closeReason?.let(::JsonPrimitive) ?: JsonNull),
                            ),
                        )
                    },
                ),
            ),
        )
    }
}
