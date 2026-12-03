package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.GuildSettings
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The handler with fakes. The scope runs coroutines eagerly on the calling thread (Unconfined) and the fakes never
 * suspend, so every launch finishes before the call returns, except where a test holds a lookup on purpose.
 */
class GatewayLogHandlerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val bot = 99L
    private val guild = 10L
    private val logChannel = 500L

    private var level = 9
    private var channel: Long? = logChannel
    private val loads = AtomicInteger()
    private val settings = LogSettingsCache({ g ->
        loads.incrementAndGet()
        GuildSettings(g, Locale.EN, channel, level, null)
    })
    private val messages = MessageCache()
    private val state = GatewayState()
    private var inviteFetch: InviteFetch = InviteFetch.Ok(emptyMap())
    private val invites = InviteTracker(InviteSource { inviteFetch })
    private val out = CopyOnWriteArrayList<Pair<Long, LogEvent>>()
    private val handler = GatewayLogHandler(settings, messages, invites, state, { g, e -> out += g to e }, scope, { bot }) { 1_792_576_865L }

    @AfterTest
    fun stop() = scope.cancel()

    private fun events() = out.map { it.second }
    private fun msg(id: Long, content: String, channel: Long = 20, author: Long = 30) = CachedMessage(id, channel, guild, author, content, emptyList())
    private fun upd(id: Long, content: String, author: Long = 30, channel: Long = 20, edited: Long? = 1_792_576_860L) =
        MessageUpdateInput(guild, channel, id, author, content, edited, emptyList())

    private fun warm() = runBlocking { settings.get(guild) } // settings cached, so the sync path is used

    @Test
    fun editAndDeleteUseTheCachedText() {
        warm()
        handler.onMessageCreate(msg(1, "before"))
        handler.onMessageUpdate(upd(1, "after"))
        assertEquals(listOf<LogEvent>(LogEvent.MessageEdit(20, 1, 30, "before", "after")), events())
        // The cache now holds the edited text.
        handler.onMessageDelete(guild, 20, 1)
        assertEquals(LogEvent.MessageDelete(20, 1, 30, "after"), events()[1])
        assertNull(messages.get(1), "removed on delete")
        // Unknown message: still logged, without text.
        handler.onMessageDelete(guild, 20, 77)
        assertEquals(LogEvent.MessageDelete(20, 77, null, null), events()[2])
    }

    @Test
    fun bulkDeleteCountsAndForgetsTheMessages() {
        warm()
        handler.onMessageCreate(msg(1, "a")); handler.onMessageCreate(msg(2, "b"))
        handler.onMessageBulkDelete(guild, 20, listOf(1, 2, 3))
        assertEquals(listOf<LogEvent>(LogEvent.MessageBulkDelete(20, 3)), events())
        assertEquals(0, messages.size)
    }

    @Test
    fun theLogChannelAndTheBotAreNeverLogged() {
        warm()
        // Review Focus 1: nothing in the log channel, nothing the bot did.
        handler.onMessageCreate(msg(1, "x", channel = logChannel))
        assertNull(messages.get(1), "log channel messages are not even cached")
        handler.onMessageUpdate(upd(2, "y", channel = logChannel))
        handler.onMessageDelete(guild, logChannel, 3)
        handler.onMessageBulkDelete(guild, logChannel, listOf(4))
        handler.onInviteCreate(guild, "c", logChannel, 30, 0, 0)
        handler.onInviteDelete(guild, "c", logChannel)
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, VoiceState(logChannel, false, false)))
        handler.onMessageCreate(msg(5, "mine", author = bot))
        handler.onMessageUpdate(upd(6, "mine", author = bot))
        assertEquals("", messages.get(5)?.content, "the bot's own message is remembered without text")
        assertTrue(events().isEmpty(), "got ${events()}")
    }

    @Test
    fun levelGatesWhatIsPostedAndWhatIsCached() {
        level = 5
        warm()
        handler.onMessageCreate(msg(1, "text"))
        assertNull(messages.get(1), "a guild below level 6 caches no message")
        handler.onMessageDelete(guild, 20, 1)
        handler.onMemberLeave(guild, 30)
        handler.onMemberUpdate(MemberUpdateInput(guild, 30, MemberState("n", null, emptyList(), "u", null)))
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, VoiceState(7, false, false)))
        assertEquals(listOf<LogEvent>(LogEvent.MemberLeave(30)), events())
        assertEquals(0, state.memberCount, "member states are not tracked below level 8")
    }

    @Test
    fun noLogChannelMeansNothingIsLoggedOrCached() {
        channel = null
        warm()
        handler.onMessageCreate(msg(1, "text"))
        handler.onMemberLeave(guild, 30)
        handler.onMessageDelete(guild, 20, 1)
        assertNull(messages.get(1))
        assertTrue(events().isEmpty())
    }

    @Test
    fun uncachedSettingsAreReadOffTheCallingPathThenTheEventIsKept() {
        val hold = CompletableDeferred<Unit>()
        val slow = LogSettingsCache({ g -> hold.await(); GuildSettings(g, Locale.EN, logChannel, 9, null) })
        val h = GatewayLogHandler(slow, messages, invites, state, { g, e -> out += g to e }, scope, { bot }) { 1_792_576_865L }
        h.onMessageCreate(msg(1, "before"))
        h.onMessageDelete(guild, 20, 2)
        // The lookup is pending: the call returned, nothing is lost or done yet, the snapshot is already taken.
        assertTrue(events().isEmpty())
        assertNull(messages.get(1))
        hold.complete(Unit)
        assertEquals(listOf<LogEvent>(LogEvent.MessageDelete(20, 2, null, null)), events())
        assertNotNull(messages.get(1), "cached once the guild turned out to log messages")
    }

    @Test
    fun theSnapshotIsTakenBeforeTheLookup() {
        val hold = CompletableDeferred<Unit>()
        val slow = LogSettingsCache({ g -> hold.await(); GuildSettings(g, Locale.EN, logChannel, 9, null) })
        val h = GatewayLogHandler(slow, messages, invites, state, { g, e -> out += g to e }, scope, { bot }) { 1_792_576_865L }
        messages.put(msg(1, "old text"))
        h.onMessageUpdate(upd(1, "new text"))
        h.onMessageUpdate(upd(1, "newer text"))
        hold.complete(Unit)
        assertEquals(
            listOf<LogEvent>(LogEvent.MessageEdit(20, 1, 30, "old text", "new text"), LogEvent.MessageEdit(20, 1, 30, "new text", "newer text")),
            events(),
        )
    }

    @Test
    fun tooManyPendingLookupsAreDroppedNotQueued() {
        val hold = CompletableDeferred<Unit>()
        val slow = LogSettingsCache({ g -> hold.await(); GuildSettings(g, Locale.EN, logChannel, 9, null) })
        val h = GatewayLogHandler(slow, messages, invites, state, { g, e -> out += g to e }, scope, { bot }) { 1_792_576_865L }
        repeat(MAX_PENDING_EVENT_TASKS + 500) { h.onMemberLeave(guild + it, 30) }
        hold.complete(Unit)
        assertEquals(MAX_PENDING_EVENT_TASKS, out.size)
    }

    @Test
    fun joinIsAttributedToTheUsedInvite() {
        inviteFetch = InviteFetch.Ok(mapOf("a" to 1L, "b" to 0L))
        handler.onMemberJoin(guild, 30, null) // learns the baseline
        inviteFetch = InviteFetch.Ok(mapOf("a" to 1L, "b" to 1L))
        out.clear()
        handler.onMemberJoin(guild, 31, null)
        assertEquals(
            listOf<LogEvent>(LogEvent.MemberJoin(31, snowflake(31)), LogEvent.InviteUse("b", 31)),
            events(),
        )
    }

    private fun snowflake(id: Long) = ((id ushr 22) + 1_420_070_400_000L) / 1000

    @Test
    fun joinWithoutAttributionStillLogsTheJoin() {
        inviteFetch = InviteFetch.Failed(1000)
        handler.onMemberJoin(guild, 30, null)
        assertEquals(1, events().size)
        assertTrue(events()[0] is LogEvent.MemberJoin)
    }

    @Test
    fun belowLevel5NoInviteListIsFetched() {
        level = 4
        var fetches = 0
        val h = GatewayLogHandler(settings, messages, InviteTracker(InviteSource { fetches++; InviteFetch.Ok(emptyMap()) }), state, { g, e -> out += g to e }, scope, { bot })
        h.onMemberJoin(guild, 30, null)
        assertEquals(0, fetches)
        assertTrue(events().isEmpty())
    }

    @Test
    fun theBotJoiningIsLoggedByNoOneAndFetchesNothing() {
        var fetches = 0
        val h = GatewayLogHandler(settings, messages, InviteTracker(InviteSource { fetches++; InviteFetch.Ok(emptyMap()) }), state, { g, e -> out += g to e }, scope, { bot })
        h.onMemberJoin(guild, bot, null)
        assertEquals(0, fetches)
        // Logged here (the dispatcher drops it by actor), but no invite attribution.
        assertEquals(listOf<LogEvent>(memberJoin(bot)), events())
    }

    @Test
    fun inviteEventsKeepTheTrackerInStepEvenBelowTheLevel() {
        level = 1
        warm()
        inviteFetch = InviteFetch.Ok(mapOf("a" to 1L))
        // The baseline needs a join through level >= 5, so use a tracker with a baseline set directly.
        runBlocking { invites.onJoin(guild) }
        handler.onInviteCreate(guild, "new", 20, 30, 5, 3600)
        inviteFetch = InviteFetch.Ok(mapOf("a" to 1L, "new" to 1L))
        assertEquals("new", runBlocking { invites.onJoin(guild) })
        assertTrue(events().isEmpty(), "level 1 posts no invite events")
    }

    @Test
    fun inviteCreateAndDeleteAreLogged() {
        warm()
        handler.onInviteCreate(guild, "abc", 20, 30, 5, 3600)
        handler.onInviteDelete(guild, "abc", 20)
        assertEquals(listOf<LogEvent>(LogEvent.InviteCreate("abc", 20, 30, 5, 3600), LogEvent.InviteDelete("abc", 20)), events())
    }

    @Test
    fun memberUpdatesNeedAKnownBeforeAndVoiceIsTracked() {
        warm()
        val first = MemberState("a", null, emptyList(), "u", null)
        handler.onMemberUpdate(MemberUpdateInput(guild, 30, first))
        assertTrue(events().isEmpty(), "nothing to compare with the first time")
        handler.onMemberUpdate(MemberUpdateInput(guild, 30, first.copy(nick = "b")))
        assertEquals(listOf<LogEvent>(LogEvent.NicknameChange(30, "a", "b")), events())

        out.clear()
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, VoiceState(7, false, false)))
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, VoiceState(8, false, false)))
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, null))
        assertEquals(
            listOf<LogEvent>(
                LogEvent.Voice(30, VoiceChange.JOIN, 7, null),
                LogEvent.Voice(30, VoiceChange.MOVE, 8, 7),
                LogEvent.Voice(30, VoiceChange.LEAVE, 8, null),
            ),
            events(),
        )
    }

    @Test
    fun seededVoiceStatesGiveTheLeaveItsChannel() {
        warm()
        handler.seedVoice(guild, listOf(VoiceUpdateInput(guild, 30, VoiceState(7, false, false))))
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, null))
        assertEquals(listOf<LogEvent>(LogEvent.Voice(30, VoiceChange.LEAVE, 7, null)), events())
    }

    @Test
    fun leavingAGuildOrDeletingAChannelFreesTheCaches() {
        warm()
        handler.onMessageCreate(msg(1, "a", channel = 20))
        handler.onMessageCreate(msg(2, "b", channel = 21))
        handler.onChannelDelete(20)
        assertNull(messages.get(1))
        assertNotNull(messages.get(2))
        handler.onMemberUpdate(MemberUpdateInput(guild, 30, MemberState("a", null, emptyList(), "u", null)))
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, VoiceState(7, false, false)))
        handler.onGuildLeave(guild)
        assertEquals(0, messages.size)
        assertEquals(0, state.memberCount)
        assertEquals(0, state.voiceCount)
    }

    @Test
    fun aFailingSettingsLoadLogsNothing() {
        val broken = LogSettingsCache({ throw IllegalStateException("db down") })
        val h = GatewayLogHandler(broken, messages, invites, state, { g, e -> out += g to e }, scope, { bot }) { 1_792_576_865L }
        h.onMemberLeave(guild, 30)
        h.onMessageDelete(guild, 20, 1)
        assertTrue(events().isEmpty())
    }

    @Test
    fun theBotsOwnMessageDeleteIsDropped() {
        warm()
        handler.onMessageCreate(msg(1, "card text", author = bot))
        assertEquals("", messages.get(1)?.content, "cached without its text")
        assertEquals(bot, messages.get(1)?.authorId)
        handler.onMessageDelete(guild, 20, 1)
        assertTrue(events().isEmpty(), "got ${events()}")
        assertNull(messages.get(1))
    }

    @Test
    fun seedingVoiceReplacesTheGuildsStates() {
        warm()
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, VoiceState(7, false, false)))
        handler.seedVoice(guild, listOf(VoiceUpdateInput(guild, 31, VoiceState(8, false, false))))
        out.clear()
        handler.onVoiceUpdate(VoiceUpdateInput(guild, 30, null))
        assertTrue(events().isEmpty(), "user 30 is no longer remembered after the reseed")
    }

    @Test
    fun belowLevel8AStaleMemberSnapshotIsDropped() {
        warm()
        handler.onMemberUpdate(MemberUpdateInput(guild, 30, MemberState("a", null, emptyList(), "u", null)))
        assertEquals(1, state.memberCount)
        level = 5
        settings.invalidate(guild); warm()
        handler.onMemberUpdate(MemberUpdateInput(guild, 30, MemberState("b", null, emptyList(), "u", null)))
        assertEquals(0, state.memberCount)
    }
}
