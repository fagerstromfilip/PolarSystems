package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.utils.data.DataObject
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.effectiveLogLevel
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Log everything (`/config log-everything`, 0.5.0): level, extras, formatting limits, no loop, no pings. */
class LogEverythingTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val bot = 99L
    private val guild = 10L
    private val logChannel = 500L

    private var everything = true
    private var level = 0
    private var channel: Long? = logChannel
    private val settings = LogSettingsCache({ g -> GuildSettings(g, Locale.EN, channel, level, null, true, everything) })
    private val messages = MessageCache()
    private val out = CopyOnWriteArrayList<Pair<Long, LogEvent>>()
    private val handler = GatewayLogHandler(
        settings, messages, InviteTracker(InviteSource { InviteFetch.Ok(emptyMap()) }), GatewayState(),
        { g, e -> out += g to e }, scope, { bot },
    ) { 1_792_576_865L }

    @AfterTest
    fun stop() = scope.cancel()

    private fun events() = out.map { it.second }
    private fun warm() = runBlocking { settings.get(guild) }
    private fun msg(id: Long, content: String, channel: Long = 20, author: Long = 30) = CachedMessage(id, channel, guild, author, content, emptyList())
    private fun raw(type: String, json: String) = routeRaw(handler, type, DataObject.fromJson(json))

    // ---- level and settings ----

    @Test
    fun effectiveLevelIs10WhenOnWhateverIsStoredAndNeedsALogChannel() {
        assertEquals(10, LogTarget(0, 5, true).effectiveLevel)
        assertEquals(10, LogTarget(3, 5, true).effectiveLevel)
        assertEquals(3, LogTarget(3, 5, false).effectiveLevel)
        assertEquals(0, LogTarget(3, null, true).effectiveLevel)
        assertFalse(LogTarget(3, null, true).everythingActive)
        assertEquals(10, GuildSettings(1, Locale.EN, 5, 0, null, true, true).effectiveLogLevel)
        assertEquals(0, GuildSettings(1, Locale.EN, 5, 0, null, true, false).effectiveLogLevel)
    }

    @Test
    fun togglingTakesEffectAfterInvalidation() {
        assertTrue(warm().everythingActive)
        everything = false
        assertTrue(settings.peek(guild)!!.everythingActive) // cached until invalidated
        settings.invalidate(guild)
        assertFalse(warm().everythingActive)
        assertEquals(0, settings.peek(guild)!!.effectiveLevel) // stored level 0, mode off
        everything = true
        settings.invalidate(guild)
        assertEquals(10, warm().effectiveLevel)
    }

    // ---- handler ----

    @Test
    fun messagesAreCachedAndLoggedInFullEvenAtStoredLevel0() {
        warm()
        val extras = MessageExtras(listOf(AttachmentInfo("a.png", 2048, "https://cdn.discordapp.com/attachments/1/2/a.png")), listOf("T"), listOf("wave"), "Q?", listOf("a", "b"))
        handler.onMessageCreate(msg(1, "hello"), emptyList(), extras)
        assertEquals(listOf<LogEvent>(LogEvent.FullMessage(false, 20, 1, 30, "hello", null, extras)), events())
        assertEquals("hello", messages.get(1)?.content) // cache enabled by effective level 10
        handler.onMessageUpdate(MessageUpdateInput(guild, 20, 1, 30, "hello world", 1_792_576_860L, emptyList(), extras))
        assertEquals(LogEvent.FullMessage(true, 20, 1, 30, "hello world", "hello", extras), events().last())
    }

    @Test
    fun withoutTheModeTheOldEventsAreUsed() {
        everything = false
        level = 10
        warm()
        handler.onMessageCreate(msg(1, "hello"), listOf("https://x/y"))
        handler.onMessageUpdate(MessageUpdateInput(guild, 20, 1, 30, "bye", 1_792_576_860L, emptyList()))
        assertEquals(listOf<LogEvent>(LogEvent.MessageCreate(20, 1, 30, "hello", listOf("https://x/y")), LogEvent.MessageEdit(20, 1, 30, "hello", "bye")), events())
        handler.onMessageCreate(msg(2, "mine", author = bot))
        assertEquals(2, events().size)
    }

    @Test
    fun theBotsOwnMessagesAndActionsAreLoggedAsOwnButNotInTheLogChannel() {
        warm()
        handler.onMessageCreate(msg(1, "bot says hi", author = bot))
        handler.onMessageCreate(msg(2, "log post", channel = logChannel, author = bot))
        handler.onMessageUpdate(MessageUpdateInput(guild, 20, 1, bot, "edited", 1_792_576_860L, emptyList()))
        handler.onReaction(guild, 20, 5, bot, "👍", null, true)
        handler.onMessageDelete(guild, 20, 1)
        val ev = events()
        assertTrue(ev.all { it is LogEvent.Own }, "$ev")
        assertEquals(4, ev.size)
        assertEquals("bot says hi", ((ev[0] as LogEvent.Own).inner as LogEvent.FullMessage).content)
        assertTrue(ev.none { it.channelId == logChannel })
    }

    @Test
    fun theBotsOwnDoingsStayDroppedWhenTheModeIsOff() {
        everything = false
        level = 10
        warm()
        handler.onMessageCreate(msg(1, "bot", author = bot))
        handler.onReaction(guild, 20, 5, bot, "👍", null, true)
        handler.onMessageUpdate(MessageUpdateInput(guild, 20, 1, bot, "edited", 1_792_576_860L, emptyList()))
        assertEquals(emptyList(), events())
        assertEquals("", messages.get(1)?.content) // cached without text, as before
    }

    @Test
    fun theBotsOwnDoingsWithUncachedSettingsAreDecidedAfterTheLookup() {
        handler.onMessageCreate(msg(1, "bot", author = bot)) // settings not cached: looked up first
        assertEquals(1, events().size)
        assertTrue(events().single() is LogEvent.Own)
    }

    // ---- raw events ----

    @Test
    fun everyUnmappedRawEventBecomesNameChannelAndIdsOnly() {
        warm()
        raw("GUILD_SOUNDBOARD_SOUND_CREATE", """{"guild_id":"10","sound_id":"77","name":"secret words","user":{"id":"5","username":"hidden"},"channel_id":"20","volume":1.0}""")
        raw("STAGE_INSTANCE_CREATE", """{"id":"1","guild_id":"10","channel_id":"21","topic":"private topic"}""")
        raw("MESSAGE_CREATE", """{"id":"1","guild_id":"10","channel_id":"21","content":"x"}""") // mapped elsewhere
        raw("GUILD_BAN_ADD", """{"guild_id":"10","user":{"id":"5"}}""")
        raw("PRESENCE_UPDATE", """{"guild_id":"10","user":{"id":"5"},"status":"online","activities":[]}""")
        assertEquals(
            listOf<LogEvent>(
                LogEvent.EverythingGateway("GUILD_SOUNDBOARD_SOUND_CREATE", 20, listOf("channel_id" to 20L, "guild_id" to 10L, "sound_id" to 77L)),
                LogEvent.EverythingGateway("STAGE_INSTANCE_CREATE", 21, listOf("channel_id" to 21L, "guild_id" to 10L, "id" to 1L)),
                LogEvent.Presence(5, "online", null),
            ),
            events(),
        )
        val embed = toEmbed(events()[0])
        assertTrue(texts(embed).none { "secret" in it || "hidden" in it })
    }

    @Test
    fun withoutTheModeOnlyTheKnownOtherEventsAreLoggedAtLevel10() {
        everything = false
        level = 10
        warm()
        raw("GUILD_SOUNDBOARD_SOUND_CREATE", """{"guild_id":"10","sound_id":"77"}""")
        raw("STAGE_INSTANCE_CREATE", """{"id":"1","guild_id":"10","channel_id":"21"}""")
        assertEquals(listOf<LogEvent>(LogEvent.Gateway("STAGE_INSTANCE_CREATE")), events())
        // Settings not cached yet: the same result after the lookup.
        out.clear()
        settings.invalidate(guild)
        raw("GUILD_SOUNDBOARD_SOUND_CREATE", """{"guild_id":"10","sound_id":"77"}""")
        raw("STAGE_INSTANCE_CREATE", """{"id":"1","guild_id":"10","channel_id":"21"}""")
        assertEquals(listOf<LogEvent>(LogEvent.Gateway("STAGE_INSTANCE_CREATE")), events())
    }

    @Test
    fun rawIdsTakeOnlyWellFormedIdFields() {
        val ids = rawIds(DataObject.fromJson("""{"id":"1","x_id":"abc","guild_id":"2","Bad_id":"3","user_id":4,"name":"n","topic_id":null}"""))
        assertEquals(listOf("guild_id" to 2L, "id" to 1L, "user_id" to 4L), ids)
        assertTrue(rawIds(DataObject.fromJson("{" + (1..20).joinToString(",") { "\"k${'a' + it}_id\":\"$it\"" } + "}")).size <= RAW_IDS_MAX)
    }

    // ---- format ----

    private val hostile = "@everyone <@1> <@&2> <#3> ``` \\`\\`\\` https://evil.example/x"

    @Test
    fun hostileTextStaysInCodeAndNeverPings() {
        val extras = MessageExtras(listOf(AttachmentInfo(hostile, 5, "https://cdn.discordapp.com/a/b/c.png?x=@everyone")), listOf(hostile), listOf(hostile), hostile, listOf(hostile))
        for (e in listOf(LogEvent.FullMessage(true, 20, 1, 30, hostile, hostile, extras), LogEvent.Own(LogEvent.FullMessage(false, 20, 1, 99, hostile, null, extras)))) {
            for (embed in toEmbeds(e)) {
                // The hostile text only appears inside a fenced block or an inline code span.
                for (t in listOf(embed.description.orEmpty()) + embed.fields.map { it.value.orEmpty() }) {
                    if ("@everyone" in t || "<@1>" in t) {
                        val outside = t.replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("`[^`]*`"), "")
                        assertFalse("@everyone" in outside || "<@1>" in outside || "<@&2>" in outside, t)
                    }
                }
                // No backtick of the text can close the block: the fence is the only run of three.
                assertTrue(Regex("```").findAll(embed.description.orEmpty()).count() <= 2)
            }
        }
        // The CDN url is plain inline code, not a bare link.
        val details = toEmbeds(LogEvent.FullMessage(false, 20, 1, 30, "x", null, extras)).last()
        val att = details.fields.first().value.orEmpty()
        assertTrue(att.lines().any { it.startsWith("`https://cdn.discordapp.com/") && it.endsWith("`") }, att)
    }

    @Test
    fun aLongMessageIsSplitButNeverIntoMoreThanFourEmbeds() {
        val extras = MessageExtras((1..30).map { AttachmentInfo("file$it.bin", it * 1000L, "https://cdn.discordapp.com/attachments/1/$it/file$it.bin") }, List(40) { "t$it" }, List(10) { "s$it" }, "Q", List(10) { "o$it" })
        val short = toEmbeds(LogEvent.FullMessage(false, 20, 1, 30, "x".repeat(2900), null, MessageExtras()))
        assertEquals(2, short.size) // 2900 chars = two chunks, no details embed
        val long = toEmbeds(LogEvent.FullMessage(true, 20, 1, 30, "ü".repeat(200_000), "b".repeat(5000), extras))
        assertEquals(FULL_MESSAGE_MAX_EMBEDS, long.size)
        assertTrue(long[FULL_MESSAGE_TEXT_EMBEDS - 1].description.orEmpty().endsWith(logT("log-truncated")))
        assertTrue(long.none { "truncated" in it.description.orEmpty() && it !== long[FULL_MESSAGE_TEXT_EMBEDS - 1] })
        for (e in long) {
            assertTrue(embedChars(e) <= EVENT_EMBED_MAX, "${embedChars(e)}")
            assertFalse(e.title.orEmpty().startsWith("log-"))
        }
        for (m in sendableMessages(pack(long))) {
            net.dv8tion.jda.api.utils.messages.MessageCreateBuilder().setEmbeds(m).build()
        }
        // The short one is complete, in order, nothing cut.
        assertEquals("x".repeat(2900), short.joinToString("") { it.description!!.removePrefix("```\n").removeSuffix("\n```") })
        // An empty message (attachment only) still has a head and the details.
        assertEquals(2, toEmbeds(LogEvent.FullMessage(false, 20, 1, 30, "", null, extras)).size)
        assertEquals(1, toEmbeds(LogEvent.FullMessage(false, 20, 1, 30, "", null, MessageExtras())).size)
    }
}
