package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.count
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val GUILD = 10L
private const val CHANNEL = 50L
private const val LOG_CHANNEL = 99L
private const val MOD_ROLE = 100L
private const val NOW = 1_800_000_000_000L // a fixed "now" in epoch ms
private const val DAY_MS = 24L * 3600 * 1000

/** A snowflake created [ageMs] before [NOW]; [n] keeps ids unique and ordered (a larger [n] is newer within the same age). */
private fun snow(ageMs: Long, n: Int = 0): Long = ((NOW - ageMs - 1_420_070_400_000L) shl 22) or n.toLong()

private val ALL_PERMS = setOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_MANAGE, Permission.MESSAGE_HISTORY, Permission.MANAGE_CHANNEL, Permission.MANAGE_THREADS)

private class FakeChannels(
    override val actor: ModActor,
    var messages: List<ChannelMessage> = emptyList(), // newest first
    var access: ChannelAccess? = ChannelAccess(ALL_PERMS, actorCanView = true, thread = false),
    val failBulk: Boolean = false,
    val failSingle: Boolean = false,
    val singleGone: Boolean = false,
    val modlogFails: Boolean = false,
) : ChannelGateway {
    val calls = mutableListOf<String>()
    val pages = mutableListOf<Pair<Long?, Int>>()
    val bulks = mutableListOf<List<Long>>()
    val singles = mutableListOf<Long>()
    val audits = mutableListOf<String>()
    val slowmodes = mutableListOf<Pair<Long, Int>>()
    val posted = mutableListOf<Pair<Long, MessageEmbed>>()

    override suspend fun access(channelId: Long) = access.also { calls += "access" }

    override suspend fun messagesBefore(channelId: Long, before: Long?, limit: Int): List<ChannelMessage> {
        calls += "page"
        pages += before to limit
        return messages.filter { before == null || it.id < before }.take(limit)
    }

    override suspend fun bulkDelete(channelId: Long, ids: List<Long>, auditReason: String) {
        calls += "bulk"
        assertTrue(ids.size in 2..100, "bulk delete needs 2..100 ids, got ${ids.size}")
        if (failBulk) throw ModException.BotMissingPermission()
        bulks += ids
        audits += auditReason
    }

    override suspend fun deleteMessage(channelId: Long, messageId: Long, auditReason: String): Boolean {
        calls += "single"
        if (failSingle) throw ModException.BotMissingPermission()
        if (singleGone) return false
        singles += messageId
        audits += auditReason
        return true
    }

    override suspend fun setSlowmode(channelId: Long, seconds: Int, auditReason: String) {
        calls += "slowmode"
        slowmodes += channelId to seconds
        audits += auditReason
    }

    override suspend fun postModlog(channelId: Long, embed: MessageEmbed) {
        calls += "modlog"
        if (modlogFails) throw IllegalStateException("no access")
        posted += channelId to embed
    }
}

private fun msg(id: Long, author: Long = 7L, bot: Boolean = false, content: String = "hello", pinned: Boolean = false) =
    ChannelMessage(id, author, bot, content, pinned)

class ChannelsTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = CommandDefs.translator
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings = GuildSettings(GUILD, Locale.EN, LOG_CHANNEL, 2, null)
    private fun settle() = runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }

    private val mod = ModActor(3L, "Mody", listOf(MOD_ROLE), emptySet())
    private val plain = ModActor(4L, "Pleb", emptyList(), emptySet())

    private lateinit var lastDb: net.polarsystems.polarbot.db.Db

    private fun deps(): ModDeps {
        val db = openTempDb(tmp).also { lastDb = it }
        val roles = RolesRepo(db)
        roles.setRoleLevel(GUILD, MOD_ROLE, Level.MOD)
        return ModDeps(roles, ModLogRepo(db), tr, scope)
    }

    private val noFilter = PurgeFilter(null, null, false)

    private fun purge(g: FakeChannels, amount: Int, filter: PurgeFilter = noFilter, s: GuildSettings = settings, d: ModDeps = deps()) =
        runBlocking { executePurge(d, g, s, CHANNEL, amount, filter, NOW) }.also { settle() }

    /** [n] fresh messages, newest first. */
    private fun fresh(n: Int, author: Long = 7L) = (n downTo 1).map { msg(snow(1_000, it), author) }.sortedByDescending { it.id }

    // ---- pure helpers ----

    @Test
    fun snowflakeAgeAndBulkLimit() {
        assertEquals(NOW - 5_000, snowflakeMillis(snow(5_000)))
        assertFalse(tooOldForBulk(snow(13 * DAY_MS), NOW))
        assertTrue(tooOldForBulk(snow(14 * DAY_MS), NOW))
        assertTrue(tooOldForBulk(snow(14 * DAY_MS - 30_000), NOW), "the margin keeps messages that expire in flight out of the batch")
        assertTrue(tooOldForBulk(snow(30 * DAY_MS), NOW))
    }

    @Test
    fun filtersAreCombinedWithAnd() {
        val m = msg(1, author = 7, bot = true, content = "Free NITRO here")
        assertTrue(PurgeFilter(null, null, false).matches(m))
        assertTrue(PurgeFilter(7, "nitro", true).matches(m))
        assertFalse(PurgeFilter(8, null, false).matches(m))
        assertFalse(PurgeFilter(null, "steam", false).matches(m))
        assertFalse(PurgeFilter(null, null, true).matches(msg(1, bot = false)))
    }

    // ---- /purge ----

    @Test
    fun purgeBulkDeletesTheNewestMatchesWithAnAuditReason() {
        val g = FakeChannels(mod, fresh(30))
        val o = purge(g, 25)
        assertEquals(PurgeOutcome(25, 0, 0, 25), o)
        assertEquals(1, g.bulks.size)
        assertEquals(g.messages.take(25).map { it.id }, g.bulks[0])
        assertTrue(g.audits.single().startsWith("Mody: purge 25"), g.audits.single())
        assertTrue(g.singles.isEmpty())
    }

    @Test
    fun purgeOfOneUsesTheSingleDeleteRoute() {
        val g = FakeChannels(mod, fresh(5))
        assertEquals(1, purge(g, 1).deleted)
        assertEquals(listOf(g.messages[0].id), g.singles)
        assertTrue(g.bulks.isEmpty())
    }

    @Test
    fun aHundredMatchesAreOneBulkRequest() {
        val g = FakeChannels(mod, fresh(150))
        assertEquals(100, purge(g, 100).deleted)
        assertEquals(listOf(100), g.bulks.map { it.size })
    }

    @Test
    fun purgeSkipsPinnedAndCountsThem() {
        val msgs = listOf(msg(snow(1_000, 5)), msg(snow(1_000, 4), pinned = true), msg(snow(1_000, 3)), msg(snow(1_000, 2), pinned = true), msg(snow(1_000, 1)))
        val g = FakeChannels(mod, msgs)
        val o = purge(g, 10)
        assertEquals(3, o.deleted)
        assertEquals(2, o.skippedPinned)
        assertEquals(msgs.filter { !it.pinned }.map { it.id }, g.bulks.single())
    }

    @Test
    fun purgeSkipsOldMessagesCountsThemAndStopsPaging() {
        val old = (1..150).map { msg(snow(20 * DAY_MS, it)) }.sortedByDescending { it.id }
        val msgs = fresh(3) + old
        val g = FakeChannels(mod, msgs)
        val o = purge(g, 50)
        assertEquals(3, o.deleted)
        assertEquals(100 - 3, o.skippedOld, "only the page that reached the old messages is counted")
        assertEquals(1, g.pages.size, "stops after the page that reached 14 days")
        assertEquals(msgs.take(3).map { it.id }, g.bulks.single())
    }

    @Test
    fun purgeFiltersByUserContainsAndBots() {
        val msgs = listOf(
            msg(snow(100, 6), author = 1, content = "buy NITRO"),
            msg(snow(100, 5), author = 2, content = "buy nitro", bot = true),
            msg(snow(100, 4), author = 1, content = "hello"),
            msg(snow(100, 3), author = 2, content = "nitro", bot = true),
            msg(snow(100, 2), author = 1, content = "nitro again"),
        )
        val a = FakeChannels(mod, msgs); purge(a, 10, PurgeFilter(1, "nitro", false))
        assertEquals(listOf(msgs[0].id, msgs[4].id), a.bulks.single())
        val b = FakeChannels(mod, msgs); purge(b, 10, PurgeFilter(null, null, true))
        assertEquals(listOf(msgs[1].id, msgs[3].id), b.bulks.single())
        val c = FakeChannels(mod, msgs); purge(c, 10, PurgeFilter(null, "nitro", true))
        assertEquals(listOf(msgs[1].id, msgs[3].id), c.bulks.single())
    }

    @Test
    fun purgeScansAtMostFiveHundredMessages() {
        val g = FakeChannels(mod, fresh(700, author = 1))
        val o = purge(g, 10, PurgeFilter(999, null, false))
        assertEquals(0, o.deleted)
        assertEquals(PURGE_SCAN_MAX, o.scanned)
        assertEquals(5, g.pages.size)
        assertTrue(g.pages.all { it.second == 100 })
        assertTrue(g.bulks.isEmpty() && g.singles.isEmpty())
        assertTrue(g.posted.isEmpty(), "nothing deleted, nothing to log")
    }

    @Test
    fun purgeStopsPagingOnceItHasEnoughMatches() {
        val g = FakeChannels(mod, fresh(500))
        purge(g, 100)
        assertEquals(1, g.pages.size)
    }

    @Test
    fun purgeNeedsTheModLevelBeforeAnyDiscordCall() {
        val g = FakeChannels(plain, fresh(3))
        val e = assertFailsWith<ModException> { purge(g, 3) }
        assertEquals("err-insufficient-level", e.key)
        assertTrue(g.calls.isEmpty(), g.calls.toString())
    }

    @Test
    fun purgeNeedsTheBotsManageMessagesAndHistoryPermissions() {
        for (missing in listOf(Permission.MESSAGE_MANAGE, Permission.MESSAGE_HISTORY, Permission.VIEW_CHANNEL)) {
            val g = FakeChannels(mod, fresh(3), access = ChannelAccess(ALL_PERMS - missing, true, false))
            assertEquals("err-purge-bot-permissions", assertFailsWith<ModException> { purge(g, 3) }.key, "$missing")
            assertTrue(g.calls == listOf("access"), g.calls.toString())
        }
        val invisible = FakeChannels(mod, fresh(3), access = null)
        assertEquals("err-purge-bot-permissions", assertFailsWith<ModException> { purge(invisible, 3) }.key)
        val actorBlind = FakeChannels(mod, fresh(3), access = ChannelAccess(ALL_PERMS, false, false))
        assertEquals("err-purge-bot-permissions", assertFailsWith<ModException> { purge(actorBlind, 3) }.key)
    }

    @Test
    fun purgeRejectsAnAmountOutOfRange() {
        for (n in listOf(0, 101)) assertFailsWith<ModException> { purge(FakeChannels(mod, fresh(3)), n) }
    }

    @Test
    fun aFailingDeleteIsTheCommandsFailureAndLogsNothing() {
        val single = FakeChannels(mod, fresh(5), failSingle = true)
        assertFailsWith<ModException.BotMissingPermission> { purge(single, 1) }
        assertTrue(single.posted.isEmpty() && "modlog" !in single.calls)
        val bulk = FakeChannels(mod, fresh(5), failBulk = true)
        assertFailsWith<ModException.BotMissingPermission> { purge(bulk, 5) }
        assertTrue("modlog" !in bulk.calls)
    }

    @Test
    fun purgePostsOneModlogEmbedWithCountsAndNoMessageText() {
        val msgs = listOf(msg(snow(100, 3), content = "secret text"), msg(snow(100, 2), pinned = true, content = "secret pinned"), msg(snow(100, 1), content = "other"))
        val g = FakeChannels(mod, msgs)
        purge(g, 5, PurgeFilter(7, "secret", false))
        val (channel, embed) = g.posted.single()
        assertEquals(LOG_CHANNEL, channel)
        assertEquals("Messages purged", embed.title)
        val fields = embed.fields.associate { it.name to it.value }
        assertEquals("<@3>", fields["Moderator"])
        assertEquals("<#$CHANNEL>", fields["Channel"])
        assertEquals("1", fields["Deleted"]) // "secret text" matches "secret"; "other" does not; the pinned one is skipped
        val filters = fields["Filters"].orEmpty()
        assertTrue("<@7>" in filters && "`secret`" in filters, filters)
        assertEquals("1 pinned, 0 older than 14 days", fields["Skipped"])
        val all = embed.toData().toString()
        assertFalse("secret text" in all || "secret pinned" in all || "other" in all)
    }

    @Test
    fun modlogOnlyWithChannelAndLogLevelTwoAndItsFailureIsOnlyLogged() {
        val ok = FakeChannels(mod, fresh(2)); purge(ok, 2)
        assertEquals(1, ok.posted.size)
        val noChannel = FakeChannels(mod, fresh(2)); purge(noChannel, 2, s = settings.copy(logChannelId = null))
        val level1 = FakeChannels(mod, fresh(2)); purge(level1, 2, s = settings.copy(logLevel = 1))
        assertTrue(noChannel.calls.none { it == "modlog" } && level1.calls.none { it == "modlog" })
        val failing = FakeChannels(mod, fresh(2), modlogFails = true)
        assertEquals(2, purge(failing, 2).deleted)
        assertTrue("modlog" in failing.calls)
    }

    @Test
    fun purgeWritesNothingToTheDatabaseAndThereIsNoModActionKind() {
        val d = deps()
        purge(FakeChannels(mod, fresh(3)), 3, d = d)
        assertEquals(0, lastDb.count("SELECT COUNT(*) FROM mod_actions"))
        // `mod_actions` has no kind for purge/slowmode (0.5.0 adds no migration for it): the modlog embed is the record.
        assertEquals(listOf("ban", "unban", "kick", "timeout", "untimeout", "warn"), net.polarsystems.polarbot.db.ModActionKind.entries.map { it.asStr() })
    }

    @Test
    fun theContainsTextIsShownAsEscapedCodeSoLinksAreNotLive() {
        val g = FakeChannels(mod, listOf(msg(snow(100, 2), content = "see https://evil.example `x` @everyone\nnext")))
        purge(g, 5, PurgeFilter(null, "see https://evil.example `x` @everyone\nnext", false))
        val filters = g.posted.single().second.fields.first { it.name == "Filters" }.value
        assertEquals("`see https://evil.example 'x' @everyone next`", filters)
        assertTrue(inlineCode("a".repeat(500), 100).length <= 100)
    }

    @Test
    fun theModlogCountsAtLeastTheOldMessagesAndAGoneSingleMessageIsNotCountedAsDeleted() {
        val old = (1..5).map { msg(snow(20 * DAY_MS, it)) }.sortedByDescending { it.id }
        val g = FakeChannels(mod, fresh(2) + old)
        purge(g, 50)
        assertEquals("0 pinned, at least 5 older than 14 days", g.posted.single().second.fields.first { it.name == "Skipped" }.value)
        val gone = FakeChannels(mod, fresh(5), singleGone = true)
        val o = purge(gone, 1)
        assertEquals(0, o.deleted)
        assertTrue(gone.posted.isEmpty(), "nothing was deleted by us, so nothing is logged")
        assertTrue("nothing was deleted" in purgeReply(tr, Locale.EN, o))
    }

    @Test
    fun purgeReplyDescribesCountsAndNeverPings() {
        val en = Locale.EN
        assertEquals("Deleted 1 message.", purgeReply(tr, en, PurgeOutcome(1, 0, 0, 5)))
        val text = purgeReply(tr, en, PurgeOutcome(12, 1, 3, 40))
        assertTrue("Deleted 12 messages." in text && "Skipped 1 pinned message." in text && "Skipped at least 3 messages older than 14 days" in text, text)
        assertTrue("nothing was deleted" in purgeReply(tr, en, PurgeOutcome(0, 0, 0, 3)))
    }

    // ---- /slowmode ----

    private fun slow(g: FakeChannels, seconds: Int, s: GuildSettings = settings) =
        runBlocking { executeSlowmode(deps(), g, s, CHANNEL, seconds) }.also { settle() }

    @Test
    fun slowmodeSetsTheRateLimitWithAnAuditReasonAndLogsIt() {
        val g = FakeChannels(mod)
        slow(g, 30)
        assertEquals(listOf(CHANNEL to 30), g.slowmodes)
        assertEquals("Mody: slowmode 30s", g.audits.single())
        val (channel, embed) = g.posted.single()
        assertEquals(LOG_CHANNEL, channel)
        assertEquals("Slowmode changed", embed.title)
        assertEquals("30 s", embed.fields.first { it.name == "Slowmode" }.value)
        val off = FakeChannels(mod); slow(off, 0)
        assertEquals("Mody: slowmode off", off.audits.single())
        assertEquals("Off", off.posted.single().second.fields.first { it.name == "Slowmode" }.value)
    }

    @Test
    fun slowmodeAcceptsTheFullRangeAndRefusesOutside() {
        slow(FakeChannels(mod), SLOWMODE_MAX_SECONDS)
        for (n in listOf(-1, SLOWMODE_MAX_SECONDS + 1)) {
            val g = FakeChannels(mod)
            val e = assertFailsWith<ModException> { slow(g, n) }
            assertEquals("err-slowmode-range", e.key)
            assertTrue(g.calls.isEmpty())
        }
    }

    @Test
    fun slowmodeChecksLevelThenTheBotsManageChannel() {
        val low = FakeChannels(plain)
        assertEquals("err-insufficient-level", assertFailsWith<ModException> { slow(low, 5) }.key)
        assertTrue(low.calls.isEmpty())
        val noPerm = FakeChannels(mod, access = ChannelAccess(ALL_PERMS - Permission.MANAGE_CHANNEL, true, false))
        val e = assertFailsWith<ModException> { slow(noPerm, 5) }
        assertEquals("err-slowmode-bot-permissions", e.key)
        assertEquals("Manage Channels", e.args["permission"])
        assertTrue(noPerm.slowmodes.isEmpty())
        assertEquals("err-slowmode-bot-permissions", assertFailsWith<ModException> { slow(FakeChannels(mod, access = null), 5) }.key)
        assertEquals("err-slowmode-bot-permissions", assertFailsWith<ModException> { slow(FakeChannels(mod, access = ChannelAccess(ALL_PERMS, false, false)), 5) }.key)
    }

    @Test
    fun slowmodeInAChannelWithoutSlowmodeIsAClearError() {
        val g = FakeChannels(mod, access = ChannelAccess(ALL_PERMS, true, false, supportsSlowmode = false))
        val e = assertFailsWith<ModException> { slow(g, 5) }
        assertEquals("err-slowmode-unsupported", e.key)
        assertTrue(g.slowmodes.isEmpty())
        assertTrue(tr.t(Locale.EN, e.key).contains("announcement"))
    }

    @Test
    fun slowmodeInAThreadNeedsManageThreads() {
        val ok = FakeChannels(mod, access = ChannelAccess(ALL_PERMS - Permission.MANAGE_CHANNEL, true, thread = true))
        slow(ok, 5)
        assertEquals(1, ok.slowmodes.size)
        val no = FakeChannels(mod, access = ChannelAccess(ALL_PERMS - Permission.MANAGE_THREADS, true, thread = true))
        assertFailsWith<ModException> { slow(no, 5) }
    }

    @Test
    fun slowmodeRepliesUseChannelMentionsOnly() {
        assertEquals("Slowmode in <#$CHANNEL> is now 1 h.", slowmodeReply(tr, Locale.EN, CHANNEL, 3600))
        assertEquals("Slowmode in <#$CHANNEL> is off.", slowmodeReply(tr, Locale.EN, CHANNEL, 0))
    }
}
