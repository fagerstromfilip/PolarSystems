package net.polarsystems.polarbot.logging

import net.dv8tion.jda.api.utils.data.DataObject
import net.polarsystems.polarbot.scanner.RECENT_EDIT_SECS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the level 5, 6 and 8 tests of Rust `gateway_log.rs`, on the pure mapping functions. */
class GatewayLogTest {
    private fun update(content: String, editedAt: Long?) = MessageUpdateInput(10, 20, 1, 30, content, editedAt, listOf("a.png"))

    private fun cached(content: String) = CachedMessage(1, 20, 10, 30, content, listOf("a.png"))

    private fun levels(events: List<LogEvent>) = events.map(::minLevel)

    @Test
    fun onlyTextChangesAreEdits() {
        val editedAt = 1_792_576_860L // 2026-10-21T10:01:00Z
        val edited = update("new text", editedAt)
        val unfurl = update("same", null)
        // Cached: the text must differ.
        assertEquals(1, messageEdit(edited, cached("old text"), editedAt + 5).size)
        assertTrue(messageEdit(edited, cached("new text"), editedAt + 5).isEmpty())
        // Never edited (a link preview, a pin): not an edit, cached or not.
        assertTrue(messageEdit(unfurl, cached("other"), editedAt).isEmpty())
        assertTrue(messageEdit(unfurl, null, editedAt).isEmpty())
        // Not cached: only a recent edit timestamp counts (an unfurl of an old edit keeps it).
        assertEquals(1, messageEdit(edited, null, editedAt + RECENT_EDIT_SECS).size)
        assertTrue(messageEdit(edited, null, editedAt + RECENT_EDIT_SECS + 1).isEmpty())
    }

    @Test
    fun membersAndInvitesMapToLevel5() {
        assertEquals(
            LogEvent.MemberJoin(175_928_847_299_117_063, 1_462_015_105),
            memberJoin(175_928_847_299_117_063),
        )
        assertEquals(listOf(5), levels(listOf(memberLeave(30))))
        assertEquals(listOf(5), levels(listOf(inviteDelete("abc", 20))))
        val create = inviteCreate("abc", 20, 30, 5, 0)
        assertEquals(LogEvent.InviteCreate("abc", 20, 30, 5, 0), create)
        assertEquals(5, minLevel(create))
        assertEquals(5, minLevel(LogEvent.InviteUse("abc", 30)))
    }

    @Test
    fun messageEditAndDeleteUseTheCachedBefore() {
        val edited = update("after", 1_792_576_860L)
        val events = messageEdit(edited, cached("before"), 1_792_576_865L)
        assertEquals(listOf<LogEvent>(LogEvent.MessageEdit(20, 1, 30, "before", "after")), events)
        assertEquals(listOf(6), levels(events))
        // Unchanged text or no edit timestamp (link preview): nothing.
        assertTrue(messageEdit(edited, cached("after"), 1_792_576_865L).isEmpty())
        assertTrue(messageEdit(update("after", null), cached("before"), 1_792_576_865L).isEmpty())

        assertEquals(LogEvent.MessageDelete(20, 1, 30, "before"), messageDelete(20, 1, cached("before")))
        // Not cached: still logged, without author or content.
        assertEquals(LogEvent.MessageDelete(20, 1, null, null), messageDelete(20, 1, null))
        assertEquals(LogEvent.MessageBulkDelete(20, 3), messageBulkDelete(20, 3))
        assertEquals(6, minLevel(messageBulkDelete(20, 3)))
    }

    private fun member(nick: String?, roles: List<Long>, name: String, avatar: String? = null, userAvatar: String? = null) =
        MemberState(nick, avatar, roles, name, userAvatar)

    @Test
    fun memberUpdateMapsToLevel8() {
        val before = member("old nick", listOf(1, 2), "original")
        val now = member("new nick", listOf(2, 3), "renamed")
        val events = memberUpdate(30, before, now)
        assertEquals(
            listOf<LogEvent>(
                LogEvent.NicknameChange(30, "old nick", "new nick"),
                LogEvent.MemberRoles(30, listOf(3), listOf(1)),
                LogEvent.UsernameChange(30, "original", "renamed"),
            ),
            events,
        )
        assertTrue(levels(events).all { it == 8 })
        // Nothing cached: nothing to compare, nothing logged.
        assertTrue(memberUpdate(30, null, now).isEmpty())
        // Unchanged: nothing.
        assertTrue(memberUpdate(30, now, now).isEmpty())
    }

