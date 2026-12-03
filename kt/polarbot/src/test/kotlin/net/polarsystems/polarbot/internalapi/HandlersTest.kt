package net.polarsystems.polarbot.internalapi

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.botapi.ApplyAnswer
import net.polarsystems.botapi.BotProtocol
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.PrivacyRepo
import net.polarsystems.polarbot.db.TicketsRepo
import net.polarsystems.polarbot.logging.LogGateway
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.settings.GuildInfo
import net.polarsystems.polarbot.settings.SettingsRegistry
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A bot with a fake Discord: who is in which server at which level, a log channel and what was posted to it. */
internal class Fixture {
    val guild = 100L
    val db = Db.open(Files.createTempDirectory("internal-api").resolve("bot.db"))
    val levels = mutableMapOf((guild to 1L) to Level.USER, (guild to 2L) to Level.MOD, (guild to 3L) to Level.ADMIN)
    var logChannel: Long? = 55L
    /** Thrown by the next log post (an Error, to see the server survive it). */
    var postFails: Throwable? = null
    val posts = mutableListOf<Pair<Long, String?>>()
    val changed = mutableListOf<Set<String>>()

    private val directory = object : Directory {
        override fun level(guild: Long, user: Long) = levels[guild to user]
        override fun guildExists(guild: Long) = guild == this@Fixture.guild
        override fun guilds(user: Long) = if (levels.keys.any { it.second == user }) listOf(GuildSummary(guild, "Test", "abc")) else emptyList()
        override fun guildName(guild: Long) = "Test"
    }
    private val info = object : GuildInfo {
        override fun channelExists(guild: Long, id: Long) = true
        override fun canPost(guild: Long, id: Long) = true
        override fun roleExists(guild: Long, id: Long) = true
        override fun channels(guild: Long) = listOf(10L to "general", 11L to "news")
        override fun roles(guild: Long) = listOf(20L to "Mods")
    }
    val registry = SettingsRegistry(db, info) { _, keys -> changed += keys }
    /** Set to make the log post slow, to test the handler timeout. */
    var postDelayMs = 0L
    private val gateway = LogGateway { channel, _, embeds: List<MessageEmbed> ->
        val text = embeds.joinToString("\n") { e -> (e.title ?: "") + " " + e.fields.joinToString(" ") { it.value.orEmpty() } }
        postFails?.let { throw it }
        if (postDelayMs > 0) kotlinx.coroutines.delay(postDelayMs)
        posts += channel to text
    }
    val handlers = Handlers(
        directory, registry, PrivacyRepo(db), NotesRepo(db), TicketsRepo(db),
        DashboardLog({ logChannel }, gateway, Translator()), info,
    )

    fun value(key: String) = registry.view(guild).first { it.key == key }.value
    fun close() = db.close()
}

class HandlersTest {
    private val f = Fixture()

    @AfterTest
    fun close() = f.close()

    private fun get(path: String, vararg q: Pair<String, Any>) =
        runBlocking { f.handlers.handle(ApiRequest("GET", path, q.associate { it.first to "${it.second}" }, null)) }

    private fun apply(actor: Long, changes: String, extra: JsonObject = JsonObject(emptyMap())): ApplyAnswer {
        val body = buildJsonObject {
            put("actor_user", actor)
            put("changes", BotProtocol.json.parseToJsonElement(changes))
            extra.forEach { (k, v) -> put(k, v) }
        }
        val r = runBlocking { f.handlers.handle(ApiRequest("POST", "/v1/settings", mapOf("guild" to "${f.guild}"), body)) }
        assertEquals(200, r.status)
        return BotProtocol.json.decodeFromJsonElement(ApplyAnswer.serializer(), r.body)
    }

    private val weeklyOff = """[{"key":"config.weekly-report","value":false}]"""

    @Test
    fun unknownPathIs404AndWrongMethodToo() {
        assertEquals(404, get("/v1/nope").status)
        assertEquals(404, runBlocking { f.handlers.handle(ApiRequest("POST", "/v1/level", emptyMap(), null)) }.status)
        assertEquals(400, get("/v1/level", "guild" to f.guild).status)
    }

