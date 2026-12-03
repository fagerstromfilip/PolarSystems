package net.polarsystems.polarbot.logging

import net.dv8tion.jda.api.utils.data.DataObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the level 4, 7, 9 and 10 tests of Rust `gateway_log.rs` (and the hint test), on the pure mapping functions. */
class GatewayLogServerTest {
    private fun d(json: String) = DataObject.fromJson(json)

    private fun levels(events: List<LogEvent>) = events.map(::minLevel)

    private fun audit(kind: Int, changes: String): AuditEntryInput =
        parseAudit(
            d("""{"action_type":$kind,"changes":$changes,"guild_id":"10","id":"77","reason":"spam","target_id":"30","user_id":"40"}"""),
        )!!.second

    @Test
    fun auditLogModerationMapsToLevel4() {
        val ban = auditEvent(audit(22, "[]"))
        assertEquals(LogEvent.BanAdd(30, 40, "spam"), ban)
        assertTrue(auditEvent(audit(20, "[]")) is LogEvent.NativeKick)
        assertTrue(auditEvent(audit(23, "[]")) is LogEvent.BanRemove)
        val timeout = auditEvent(audit(24, """[{"key":"communication_disabled_until","new_value":"2026-10-21T11:00:00.000000+00:00"}]"""))
        assertEquals(LogEvent.NativeTimeout(30, 40, 1_792_580_400L, "spam"), timeout)
        assertEquals(listOf(4), levels(listOf(timeout!!)))
        // A member update without a timeout change (a nickname) is not moderation.
        assertNull(auditEvent(audit(24, """[{"key":"nick","new_value":"x"}]""")))
        // The timeout removed: no new value.
        assertEquals(
            LogEvent.NativeTimeout(30, 40, null, "spam"),
            auditEvent(audit(24, """[{"key":"communication_disabled_until","old_value":"2026-10-21T11:00:00.000000+00:00"}]""")),
        )
        // Other audit actions are not logged; an entry without a target is not either.
        assertNull(auditEvent(audit(72, "[]")))
        assertNull(auditEvent(AuditEntryInput(22, null, 40, null, null)))
        // The bot's own moderation is attributed to the bot, so the dispatcher drops it.
        assertEquals(40L, ban!!.actorId)
    }

    @Test
    fun autoModExecutionKeepsTheActionAndOnlyNonEmptyContent() {
        assertEquals(LogEvent.AutoModExecution(30, 20, 7, "BlockMessage", "bad"), autoModExecution(30, 20, 7, 1, "bad"))
        assertEquals(LogEvent.AutoModExecution(30, null, 7, "Timeout", null), autoModExecution(30, null, 7, 3, ""))
        assertEquals("Unknown(9)", autoModActionName(9))
        assertEquals("SendAlertMessage", autoModActionName(2))
        assertEquals(4, minLevel(autoModExecution(30, null, 7, 4, null)))
    }

    private fun role(name: String, color: Int, position: Int) = parseRoleState(
        d(
            """{"id":"5","name":"$name","color":$color,"hoist":false,"managed":false,
               "colors":{"primary_color":$color,"secondary_color":null,"tertiary_color":null},
               "mentionable":false,"permissions":"0","position":$position,"flags":0}""",
        ),
    )

    @Test
    fun roleChangesMapToLevel7AndSkipReorders() {
        val events = roleUpdate(5, role("mods", 2, 1), role("staff", 1, 1))
        assertEquals(
            listOf<LogEvent>(LogEvent.GuildObjectChange(GuildObject.ROLE, ChangeKind.UPDATE, 5, "mods", "name, color")),
            events,
        )
        assertEquals(listOf(7), levels(events))
        // Only the position moved.
        assertTrue(roleUpdate(5, role("mods", 2, 3), role("mods", 2, 1)).isEmpty())
        assertEquals(
            LogEvent.GuildObjectChange(GuildObject.ROLE, ChangeKind.DELETE, 5, "gone", null),
            roleDelete(5, role("gone", 0, 1)),
        )
        // Without a snapshot: a generic update, a delete without a name.
        assertEquals(LogEvent.GuildObjectChange(GuildObject.ROLE, ChangeKind.UPDATE, 5, "mods", null), roleUpdate(5, role("mods", 2, 1), null).single())
        assertEquals(LogEvent.GuildObjectChange(GuildObject.ROLE, ChangeKind.DELETE, 5, null, null), roleDelete(5, null))
        assertEquals(LogEvent.GuildObjectChange(GuildObject.ROLE, ChangeKind.CREATE, 5, "new", null), roleCreate(5, role("new", 0, 1)))
    }

    private fun channel(json: String) = parseChannelState(d(json))

