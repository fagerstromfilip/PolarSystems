package net.polarsystems.polarbot.report

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.RaidRepo
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.db.execute
import net.polarsystems.polarbot.db.openTempDb
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DAY = 86_400L
private const val WEEK = 7 * DAY
private const val BOT = 777L

private fun utc(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
    LocalDate.of(y, m, d).atStartOfDay().toEpochSecond(ZoneOffset.UTC) + h * 3600L + min * 60L

class WeeklyReportTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = CommandDefs.translator

    // 2026-11-02 is a Monday: the week reported on Monday 2026-11-09 09:00 UTC.
    private val reported = utc(2026, 11, 2)
    private val previousWeek = reported - WEEK
    private val sendTime = utc(2026, 11, 9, 9)

    private class Sink : ReportSink {
        val posted = mutableListOf<Pair<Long, MessageEmbed>>()
        var fail = false
        override suspend fun post(channelId: Long, embed: MessageEmbed) {
            if (fail) throw IllegalStateException("no access")
            posted += channelId to embed
        }
    }

    private inner class Env(var now: Long = sendTime) {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        val scan = ScanStatsRepo(db)
        val modLog = ModLogRepo(db)
        val notes = NotesRepo(db)
        val raids = RaidRepo(db)
        val sink = Sink()
        fun service() = WeeklyReportService(guilds, scan, modLog, notes, raids, sink, tr, { BOT }, { now })
        var service = service()

        fun guild(id: Long, channel: Long? = 900 + id, level: Int = 2) {
            guilds.setLogLevel(id, level)
            guilds.setLogChannel(id, channel)
        }

        fun action(guild: Long, mod: Long, kind: ModActionKind, at: Long) {
            db.tx { c ->
                c.execute(
                    "INSERT INTO mod_actions (guild_id, moderator_id, target_id, action, reason, duration_secs, created_at) VALUES (?, ?, 1, ?, NULL, NULL, ?)",
                    guild, mod, kind.wire, at,
                )
            }
        }
    }

    // --- week maths ---

    @Test
    fun weekStartIsAlwaysMondayMidnightUtc() {
        // Every second of a week maps to the same Monday; the epoch (a Thursday) and the year boundary included.
        assertEquals(utc(1969, 12, 29), weekStart(0)) // Thursday 1970-01-01 -> Monday 1969-12-29
        assertEquals(utc(2026, 11, 9), weekStart(utc(2026, 11, 9)))
        assertEquals(utc(2026, 11, 9), weekStart(utc(2026, 11, 9) + 3 * DAY + 12345))
        assertEquals(utc(2026, 11, 9), weekStart(utc(2026, 11, 16) - 1))
        assertEquals(utc(2026, 11, 16), weekStart(utc(2026, 11, 16)))
        // Year boundary: Thursday 2026-01-01 belongs to the week of Monday 2025-12-29.
        assertEquals(utc(2025, 12, 29), weekStart(utc(2026, 1, 1, 12)))
        assertEquals(utc(2025, 12, 29), weekStart(utc(2026, 1, 4, 23, 59)))
        assertEquals(utc(2026, 1, 5), weekStart(utc(2026, 1, 5)))
        // A leap day and a negative (pre-epoch) time.
        assertEquals(utc(2024, 2, 26), weekStart(utc(2024, 2, 29, 5)))
        assertEquals(utc(1960, 1, 4), weekStart(utc(1960, 1, 7)))
        var t = utc(2023, 12, 1)
        while (t < utc(2027, 1, 1)) {
            val w = weekStart(t)
            assertEquals(DayOfWeek.MONDAY, Instant.ofEpochSecond(w).atZone(ZoneOffset.UTC).dayOfWeek, "t=$t")
            assertEquals(0L, w % DAY)
            assertTrue(w <= t && t - w < WEEK)
            t += 5 * 3600 + 1234 // no DST in UTC: every week has exactly 604800 s
        }
    }

    @Test
    fun reportableWeekIsThePreviousWeekFromMonday9UntilTheWeekEnds() {
        val monday = utc(2026, 11, 9)
        assertNull(reportableWeek(monday), "Monday 00:00")
        assertNull(reportableWeek(monday + 9 * 3600 - 1), "one second before 09:00")
        assertEquals(monday - WEEK, reportableWeek(monday + 9 * 3600))
        assertEquals(monday - WEEK, reportableWeek(monday + 3 * DAY)) // catch-up, same week
        assertEquals(monday - WEEK, reportableWeek(monday + WEEK - 1))
        assertNull(reportableWeek(monday + WEEK), "the next Monday starts a new week: the old one is never sent late")
        assertEquals(monday, reportableWeek(monday + WEEK + 9 * 3600))
        // Year boundary: Monday 2025-12-29 09:00 reports the week of 2025-12-22; Monday 2026-01-05 the one of 12-29.
        assertEquals(utc(2025, 12, 22), reportableWeek(utc(2025, 12, 29, 9)))
        assertEquals(utc(2025, 12, 29), reportableWeek(utc(2026, 1, 5, 9)))
    }

    @Test
    fun schedulerWakesAtMonday9ButAtLeastHourly() {
        val monday = utc(2026, 11, 9)
        assertEquals(60 * 60_000L, nextCheckDelayMs(monday - 3 * DAY)) // capped at an hour
        assertEquals(30 * 60_000L, nextCheckDelayMs(monday + 9 * 3600 - 30 * 60)) // 08:30 -> 09:00
        assertEquals(60_000L, nextCheckDelayMs(monday + 9 * 3600 - 1)) // at least a minute
        assertEquals(60 * 60_000L, nextCheckDelayMs(monday + 9 * 3600)) // just sent: next is a week away
    }

    // --- sending ---

    @Test
    fun postsOncePerWeekAndSurvivesARestart() = runBlocking {
        val e = Env()
        e.guild(1)
        assertEquals(listOf(1L), e.service.runOnce())
        assertEquals(listOf(901L), e.sink.posted.map { it.first })
        assertEquals(reported, e.guilds.weeklyReportLastSent(1))
        assertEquals(emptyList(), e.service.runOnce(), "the same poll again")
        e.now += 5 * 3600
        assertEquals(emptyList(), e.service.runOnce(), "later that week")
        e.service = e.service() // a restart: nothing remembered but the database
        e.now += DAY
        assertEquals(emptyList(), e.service.runOnce())
        assertEquals(1, e.sink.posted.size)
        // The next week's report goes out, once.
        e.now = sendTime + WEEK
        assertEquals(listOf(1L), e.service.runOnce())
        assertEquals(emptyList(), e.service.runOnce())
        assertEquals(2, e.sink.posted.size)
        assertEquals(reported + WEEK, e.guilds.weeklyReportLastSent(1))
    }

    @Test
    fun logEverythingCountsAsLevel10ForTheReportEvenAtStoredLevel0() = runBlocking {
        val e = Env()
        e.guild(1, level = 0)
        e.guilds.setLogEverything(1, true)
        e.guild(2, level = 0) // not logging at all
        assertEquals(listOf(1L), e.service.runOnce())
    }

    @Test
    fun aPostThatHangsTimesOutAndDoesNotStallLaterGuilds() = runBlocking {
        val e = Env()
        e.guild(1)
        e.guild(2)
        val posted = mutableListOf<Long>()
        val sink = ReportSink { channel, _ ->
            if (channel == 901L) kotlinx.coroutines.awaitCancellation()
            posted += channel
        }
        val service = WeeklyReportService(e.guilds, e.scan, e.modLog, e.notes, e.raids, sink, tr, { BOT }, { e.now }, postTimeoutMs = 100)
        assertEquals(listOf(2L), service.runOnce())
        assertEquals(listOf(902L), posted)
        assertEquals(reported, e.guilds.weeklyReportLastSent(1), "the week stays claimed")
    }

    @Test
    fun aModActionWithAnInvalidModeratorIdDoesNotFailTheReport() {
        val e = Env()
        e.action(1, 0, ModActionKind.BAN, reported + 100)
        e.action(1, 5, ModActionKind.BAN, reported + 200)
        val s = e.modLog.actionSummary(1, reported, reported + WEEK)
        assertEquals(2L, s.total)
        assertEquals(listOf(5L to 1L), s.byModerator)
    }

    @Test
    fun nothingIsSentBeforeMonday9() = runBlocking {
        val e = Env(now = sendTime - 1)
        e.guild(1)
        assertEquals(emptyList(), e.service.runOnce())
        assertTrue(e.sink.posted.isEmpty())
        assertNull(e.guilds.weeklyReportLastSent(1))
    }

    @Test
    fun aBotThatWasDownAt9CatchesUpLaterThatWeekButNeverForOlderWeeks() = runBlocking {
        val e = Env(now = utc(2026, 11, 11, 14)) // started on Wednesday
        e.guild(1)
        e.guild(2)
        e.guilds.markWeeklyReportSent(2, reported) // guild 2 already got it at 09:00
        assertEquals(listOf(1L), e.service.runOnce())
        assertEquals(reported, e.guilds.weeklyReportLastSent(1))
        // Down for two weeks: only the latest finished week is reported, and the older one is not caught up afterwards.
        val f = Env(now = utc(2026, 11, 23, 10))
        f.guild(1)
        assertEquals(listOf(1L), f.service.runOnce())
        assertEquals(utc(2026, 11, 16), f.guilds.weeklyReportLastSent(1))
        assertEquals(1, f.sink.posted.size)
        assertTrue("2026-11-16" in f.sink.posted.single().second.description!!)
        // The week is over: the Sunday-night restart of a bot that missed it sends nothing for it.
        val g = Env(now = utc(2026, 11, 16) + 30 * 60)
        g.guild(1)
        g.guilds.markWeeklyReportSent(1, previousWeek) // sent two reports ago
        assertEquals(emptyList(), g.service.runOnce())
    }

    @Test
    fun guildsThatCannotOrShouldNotGetTheReportAreSkipped() = runBlocking {
        val e = Env()
        e.guild(1) // fine
        e.guild(2, channel = null) // no log channel
        e.guild(3, level = 0) // log level 0: the log channel is off
        e.guild(4)
        e.guilds.setWeeklyReport(4, false) // turned off
        e.guilds.setLogChannel(5, 905) // no log level set: default level (>= 1) posts
        e.guilds.setLogLevel(6, 0)
        e.guilds.setLogChannel(6, 906)
        assertEquals(listOf(1L, 5L), e.service.runOnce())
        assertEquals(listOf(901L, 905L), e.sink.posted.map { it.first })
        assertNull(e.guilds.weeklyReportLastSent(2))
        assertNull(e.guilds.weeklyReportLastSent(4))
        // Turning it on later that week sends it then (catch-up), once.
        e.guilds.setWeeklyReport(4, true)
        e.now += 2 * DAY
        assertEquals(listOf(4L), e.service.runOnce())
        assertEquals(emptyList(), e.service.runOnce())
    }

    @Test
    fun aFailedPostIsNotRetriedAndNotRepeatedButOtherGuildsStillGetTheirs() = runBlocking {
        val e = Env()
        e.guild(1)
        e.guild(2)
        val flaky = object : ReportSink {
            override suspend fun post(channelId: Long, embed: MessageEmbed) {
                if (channelId == 901L) throw IllegalStateException("missing access")
                e.sink.posted += channelId to embed
            }
        }
        val service = WeeklyReportService(e.guilds, e.scan, e.modLog, e.notes, e.raids, flaky, tr, { BOT }, { e.now })
        assertEquals(listOf(2L), service.runOnce())
        assertEquals(reported, e.guilds.weeklyReportLastSent(1), "claimed before posting: a week is never sent twice")
        assertEquals(emptyList(), service.runOnce())
    }

    @Test
    fun cancellationIsNotSwallowed() {
        val e = Env()
        e.guild(1)
        val cancelling = object : ReportSink {
            override suspend fun post(channelId: Long, embed: MessageEmbed) = throw CancellationException("stop")
        }
        val service = WeeklyReportService(e.guilds, e.scan, e.modLog, e.notes, e.raids, cancelling, tr, { BOT }, { e.now })
        assertFailsWith<CancellationException> { runBlocking { service.runOnce() } }
    }

    @Test
    fun theLoopPollsUntilCancelled() {
        val e = Env(now = sendTime - 10 * 60) // 08:50 Monday
        e.guild(1)
        val sleeps = mutableListOf<Long>()
        assertFailsWith<CancellationException> {
            runBlocking {
                e.service.loop(startupDelayMs = 5) { ms ->
                    sleeps += ms
                    e.now += ms / 1000
                    if (sleeps.size >= 4) throw CancellationException("done")
                }
            }
        }
        assertEquals(5L, sleeps[0])
        assertEquals(10 * 60_000L, sleeps[1], "08:50 wakes at 09:00")
        assertEquals(1, e.sink.posted.size, "sent at the 09:00 wake-up, once")
        assertEquals(60 * 60_000L, sleeps[2])
    }

    // --- aggregates and content ---

    private fun Env.seed(guild: Long) {
        // The reported week: three flagged (two acted), plus noise just outside on both sides.
        scan.recordScanFlag(guild, reported + 3600, acted = true)
        scan.recordScanFlag(guild, reported + 3 * DAY, acted = true)
        scan.recordScanFlag(guild, reported + 6 * DAY + 86_399, acted = false)
        scan.recordScanFlag(guild, reported - 1, acted = true) // the week before
        scan.recordScanFlag(guild, reported + WEEK, acted = true) // the next week
        scan.recordScanFlag(guild + 100, reported + 3600, acted = true) // another guild
        action(guild, 10, ModActionKind.BAN, reported)
        action(guild, 10, ModActionKind.WARN, reported + 5)
        action(guild, 10, ModActionKind.WARN, reported + 6)
        action(guild, 11, ModActionKind.KICK, reported + DAY)
        action(guild, BOT, ModActionKind.TIMEOUT, reported + 2 * DAY)
        action(guild, 10, ModActionKind.BAN, reported - 1)
        action(guild, 10, ModActionKind.BAN, reported + WEEK)
        action(guild + 100, 10, ModActionKind.BAN, reported + 5)
        notes.add(guild, 50, 10, "a", reported + 10)
        notes.add(guild, 51, 11, "b", reported + WEEK - 1)
        notes.add(guild, 51, 11, "c", reported + WEEK)
        raids.recordDetection(guild, 12, reported + 4 * DAY)
        raids.recordDetection(guild, 30, reported + WEEK + 1)
    }

    @Test
    fun aggregatesAreCorrectOnASeededDatabase() {
        val e = Env()
        e.seed(1)
        val a = e.service.aggregates(1, reported)
        assertEquals(3L, a.scan.flagged)
        assertEquals(2L, a.scan.acted)
        assertEquals(5L, a.actions.total)
        assertEquals(listOf(ModActionKind.BAN to 1L, ModActionKind.KICK to 1L, ModActionKind.TIMEOUT to 1L, ModActionKind.WARN to 2L), a.actions.byKind)
        assertEquals(listOf(10L to 3L, 11L to 1L, BOT to 1L), a.actions.byModerator.sortedWith(compareBy({ -it.second }, { it.first })))
        assertEquals(2L, a.notes)
        assertEquals(1L, a.raids)
        val before = e.service.aggregates(1, previousWeek)
        assertEquals(1L, before.scan.flagged)
        assertEquals(1L, before.actions.total)
        assertEquals(0L, e.service.aggregates(3, reported).actions.total)
        assertTrue(e.service.aggregates(3, reported).quiet)
    }

    @Test
    fun theReportShowsTheAggregatesWithoutPingingAnyone() = runBlocking {
        val e = Env()
        e.guild(1)
        e.seed(1)
        e.service.runOnce()
        val embed = e.sink.posted.single().second
        assertEquals("Weekly report", embed.title)
        assertEquals("2026-11-02 to 2026-11-08 (UTC)", embed.description)
        val fields = embed.fields.associate { it.name!! to it.value!! }
        assertEquals("Flagged messages: 3 (2 more than the week before)\nActed on: 2", fields["Scanner"])
        val actions = fields.getValue("Punishments")
        assertTrue(actions.startsWith("Total: 5 (4 more than the week before)"), actions)
        assertTrue("• Bans: 1" in actions && "• Warnings: 2" in actions && "• Kicks: 1" in actions && "• Timeouts: 1" in actions, actions)
        assertEquals("• <@10>: 3\n• <@11>: 1\n• PolarBot (scanner): 1", fields["By moderator"])
        assertEquals("2 (2 more than the week before)", fields["Notes added"])
        assertEquals("1 (1 more than the week before)", fields["Raids detected"])
        // Nothing but counts and mention syntax: no message content exists in these tables, and no raw user ids of members.
        assertTrue(embed.length <= MessageEmbed.EMBED_MAX_LENGTH_BOT)
    }

    @Test
    fun comparisonSaysLessAndSame() {
        val cur = WeekAggregates(net.polarsystems.polarbot.db.ScanCounts(2, 1), net.polarsystems.polarbot.db.ModActionSummary(listOf(ModActionKind.BAN to 2L), listOf(10L to 2L)), 3, 0)
        val prev = WeekAggregates(net.polarsystems.polarbot.db.ScanCounts(5, 1), net.polarsystems.polarbot.db.ModActionSummary(listOf(ModActionKind.BAN to 2L), listOf(10L to 2L)), 3, 1)
        val fields = weeklyReportEmbed(tr, Locale.EN, reported, sendTime, cur, prev, BOT).fields.associate { it.name!! to it.value!! }
        assertTrue("3 fewer than the week before" in fields.getValue("Scanner"))
        assertTrue("same as the week before" in fields.getValue("Punishments").lines().first())
        assertEquals("3 (same as the week before)", fields["Notes added"])
        assertEquals("0 (1 fewer than the week before)", fields["Raids detected"])
        val noPrevious = weeklyReportEmbed(tr, Locale.EN, reported, sendTime, cur, null, BOT).fields.associate { it.name!! to it.value!! }
        assertEquals("3", noPrevious["Notes added"])
    }

    @Test
    fun aQuietWeekStillPostsAShortReport() = runBlocking {
        val e = Env()
        e.guild(1)
        e.scan.recordScanFlag(1, reported - 1, acted = true) // only the week before had activity
        assertEquals(listOf(1L), e.service.runOnce())
        val embed = e.sink.posted.single().second
        assertEquals("Weekly report", embed.title)
        assertTrue(embed.fields.isEmpty())
        assertEquals("2026-11-02 to 2026-11-08 (UTC)\nA quiet week: no flagged messages, moderation actions, notes or raids.", embed.description)
    }

    @Test
    fun manyModeratorsAreSummedUpAndTheEmbedFits() {
        val kinds = ModActionKind.ALL.map { it to 9_999L }
        val mods = (1L..40L).map { (100_000_000_000_000_000L + it) to (50L - it) }
        val cur = WeekAggregates(net.polarsystems.polarbot.db.ScanCounts(9_999_999, 9_999_999), net.polarsystems.polarbot.db.ModActionSummary(kinds, mods), 9_999_999, 9_999_999)
        val embed = weeklyReportEmbed(tr, Locale.EN, reported, sendTime, cur, cur, BOT)
        val value = embed.fields.first { it.name == "By moderator" }.value!!
        assertEquals(REPORT_MODERATORS_SHOWN + 1, value.lines().size)
        assertTrue(value.lines().last().startsWith("And 35 more moderators: "), value)
        assertTrue(embed.length <= MessageEmbed.EMBED_MAX_LENGTH_BOT)
        assertNotNull(embed.timestamp)
    }
}
