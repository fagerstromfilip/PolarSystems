package net.polarsystems.polarbot.db

/** Days of scanner counters kept; older rows are purged by the hourly job (Rust `SCAN_STATS_RETENTION_DAYS`). */
const val SCAN_STATS_RETENTION_DAYS: Long = 30
private const val DAY_SECS: Long = 86_400

/** Unix seconds at 00:00 UTC of the day containing [unix] (Rust `day_start`). */
fun dayStart(unix: Long): Long = unix - Math.floorMod(unix, DAY_SECS)

/** Flagged and acted counts over some days. */
data class ScanCounts(val flagged: Long = 0, val acted: Long = 0)

/** Counters for `/scanner status`. */
data class ScanStats(
    /** The current UTC day (since 00:00 UTC). */
    val today: ScanCounts = ScanCounts(),
    /** The last 7 UTC days, today included. */
    val week: ScanCounts = ScanCounts(),
)

/**
 * Scanner counters for `/scanner status` (`scan_stats`, migration 0006; Rust `db/stats.rs`). Only aggregates
 * per guild per UTC day: how many messages were flagged and how many of those the scanner acted on. No user
 * ids, no content. A guild's rows are removed by `GuildsRepo.deleteGuild`.
 */
class ScanStatsRepo(private val db: Db) {
    /**
     * Counts one flagged message for [guild] on the UTC day of [now]; [acted] when the scanner deleted it
     * (and possibly punished the author).
     */
    fun recordScanFlag(guild: Long, now: Long, acted: Boolean) {
        db.tx { c ->
            c.execute(
                """INSERT INTO scan_stats (guild_id, day, flagged, acted) VALUES (?1, ?2, 1, ?3)
                   ON CONFLICT (guild_id, day)
                   DO UPDATE SET flagged = flagged + 1, acted = acted + excluded.acted""",
                guild, dayStart(now), if (acted) 1 else 0,
            )
        }
    }

    /** Today's and the last 7 days' counters for [guild]. */
    fun scanStats(guild: Long, now: Long): ScanStats {
        val today = dayStart(now)
        val weekStart = today - 6 * DAY_SECS
        val v = db.read { c ->
            c.queryOne(
                """SELECT COALESCE(SUM(CASE WHEN day = ?2 THEN flagged END), 0),
                          COALESCE(SUM(CASE WHEN day = ?2 THEN acted END), 0),
                          COALESCE(SUM(flagged), 0),
                          COALESCE(SUM(acted), 0)
                     FROM scan_stats
                    WHERE guild_id = ?1 AND day >= ?3 AND day <= ?2""",
                guild, today, weekStart,
            ) { rs -> LongArray(4) { rs.getLong(it + 1) } }!!
        }
        fun n(x: Long) = x.coerceAtLeast(0)
        return ScanStats(ScanCounts(n(v[0]), n(v[1])), ScanCounts(n(v[2]), n(v[3])))
    }

    /** Flagged and acted counts for [guild] over the UTC days from [fromDay] (inclusive) to [toDay] (exclusive), both day starts. */
    fun countsBetween(guild: Long, fromDay: Long, toDay: Long): ScanCounts = db.read { c ->
        c.queryOne(
            """SELECT COALESCE(SUM(flagged), 0), COALESCE(SUM(acted), 0)
                 FROM scan_stats WHERE guild_id = ?1 AND day >= ?2 AND day < ?3""",
            guild, fromDay, toDay,
        ) { rs -> ScanCounts(rs.getLong(1).coerceAtLeast(0), rs.getLong(2).coerceAtLeast(0)) }!!
    }

    /** Deletes counters older than [SCAN_STATS_RETENTION_DAYS]; returns the rows deleted. */
    fun purgeScanStats(nowUnix: Long): Int {
        val cutoff = dayStart(nowUnix) - SCAN_STATS_RETENTION_DAYS * DAY_SECS
        return db.tx { c -> c.execute("DELETE FROM scan_stats WHERE day < ?", cutoff) }
    }
}