    @Test
    fun avatarChangesAreGuildOrUserAvatars() {
        val base = member("n", emptyList(), "u", "g1", "a1")
        assertEquals(listOf<LogEvent>(LogEvent.AvatarChange(30)), memberUpdate(30, base, base.copy(avatar = "g2")))
        assertEquals(listOf<LogEvent>(LogEvent.AvatarChange(30)), memberUpdate(30, base, base.copy(userAvatar = null)))
        assertEquals(8, minLevel(LogEvent.AvatarChange(30)))
    }

    @Test
    fun roleIdsAreSortedAsUnsignedNumbers() {
        val big = -5L // a snowflake above 2^63
        val events = memberUpdate(1, member(null, emptyList(), "u"), member(null, listOf(big, 7, 3), "u"))
        assertEquals(listOf<LogEvent>(LogEvent.MemberRoles(1, listOf(3, 7, big), emptyList())), events)
    }

    @Test
    fun voiceJoinLeaveMoveMute() {
        fun was(channel: Long, muted: Boolean) = VoiceState(channel, muted, false)
        fun change(now: VoiceState?, before: VoiceState?): Triple<VoiceChange, Long?, Long?>? =
            (voiceUpdate(30, before, now) as LogEvent.Voice?)?.let { Triple(it.change, it.channelId, it.fromChannelId) }
        assertEquals(Triple(VoiceChange.JOIN, 7L, null), change(was(7, false), null))
        assertEquals(Triple(VoiceChange.LEAVE, 7L, null), change(null, was(7, false)))
        assertEquals(Triple(VoiceChange.MOVE, 8L, 7L), change(was(8, false), was(7, false)))
        assertEquals(Triple(VoiceChange.MUTE, 7L, null), change(was(7, true), was(7, false)))
        assertEquals(Triple(VoiceChange.UNMUTE, 7L, null), change(was(7, false), was(7, true)))
        assertEquals(Triple(VoiceChange.DEAFEN, 7L, null), change(VoiceState(7, false, true), was(7, false)))
        assertEquals(Triple(VoiceChange.UNDEAFEN, 7L, null), change(was(7, false), VoiceState(7, false, true)))
        // Deafen wins over a simultaneous mute change, as Rust.
        assertEquals(Triple(VoiceChange.DEAFEN, 7L, null), change(VoiceState(7, true, true), was(7, false)))
        assertNull(change(was(7, true), was(7, true)))
        assertNull(change(null, null))
        assertEquals(8, minLevel(voiceUpdate(30, null, was(7, false))!!))
    }

    @Test
    fun hintLevelsMatchTheLevelTable() {
        val bySample = mapOf(
            GatewayHint.MEMBER_JOIN_LEAVE to listOf(memberJoin(30), memberLeave(30)),
            GatewayHint.INVITE to listOf(inviteCreate("a", 20, null, 0, 0), inviteDelete("a", 20), LogEvent.InviteUse(null, 30)),
            GatewayHint.MESSAGE_CHANGE to listOf(messageDelete(20, 1, null), messageBulkDelete(20, 2), LogEvent.MessageEdit(20, 1, null, null, "x")),
            GatewayHint.MEMBER_UPDATE to listOf(
                LogEvent.NicknameChange(30, null, null), LogEvent.AvatarChange(30), LogEvent.MemberRoles(30, emptyList(), emptyList()),
                LogEvent.UsernameChange(30, null, "x"),
            ),
            GatewayHint.VOICE to listOf(voiceUpdate(30, null, VoiceState(7, false, false))!!),
        )
        for ((hint, events) in bySample) for (e in events) assertEquals(hint.level, minLevel(e), "$hint $e")
    }

    // --- early drop (Review Focus 1) ---

