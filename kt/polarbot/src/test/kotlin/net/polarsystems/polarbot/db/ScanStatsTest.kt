package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class ScanStatsTest {
    @TempDir
    lateinit var tmp: Path

    private val daySecs = 86_400L

    /** 01:00 UTC on some day. */
    private val now = 1_800_000_000L - 1_800_000_000L % daySecs + 3_600

    private fun rows(db: Db) = db.count("SELECT COUNT(*) FROM scan_stats")

    @Test
    fun incrementsUpsertOneRowPerGuildDay() {
        val db = openTempDb(tmp)
        val repo = ScanStatsRepo(db)
        val g = 1L
        repo.recordScanFlag(g, now, false)
        repo.recordScanFlag(g, now + 60, true)
        repo.recordScanFlag(g, now + 120, true)
        assertEquals(1, rows(db))
        val s = repo.scanStats(g, now)
        assertEquals(ScanCounts(flagged = 3, acted = 2), s.today)
        assertEquals(s.today, s.week)
        // Nothing but the counters is stored.
        val row = db.read { c ->
            c.queryOne("SELECT guild_id, day, flagged, acted FROM scan_stats") { rs -> (1..4).map { rs.getLong(it) } }
        }
        assertEquals(listOf(1L, dayStart(now), 3L, 2L), row)
        assertEquals(4, db.count("SELECT COUNT(*) FROM pragma_table_info('scan_stats')"))
    }

    @Test
    fun todayAndWeekSums() {
        val db = openTempDb(tmp)
        val repo = ScanStatsRepo(db)
        val (g, other) = 1L to 2L
        // Today and each of the 8 days before: one flag each, acted on even days.
        for (d in 0L until 9L) repo.recordScanFlag(g, now - d * daySecs, d % 2 == 0L)
        // Yesterday 23:59:59 is not today.
        repo.recordScanFlag(g, dayStart(now) - 1, true)
        repo.recordScanFlag(other, now, true)
        val s = repo.scanStats(g, now)
        assertEquals(ScanCounts(1, 1), s.today)
        // Days 0..=6 plus the extra one yesterday; acted on days 0, 2, 4, 6 and the extra.
        assertEquals(ScanCounts(8, 5), s.week)
        assertEquals(ScanStats(), repo.scanStats(3, now))
    }

    @Test
    fun purgeDropsRowsOlderThan30Days() {
        val db = openTempDb(tmp)
        val repo = ScanStatsRepo(db)
        for (d in listOf(0L, 29L, 30L, 31L, 90L)) repo.recordScanFlag(1, now - d * daySecs, false)
        assertEquals(2, repo.purgeScanStats(now))
        assertEquals(3, rows(db))
        assertEquals(0, repo.purgeScanStats(now))
    }

    @Test
    fun deleteGuildRemovesItsCountersOnly() {
        val db = openTempDb(tmp)
        val repo = ScanStatsRepo(db)
        val (g, other) = 1L to 2L
        repo.recordScanFlag(g, now, true)
        repo.recordScanFlag(other, now, true)
        GuildsRepo(db).deleteGuild(g)
        assertEquals(ScanStats(), repo.scanStats(g, now))
        assertEquals(1, repo.scanStats(other, now).today.flagged)
    }
}