    @Test
    fun channelChangesNameTheChangedFieldsAndSkipReorders() {
        val base = """"id":"20","type":0,"guild_id":"10""""
        val old = channel("""{$base,"name":"general","topic":"a","nsfw":false,"rate_limit_per_user":0,"position":1,
            "permission_overwrites":[{"id":"1","type":0,"allow":"0","deny":"1024"}],"parent_id":"5"}""")
        val now = channel("""{$base,"name":"main","topic":"b","nsfw":true,"rate_limit_per_user":10,"position":9,
            "permission_overwrites":[{"id":"1","type":0,"allow":"0","deny":"2048"}],"parent_id":"6","bitrate":64000,"user_limit":5}""")
        assertEquals(listOf("name", "topic", "nsfw", "slowmode", "permissions", "category", "voice settings"), channelDiff(old, now))
        val update = channelUpdate(20, now, old).single() as LogEvent.GuildObjectChange
        assertEquals("name, topic, nsfw, slowmode, permissions, category, voice settings", update.detail)
        assertEquals("main", update.name)
        // Position only.
        val moved = channel("""{$base,"name":"general","topic":"a","nsfw":false,"rate_limit_per_user":0,"position":7,
            "permission_overwrites":[{"id":"1","type":0,"allow":"0","deny":"1024"}],"parent_id":"5"}""")
        assertTrue(channelUpdate(20, moved, old).isEmpty())
        assertEquals(LogEvent.GuildObjectChange(GuildObject.CHANNEL, ChangeKind.CREATE, 20, "main", null), channelCreate(20, now))
        assertEquals(LogEvent.GuildObjectChange(GuildObject.CHANNEL, ChangeKind.DELETE, 20, "main", null), channelDelete(20, now))
        assertEquals(null, (channelUpdate(20, now, null).single() as LogEvent.GuildObjectChange).detail)
    }

    @Test
    fun guildUpdateNamesTheOldNameOnlyWhenItChanged() {
        assertEquals(LogEvent.GuildObjectChange(GuildObject.GUILD, ChangeKind.UPDATE, null, "New", "name: Old"), guildUpdate("New", "Old"))
        assertEquals(LogEvent.GuildObjectChange(GuildObject.GUILD, ChangeKind.UPDATE, null, "Same", null), guildUpdate("Same", "Same"))
        assertEquals(LogEvent.GuildObjectChange(GuildObject.GUILD, ChangeKind.UPDATE, null, "Any", null), guildUpdate("Any", null))
    }

    @Test
    fun emojiDiffReportsCreateRenameDelete() {
        val old = linkedMapOf(1L to "a", 2L to "b")
        val now = listOf(2L to "bee", 3L to "c")
        val events = itemsDiff(GuildObject.EMOJI, old, now)
        assertEquals(
            listOf(
                Triple(ChangeKind.UPDATE, 2L, "name: b"),
                Triple(ChangeKind.CREATE, 3L, null),
                Triple(ChangeKind.DELETE, 1L, null),
            ),
            events.map { e ->
                val c = e as LogEvent.GuildObjectChange
                Triple(c.change, c.id!!, c.detail)
            },
        )
        assertEquals(listOf(7, 7, 7), levels(events))
        // No remembered list (or an empty one): one generic update.
        val generic = LogEvent.GuildObjectChange(GuildObject.STICKER, ChangeKind.UPDATE, null, null, null)
        assertEquals(listOf<LogEvent>(generic), itemsDiff(GuildObject.STICKER, null, now))
        assertEquals(listOf<LogEvent>(generic), itemsDiff(GuildObject.STICKER, emptyMap(), now))
    }

    @Test
    fun webhooksUpdateNamesTheChannel() {
        assertEquals(LogEvent.GuildObjectChange(GuildObject.WEBHOOK, ChangeKind.UPDATE, null, null, "in #20"), webhooksUpdate(20))
    }

    @Test
    fun reactionsThreadsPinsMapToLevel9() {
        assertEquals("👍", emojiLabel(null, "👍"))
        assertEquals("party", emojiLabel(5, "party"))
        assertEquals("5", emojiLabel(5, null), "a nameless custom emoji is shown by its id")
        assertNull(emojiLabel(null, null))
        val r = reaction(20, 1, 30, "👍", null, true)
        val thread = threadChange(21, 20, ChangeKind.DELETE, null)
        assertEquals(listOf(9, 9, 9), levels(listOf(r, thread, LogEvent.PinsUpdate(20))))
    }