    @Test
    fun earlyDropRules() {
        val bot = 99L
        val target = LogTarget(8, 500)
        // Not cached: nothing is known, nothing is dropped (except the bot).
        assertFalse(dropEarly(null, GatewayHint.VOICE, 7, 30, bot))
        assertTrue(dropEarly(null, GatewayHint.VOICE, 7, bot, bot))
        // The level cannot post it.
        assertTrue(dropEarly(LogTarget(5, 500), GatewayHint.MESSAGE_CHANGE, 7, 30, bot))
        assertFalse(dropEarly(LogTarget(6, 500), GatewayHint.MESSAGE_CHANGE, 7, 30, bot))
        // Without a log channel the effective level is 0.
        assertTrue(dropEarly(LogTarget(10, null), GatewayHint.INVITE, 7, 30, bot))
        // The log channel itself and the bot's own doing.
        assertTrue(dropEarly(target, GatewayHint.MESSAGE_CHANGE, 500, 30, bot))
        assertFalse(dropEarly(target, GatewayHint.MESSAGE_CHANGE, 501, 30, bot))
        assertTrue(dropEarly(target, GatewayHint.MESSAGE_CHANGE, 7, bot, bot))
        assertFalse(dropEarly(target, GatewayHint.MEMBER_JOIN_LEAVE, null, null, bot))
    }

    @Test
    fun gateKeepsOnlyWhatTheLevelPosts() {
        val events = listOf(memberLeave(1), messageBulkDelete(2, 1), LogEvent.AvatarChange(1))
        assertEquals(listOf(events[0]), gate(5, events))
        assertEquals(events.take(2), gate(6, events))
        assertEquals(events, gate(8, events))
        assertTrue(gate(0, events).isEmpty())
    }

    // --- raw payloads ---

    @Test
    fun memberUpdatePayload() {
        val d = DataObject.fromJson(
            """{"guild_id":"10","user":{"id":"30","username":"renamed","avatar":null},"nick":"new nick",
               "roles":["2","3"],"avatar":null,"joined_at":"2026-10-21T10:00:00.000000+00:00","pending":false}""",
        )
        assertEquals(
            MemberUpdateInput(10, 30, MemberState("new nick", null, listOf(2, 3), "renamed", null)),
            parseMemberUpdate(d),
        )
        // A malformed payload is ignored.
        assertNull(parseMemberUpdate(DataObject.fromJson("""{"guild_id":"10"}""")))
    }

    @Test
    fun voicePayload() {
        fun voice(channel: String, selfMute: Boolean) = DataObject.fromJson(
            """{"channel_id":$channel,"guild_id":"10","user_id":"30","deaf":false,"mute":false,"self_deaf":false,
               "self_mute":$selfMute,"self_video":false,"suppress":false,"session_id":"s"}""",
        )
        assertEquals(VoiceUpdateInput(10, 30, VoiceState(7, true, false)), parseVoiceState(voice("\"7\"", true)))
        assertEquals(VoiceUpdateInput(10, 30, null), parseVoiceState(voice("null", false)))
        // GUILD_CREATE's voice_states have no guild_id.
        val entry = DataObject.fromJson("""{"channel_id":"7","user_id":"30","mute":true}""")
        assertEquals(VoiceUpdateInput(10, 30, VoiceState(7, true, false)), parseVoiceState(entry, 10))
        assertNull(parseVoiceState(DataObject.fromJson("""{"channel_id":"7"}""")))
    }

    @Test
    fun gatewayStateIsBoundedAndPerGuild() {
        val s = GatewayState(max = 3)
        val v = VoiceState(7, false, false)
        for (u in 1L..5L) s.swapVoice(10, u, v)
        assertEquals(3, s.voiceCount)
        assertNull(s.swapVoice(10, 1, v), "the oldest was evicted")
        assertEquals(v, s.swapVoice(10, 5, null), "swap returns the previous state and removes on null")
        // Least recently updated goes first: an update refreshes an entry.
        val t = GatewayState(max = 2)
        t.swapVoice(10, 1, v); t.swapVoice(10, 2, v); t.swapVoice(10, 1, v); t.swapVoice(10, 3, v)
        assertEquals(v, t.swapVoice(10, 1, v), "1 was refreshed and stays")
        assertNull(t.swapVoice(10, 2, v), "2 was the least recently updated")
        s.swapMember(10, 1, member(null, emptyList(), "a"))
        s.swapMember(11, 1, member(null, emptyList(), "b"))
        s.removeGuild(10)
        assertEquals(1, s.memberCount)
        assertEquals(0, s.voiceCount)
    }
}