    @Test
    fun levelComesFromTheBotsOwnView() {
        assertEquals(3, get("/v1/level", "guild" to f.guild, "user" to 3).body.jsonObject["level"]!!.jsonPrimitive.int)
        val stranger = get("/v1/level", "guild" to f.guild, "user" to 9).body.jsonObject
        assertEquals(false, stranger["member"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(get("/v1/guilds", "user" to 9).body.jsonArray.isEmpty())
        assertEquals(1, get("/v1/guilds", "user" to 1).body.jsonArray.size)
    }

    @Test
    fun settingsListsTheRegistry() {
        val list = get("/v1/settings", "guild" to f.guild, "user" to 3).body.jsonArray
        assertTrue(list.any { it.jsonObject["key"]!!.jsonPrimitive.content == "config.weekly-report" })
        assertEquals(404, get("/v1/settings", "guild" to 7, "user" to 3).status)
    }

    @Test
    fun directoryListsChannelsAndRolesAndKnowsOnlyRealServers() {
        val d = get("/v1/directory", "guild" to f.guild, "user" to 3).body.jsonObject
        assertEquals(listOf("general", "news"), d["channels"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        assertEquals("20", d["roles"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(404, get("/v1/directory", "guild" to 7, "user" to 3).status)
        assertEquals(400, get("/v1/directory").status)
    }

    @Test
    fun settingsAndDirectoryNeedAnAdminRequester() {
        for (path in listOf("/v1/settings", "/v1/directory")) {
            assertEquals(400, get(path, "guild" to f.guild).status, "no user")
            assertEquals(403, get(path, "guild" to f.guild, "user" to 1).status, "user")
            assertEquals(403, get(path, "guild" to f.guild, "user" to 2).status, "mod")
            assertEquals(403, get(path, "guild" to f.guild, "user" to 9).status, "not a member")
            assertEquals(200, get(path, "guild" to f.guild, "user" to 3).status, "admin")
        }
    }

    @Test
    fun logPostedSaysWhetherTheLogChannelGotTheMessage() {
        assertTrue(apply(3, weeklyOff).logPosted)
        f.logChannel = null
        assertEquals(false, apply(3, """[{"key":"config.weekly-report","value":true}]""").logPosted)
        assertEquals(false, apply(3, """[{"key":"config.weekly-report","value":true}]""").logPosted) // nothing changed
    }

    @Test
    fun belowLevelActorIsRejectedEvenWhenTheRequestClaimsMore() {
        val claim = buildJsonObject { put("level", 4); put("actor_level", 4); put("actor_level_name", "owner") }
        val a = apply(2, weeklyOff, claim)
        assertEquals(false, a.applied)
        assertEquals(setOf("config.weekly-report"), a.errors.keys)
        assertEquals(JsonPrimitive(true), f.value("config.weekly-report"))
        assertTrue(f.posts.isEmpty())
        assertTrue(f.changed.isEmpty())
    }

    @Test
    fun aNonMemberActorChangesNothing() {
        val a = apply(9, weeklyOff)
        assertEquals(false, a.applied)
        assertEquals(JsonPrimitive(true), f.value("config.weekly-report"))
    }

    @Test
    fun appliedChangePostsOneLogMessagePerDiff() {
        val a = apply(3, """[{"key":"config.weekly-report","value":false},{"key":"config.log-everything","value":true}]""")
        assertTrue(a.applied, a.errors.toString())
        assertEquals(2, a.diffs.size)
        assertEquals(2, f.posts.size)
        assertTrue(f.posts.all { it.first == 55L && it.second!!.contains("<@3>") })
        assertTrue(f.posts[0].second!!.contains("config.weekly-report"))
        assertEquals(listOf(setOf("config.weekly-report", "config.log-everything")), f.changed)
    }

    @Test
    fun noLogChannelNoPostButTheChangeStays() {
        f.logChannel = null
        assertTrue(apply(3, weeklyOff).applied)
        assertTrue(f.posts.isEmpty())
        assertEquals(JsonPrimitive(false), f.value("config.weekly-report"))
    }

    @Test
    fun aRejectedChangePostsNothing() {
        val a = apply(3, """[{"key":"config.log-level","value":11}]""")
        assertEquals(false, a.applied)
        assertTrue(f.posts.isEmpty())
    }

    @Test
    fun myDataHasThePrivacySections() {
        val d = get("/v1/my-data", "user" to 1).body.jsonObject
        assertEquals(setOf("punishments", "notes", "tickets"), d.keys)
        assertEquals(0, d["punishments"]!!.jsonObject["total"]!!.jsonPrimitive.int)
    }

    @Test
    fun logLinesHaveNoNewlinesOrBackticksAndShortValues() {
        val message = "first\nsecond `code` ``` " + "x".repeat(400)
        val body = JsonPrimitive(message).toString()
        assertTrue(apply(3, """[{"key":"welcome.message","value":$body}]""").applied)
        val text = f.posts.single().second!!
        assertTrue('\n' !in text && '\r' !in text && text.count { it == '`' } == 8, text) // only the four code spans of the embed (actor id, setting, before, after)
        assertTrue(text.length < 400, "values are cut: ${text.length}")
        assertTrue(text.contains("first second"), text)
    }
}