    @Test
    fun messagesPresenceTypingAndOtherEventsMapToLevel10() {
        val m = CachedMessage(1, 20, 10, 30, "hi", listOf("a.png"))
        val create = messageCreate(m, listOf("https://cdn.discordapp.com/a.png"))
        assertEquals(LogEvent.MessageCreate(20, 1, 30, "hi", listOf("https://cdn.discordapp.com/a.png")), create)
        val other = gatewayEvent("GUILD_INTEGRATIONS_UPDATE")
        assertEquals(LogEvent.Gateway("GUILD_INTEGRATIONS_UPDATE"), other)
        val events = listOf(create, presence(30, "dnd", "busy"), LogEvent.Typing(20, 30), LogEvent.Interaction(30, 20, "/ban"), other)
        assertTrue(levels(events).all { it == 10 }, "$events")
    }

    @Test
    fun hintLevelsMatchTheTableAndSkipUnloggedKinds() {
        // The raw hint must never be above the level of an event it can produce.
        assertEquals(GatewayHint.MODERATION, rawHint("GUILD_AUDIT_LOG_ENTRY_CREATE"))
        assertEquals(GatewayHint.MODERATION, rawHint("AUTO_MODERATION_ACTION_EXECUTION"))
        assertEquals(GatewayHint.MEMBER_UPDATE, rawHint("VOICE_STATE_UPDATE"))
        assertEquals(GatewayHint.ACTIVITY, rawHint("CHANNEL_PINS_UPDATE"))
        assertEquals(GatewayHint.EVERYTHING, rawHint("MESSAGE_CREATE"))
        assertEquals(GatewayHint.SERVER_CHANGE, rawHint("WEBHOOKS_UPDATE"))
        for (kind in OTHER_GATEWAY_EVENTS) assertEquals(GatewayHint.EVERYTHING, rawHint(kind), kind)
        // Connection state, bans (the audit log has them), member chunks and unknown types are never logged.
        for (kind in listOf("GUILD_CREATE", "GUILD_DELETE", "GUILD_BAN_ADD", "GUILD_BAN_REMOVE", "GUILD_MEMBERS_CHUNK", "READY", "RESUMED", "SOMETHING_NEW")) {
            assertNull(rawHint(kind), kind)
        }
    }

    @Test
    fun interactionLogsNameNeverState() {
        assertEquals("scan", customIdPrefix("scan:no:123:to:99"))
        assertEquals("", customIdPrefix(""))
        assertEquals("plain", customIdPrefix("plain"))
    }

    @Test
    fun serverStateRemembersAndIsBounded() {
        val s = ServerState(maxObjects = 10)
        val r = role("a", 1, 1)
        assertNull(s.swapRole(1, 5, r))
        assertEquals(r, s.swapRole(1, 5, role("b", 1, 1)))
        assertEquals(role("b", 1, 1), s.swapRole(1, 5, null))
        assertEquals(0, s.objectCount)
        assertNull(s.swapEmojis(1, listOf(1L to "x")))
        assertEquals(mapOf(1L to "x"), s.swapEmojis(1, listOf(2L to "y")))
        // Seeding replaces; the bound drops whole guilds, least recently used first, never the one just touched.
        s.seed(2, ServerSeed("g2", mapOf(1L to r, 2L to r, 3L to r), emptyMap(), emptyList(), emptyList()))
        s.seed(3, ServerSeed("g3", mapOf(1L to r, 2L to r, 3L to r), emptyMap(), emptyList(), emptyList()))
        s.seed(4, ServerSeed("g4", mapOf(1L to r, 2L to r, 3L to r, 4L to r, 5L to r), emptyMap(), emptyList(), emptyList()))
        assertTrue(s.objectCount <= 10, "${s.objectCount}")
        assertEquals("g4", s.swapName(4, "g4b"))
        assertNull(s.swapName(1, "x"), "guild 1 was evicted")
        s.removeGuild(4)
        assertNull(s.swapName(4, "again"))
    }

    @Test
    fun rawPayloadsAreParsedAndMalformedOnesIgnored() {
        assertNull(parseAudit(d("""{"action_type":22}""")))
        assertEquals(10L, parseAudit(d("""{"action_type":22,"guild_id":"10","target_id":"30","user_id":"40"}"""))!!.first)
        val seed = parseServerSeed(
            d(
                """{"id":"10","name":"Guild","roles":[{"id":"5","name":"r","permissions":"8"}],
                   "channels":[{"id":"20","name":"c","type":0}],"emojis":[{"id":"1","name":"e"}],"stickers":[{"id":"2","name":"s"}]}""",
            ),
        )
        assertEquals("Guild", seed.name)
        assertEquals(listOf(5L), seed.roles.keys.toList())
        assertEquals("8", seed.roles[5L]!!.permissions)
        assertEquals(listOf(20L), seed.channels.keys.toList())
        assertEquals(listOf(1L to "e"), seed.emojis)
        assertEquals(listOf(2L to "s"), seed.stickers)
    }
}
