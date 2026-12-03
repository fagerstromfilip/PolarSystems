package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.utils.data.DataObject
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.GuildSettings
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Raw gateway payloads through [routeRaw] into the handler with fakes: what is posted at which level, what is dropped
 * early, and the "before" state of server changes. Payload shapes are Discord's.
 */
class GatewayLogRawTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val bot = 99L
    private val guild = 10L
    private val logChannel = 500L

    private var level = 10
    private var channel: Long? = logChannel
    private val settings = LogSettingsCache({ g -> GuildSettings(g, Locale.EN, channel, level, null) })
    private val messages = MessageCache()
    private val state = GatewayState()
    private val invites = InviteTracker(InviteSource { InviteFetch.Ok(emptyMap()) })
    private val out = CopyOnWriteArrayList<Pair<Long, LogEvent>>()
    private val handler = GatewayLogHandler(settings, messages, invites, state, { g, e -> out += g to e }, scope, { bot }) { 1_792_576_865L }

    @AfterTest
    fun stop() = scope.cancel()

    private fun events() = out.map { it.second }
    private fun warm() = runBlocking { settings.get(guild) }
    private fun raw(type: String, json: String) = routeRaw(handler, type, DataObject.fromJson(json))

    private fun roleJson(name: String, color: Int, position: Int = 1) =
        """{"id":"5","name":"$name","color":$color,"colors":{"primary_color":$color,"secondary_color":null,"tertiary_color":null},
           "hoist":false,"managed":false,"mentionable":false,"permissions":"0","position":$position,"flags":0}"""

    private val reactionJson = """{"channel_id":"20","message_id":"1","guild_id":"10","user_id":"30","emoji":{"name":"👍"},"burst":false}"""

    // ---- level 4 ----

    @Test
    fun auditLogEntriesAreLoggedAtLevel4WithModeratorAndReason() {
        level = 4
        warm()
        raw("GUILD_AUDIT_LOG_ENTRY_CREATE", """{"action_type":22,"guild_id":"10","id":"77","reason":"spam","target_id":"30","user_id":"40","changes":[]}""")
        raw("GUILD_AUDIT_LOG_ENTRY_CREATE", """{"action_type":20,"guild_id":"10","id":"78","target_id":"31","user_id":"40"}""")
        raw("GUILD_AUDIT_LOG_ENTRY_CREATE", """{"action_type":24,"guild_id":"10","id":"79","target_id":"32","user_id":"40","changes":[{"key":"nick","new_value":"x"}]}""")
        assertEquals(listOf<LogEvent>(LogEvent.BanAdd(30, 40, "spam"), LogEvent.NativeKick(31, 40, null)), events())
    }

    @Test
    fun bansAreLoggedOnlyFromTheAuditLogNotFromTheBanEvents() {
        warm()
        raw("GUILD_BAN_ADD", """{"guild_id":"10","user":{"id":"30","username":"x"}}""")
        raw("GUILD_BAN_REMOVE", """{"guild_id":"10","user":{"id":"30","username":"x"}}""")
        assertTrue(events().isEmpty(), "got ${events()}")
        raw("GUILD_AUDIT_LOG_ENTRY_CREATE", """{"action_type":22,"guild_id":"10","id":"77","target_id":"30","user_id":"40"}""")
        assertEquals(1, events().size)
    }

    @Test
    fun theBotsOwnAuditEntriesAndBelowLevel4NothingIsLogged() {
        warm()
        raw("GUILD_AUDIT_LOG_ENTRY_CREATE", """{"action_type":22,"guild_id":"10","id":"77","target_id":"30","user_id":"$bot"}""")
        assertTrue(events().isEmpty(), "the bot's own ban is already logged as a moderation action")
        level = 3
        settings.invalidate(guild)
        warm()
        raw("GUILD_AUDIT_LOG_ENTRY_CREATE", """{"action_type":22,"guild_id":"10","id":"77","target_id":"30","user_id":"40"}""")
        raw("AUTO_MODERATION_ACTION_EXECUTION", """{"guild_id":"10","action":{"type":1},"rule_id":"7","user_id":"30","channel_id":"20","matched_content":"bad"}""")
        assertTrue(events().isEmpty())
    }

    @Test
    fun autoModExecutionIsLoggedAtLevel4() {
        level = 4
        warm()
        raw("AUTO_MODERATION_ACTION_EXECUTION", """{"guild_id":"10","action":{"type":3},"rule_id":"7","user_id":"30","channel_id":"20","matched_content":"bad"}""")
        raw("AUTO_MODERATION_ACTION_EXECUTION", """{"guild_id":"10","action":{"type":1},"rule_id":"8","user_id":"31","matched_content":""}""")
        // In the log channel: dropped.
        raw("AUTO_MODERATION_ACTION_EXECUTION", """{"guild_id":"10","action":{"type":1},"rule_id":"8","user_id":"31","channel_id":"$logChannel"}""")
        assertEquals(
            listOf<LogEvent>(LogEvent.AutoModExecution(30, 20, 7, "Timeout", "bad"), LogEvent.AutoModExecution(31, null, 8, "BlockMessage", null)),
            events(),
        )
    }

    // ---- level 7 ----

    @Test
    fun serverChangesCompareWithTheStateFromGuildCreate() {
        level = 7
        warm()
        raw(
            "GUILD_CREATE",
            """{"id":"10","name":"Old","roles":[${roleJson("staff", 1)}],"channels":[{"id":"20","type":0,"name":"general","topic":"a"}],
               "emojis":[{"id":"1","name":"a"},{"id":"2","name":"b"}],"stickers":[{"id":"9","name":"s"}]}""",
        )
        assertTrue(events().isEmpty(), "GUILD_CREATE is connection state, never logged")
        raw("GUILD_ROLE_UPDATE", """{"guild_id":"10","role":${roleJson("mods", 2)}}""")
        raw("GUILD_ROLE_UPDATE", """{"guild_id":"10","role":${roleJson("mods", 2, position = 4)}}""") // reorder: nothing
        raw("CHANNEL_UPDATE", """{"id":"20","type":0,"guild_id":"10","name":"general","topic":"b"}""")
        raw("GUILD_UPDATE", """{"id":"10","name":"New"}""")
        raw("GUILD_EMOJIS_UPDATE", """{"guild_id":"10","emojis":[{"id":"2","name":"bee"},{"id":"3","name":"c"}]}""")
        raw("GUILD_STICKERS_UPDATE", """{"guild_id":"10","stickers":[]}""")
        raw("WEBHOOKS_UPDATE", """{"guild_id":"10","channel_id":"20"}""")
        fun obj(o: GuildObject, c: ChangeKind, id: Long?, name: String?, detail: String?) = LogEvent.GuildObjectChange(o, c, id, name, detail)
        assertEquals(
            listOf<LogEvent>(
                obj(GuildObject.ROLE, ChangeKind.UPDATE, 5, "mods", "name, color"),
                obj(GuildObject.CHANNEL, ChangeKind.UPDATE, 20, "general", "topic"),
                obj(GuildObject.GUILD, ChangeKind.UPDATE, null, "New", "name: Old"),
                obj(GuildObject.EMOJI, ChangeKind.UPDATE, 2, "bee", "name: b"),
                obj(GuildObject.EMOJI, ChangeKind.CREATE, 3, "c", null),
                obj(GuildObject.EMOJI, ChangeKind.DELETE, 1, "a", null),
                obj(GuildObject.STICKER, ChangeKind.DELETE, 9, "s", null),
                obj(GuildObject.WEBHOOK, ChangeKind.UPDATE, null, null, "in #20"),
            ),
            events(),
        )
    }

    @Test
    fun createAndDeleteOfRolesAndChannels() {
        level = 7
        warm()
        raw("GUILD_ROLE_CREATE", """{"guild_id":"10","role":${roleJson("new", 0)}}""")
        raw("GUILD_ROLE_DELETE", """{"guild_id":"10","role_id":"5"}""")
        raw("GUILD_ROLE_DELETE", """{"guild_id":"10","role_id":"6"}""") // never seen: no name
        raw("CHANNEL_CREATE", """{"id":"21","type":0,"guild_id":"10","name":"made"}""")
        raw("CHANNEL_DELETE", """{"id":"21","type":0,"guild_id":"10","name":"made"}""")
        raw("CHANNEL_CREATE", """{"id":"22","type":1,"name":"dm"}""") // no guild: not ours
        fun obj(o: GuildObject, c: ChangeKind, id: Long, name: String?) = LogEvent.GuildObjectChange(o, c, id, name, null)
        assertEquals(
            listOf<LogEvent>(
                obj(GuildObject.ROLE, ChangeKind.CREATE, 5, "new"),
                obj(GuildObject.ROLE, ChangeKind.DELETE, 5, "new"),
                obj(GuildObject.ROLE, ChangeKind.DELETE, 6, null),
                obj(GuildObject.CHANNEL, ChangeKind.CREATE, 21, "made"),
                obj(GuildObject.CHANNEL, ChangeKind.DELETE, 21, "made"),
            ),
            events(),
        )
        assertNull(state.server.swapChannel(guild, 21, null), "forgotten on delete")
    }

    @Test
    fun belowLevel7NothingIsPostedOrTracked() {
        level = 6
        warm()
        raw("GUILD_CREATE", """{"id":"10","name":"Old","roles":[${roleJson("staff", 1)}]}""")
        raw("GUILD_ROLE_UPDATE", """{"guild_id":"10","role":${roleJson("mods", 2)}}""")
        raw("GUILD_UPDATE", """{"id":"10","name":"New"}""")
        assertTrue(events().isEmpty())
        assertEquals(0, state.server.objectCount, "no state is kept for a guild that does not log server changes")
    }

    // ---- level 9 ----

    @Test
    fun reactionsThreadsAndPinsAreLoggedAtLevel9() {
        level = 9
        warm()
        raw("MESSAGE_REACTION_ADD", reactionJson)
        raw("MESSAGE_REACTION_REMOVE", """{"channel_id":"20","message_id":"1","guild_id":"10","user_id":"30","emoji":{"id":"5","name":"party"}}""")
        raw("MESSAGE_REACTION_ADD", """{"channel_id":"20","message_id":"1","user_id":"30","emoji":{"name":"x"}}""") // a DM: no guild
        raw("MESSAGE_REACTION_ADD", """{"channel_id":"$logChannel","message_id":"1","guild_id":"10","user_id":"30","emoji":{"name":"x"}}""")
        raw("MESSAGE_REACTION_ADD", """{"channel_id":"20","message_id":"1","guild_id":"10","user_id":"$bot","emoji":{"name":"x"}}""")
        raw("THREAD_CREATE", """{"id":"21","guild_id":"10","parent_id":"20","name":"talk","type":11}""")
        raw("THREAD_UPDATE", """{"id":"21","guild_id":"10","parent_id":"20","name":"talk 2","type":11}""")
        raw("THREAD_DELETE", """{"id":"21","guild_id":"10","parent_id":"20","type":11}""")
        raw("CHANNEL_PINS_UPDATE", """{"channel_id":"20","guild_id":"10"}""")
        raw("CHANNEL_PINS_UPDATE", """{"channel_id":"$logChannel","guild_id":"10"}""")
        assertEquals(
            listOf<LogEvent>(
                LogEvent.Reaction(20, 1, 30, "👍", null, true),
                LogEvent.Reaction(20, 1, 30, "party", 5, false),
                LogEvent.ThreadChange(21, 20, ChangeKind.CREATE, "talk"),
                LogEvent.ThreadChange(21, 20, ChangeKind.UPDATE, "talk 2"),
                LogEvent.ThreadChange(21, 20, ChangeKind.DELETE, null),
                LogEvent.PinsUpdate(20),
            ),
            events(),
        )
        assertTrue(events().all { minLevel(it) == 9 })
    }

    @Test
    fun level9EventsAreDroppedAtLevel8() {
        level = 8
        warm()
        raw("MESSAGE_REACTION_ADD", reactionJson)
        raw("THREAD_CREATE", """{"id":"21","guild_id":"10","parent_id":"20","name":"talk","type":11}""")
        raw("CHANNEL_PINS_UPDATE", """{"channel_id":"20","guild_id":"10"}""")
        assertTrue(events().isEmpty())
    }

    // ---- level 10 ----

    @Test
    fun everyMessagePresenceTypingInteractionAndOtherEventIsLoggedAtLevel10() {
        level = 10
        warm()
        handler.onMessageCreate(CachedMessage(1, 20, guild, 30, "hi", listOf("a.png")), listOf("https://cdn.discordapp.com/a.png"))
        raw("PRESENCE_UPDATE", """{"guild_id":"10","status":"dnd","user":{"id":"30"},"client_status":{},"activities":[{"type":4,"name":"Custom Status","state":"busy"}]}""")
        raw("PRESENCE_UPDATE", """{"guild_id":"10","status":"online","user":{"id":"31"},"activities":[{"type":0,"name":"Chess"}]}""")
        raw("PRESENCE_UPDATE", """{"guild_id":"10","status":"offline","user":{"id":"32"},"activities":[]}""")
        raw("TYPING_START", """{"channel_id":"20","guild_id":"10","user_id":"30","timestamp":1}""")
        raw("INTERACTION_CREATE", """{"type":2,"guild_id":"10","channel_id":"20","member":{"user":{"id":"30"}},"data":{"name":"ban","id":"1"}}""")
        raw("INTERACTION_CREATE", """{"type":3,"guild_id":"10","channel":{"id":"21"},"member":{"user":{"id":"30"}},"data":{"custom_id":"scan:no:123:to:99"}}""")
        raw("INTERACTION_CREATE", """{"type":1,"guild_id":"10"}""") // a ping: no data
        raw("GUILD_INTEGRATIONS_UPDATE", """{"guild_id":"10"}""")
        raw("MESSAGE_REACTION_REMOVE_ALL", """{"channel_id":"20","message_id":"1","guild_id":"10"}""")
        raw("MESSAGE_REACTION_REMOVE_EMOJI", """{"channel_id":"$logChannel","message_id":"1","guild_id":"10","emoji":{"name":"x"}}""")
        raw("VOICE_SERVER_UPDATE", """{"guild_id":"10","token":"secret","endpoint":"e"}""")
        assertEquals(
            listOf<LogEvent>(
                LogEvent.MessageCreate(20, 1, 30, "hi", listOf("https://cdn.discordapp.com/a.png")),
                LogEvent.Presence(30, "dnd", "busy"),
                LogEvent.Presence(31, "online", "Chess"),
                LogEvent.Presence(32, "offline", null),
                LogEvent.Typing(20, 30),
                LogEvent.Interaction(30, 20, "/ban"),
                LogEvent.Interaction(30, 21, "scan"),
                LogEvent.Gateway("GUILD_INTEGRATIONS_UPDATE"),
                LogEvent.Gateway("MESSAGE_REACTION_REMOVE_ALL"),
                LogEvent.Gateway("VOICE_SERVER_UPDATE"),
            ),
            events(),
        )
        assertTrue(events().all { minLevel(it) == 10 })
    }

    @Test
    fun level10EventsAreDroppedAtLevel9AndWhenNoLogChannelIsSet() {
        level = 9
        warm()
        handler.onMessageCreate(CachedMessage(1, 20, guild, 30, "hi", emptyList()))
        raw("PRESENCE_UPDATE", """{"guild_id":"10","status":"dnd","user":{"id":"30"}}""")
        raw("TYPING_START", """{"channel_id":"20","guild_id":"10","user_id":"30"}""")
        raw("GUILD_INTEGRATIONS_UPDATE", """{"guild_id":"10"}""")
        assertTrue(events().isEmpty())
        level = 10
        channel = null
        settings.invalidate(guild)
        warm()
        handler.onMessageCreate(CachedMessage(2, 20, guild, 30, "hi", emptyList()))
        raw("TYPING_START", """{"channel_id":"20","guild_id":"10","user_id":"30"}""")
        assertTrue(events().isEmpty())
    }

    @Test
    fun theBotsAndTheLogChannelsOwnMessagesAreNeverLoggedAtLevel10() {
        warm()
        handler.onMessageCreate(CachedMessage(1, 20, guild, bot, "log post", emptyList()))
        handler.onMessageCreate(CachedMessage(2, logChannel, guild, 30, "in the log channel", emptyList()))
        raw("TYPING_START", """{"channel_id":"$logChannel","guild_id":"10","user_id":"30"}""")
        raw("TYPING_START", """{"channel_id":"20","guild_id":"10","user_id":"$bot"}""")
        raw("PRESENCE_UPDATE", """{"guild_id":"10","status":"online","user":{"id":"$bot"}}""")
        assertTrue(events().isEmpty(), "got ${events()}")
    }

    @Test
    fun embedOnlyMessagesOfOtherBotsAreSkippedAtLevel10ButTextAndHumansAreKept() {
        warm()
        val otherBot = 77L
        handler.onMessageCreate(CachedMessage(1, 20, guild, otherBot, "", emptyList(), automated = true))
        handler.onMessageUpdate(MessageUpdateInput(guild, 20, 1, otherBot, "", 1_792_576_860L, emptyList(), automated = true))
        assertTrue(events().isEmpty(), "got ${events()}")
        handler.onMessageCreate(CachedMessage(2, 20, guild, otherBot, "deploy done", emptyList(), automated = true))
        handler.onMessageCreate(CachedMessage(3, 20, guild, 30, "", emptyList()))
        assertEquals(
            listOf<LogEvent>(LogEvent.MessageCreate(20, 2, otherBot, "deploy done", emptyList()), LogEvent.MessageCreate(20, 3, 30, "", emptyList())),
            events(),
        )
    }

    @Test
    fun aBotMessageCreatedThenUpdatedProducesNoEvents() {
        warm()
        handler.onMessageCreate(CachedMessage(1, 20, guild, bot, "first", emptyList()))
        handler.onMessageUpdate(MessageUpdateInput(guild, 20, 1, bot, "second", 1_792_576_860L, emptyList()))
        assertTrue(events().isEmpty(), "got ${events()}")
    }

    @Test
    fun unknownTypesAndMalformedPayloadsAreIgnored() {
        warm()
        raw("SOMETHING_NEW", """{"guild_id":"10"}""")
        raw("TYPING_START", """{"guild_id":"10"}""")
        raw("GUILD_ROLE_UPDATE", """{"guild_id":"10"}""")
        raw("PRESENCE_UPDATE", """{"guild_id":"10","status":"weird","user":{"id":"30"}}""")
        raw("MESSAGE_REACTION_ADD", """{"channel_id":"20","message_id":"1","guild_id":"10","user_id":"30","emoji":{}}""")
        assertTrue(events().isEmpty(), "got ${events()}")
    }

    @Test
    fun settingsNotCachedYetAreReadThenTheEventIsKept() {
        // No warm(): the first event of a guild takes the slower path through the coroutine and is not lost.
        raw("MESSAGE_REACTION_ADD", reactionJson)
        raw("TYPING_START", """{"channel_id":"20","guild_id":"10","user_id":"30"}""")
        assertEquals(2, events().size)
    }

    @Test
    fun leavingAGuildForgetsItsServerState() {
        warm()
        raw("GUILD_CREATE", """{"id":"10","name":"G","roles":[${roleJson("staff", 1)}]}""")
        assertTrue(state.server.objectCount > 0)
        handler.onGuildLeave(guild)
        assertEquals(0, state.server.objectCount)
    }
}
