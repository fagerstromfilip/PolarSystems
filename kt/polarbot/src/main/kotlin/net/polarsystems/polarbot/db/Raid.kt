package net.polarsystems.polarbot.db

import java.sql.Connection

const val RAID_DEFAULT_JOINS = 10
const val RAID_DEFAULT_WINDOW_SECS = 60
val RAID_JOINS_RANGE = 2..100
val RAID_WINDOW_RANGE = 10..600

/** Raid events (join waves) are kept this long, for the weekly report. */
const val RAID_EVENT_RETENTION_SECS: Long = 30L * 24 * 60 * 60

/** `/raid settings`; defaults for a guild without a row. */
data class RaidSettings(
    val joins: Int = RAID_DEFAULT_JOINS,
    val windowSecs: Int = RAID_DEFAULT_WINDOW_SECS,
    val autoLock: Boolean = false,
)

/** A guild's raid mode while it is on. Whether the server is locked is [LocksRepo.serverLocked]. */
data class RaidState(val guild: Long, val startedAt: Long) // startedAt: the caller's unit; the raid service uses milliseconds

/** Raid settings (`guild_settings`), the active raid state (`raid_state`) and detected waves (`raid_events`), migration 0009. */
class RaidRepo(private val db: Db) {
    /** Missing row => defaults; writes nothing. */
    fun settings(guild: Long): RaidSettings = db.read { c ->
        c.queryOne(
            "SELECT raid_joins, raid_window_secs, raid_auto_lock FROM guild_settings WHERE guild_id = ?", guild,
        ) { RaidSettings(it.getInt(1), it.getInt(2), it.getLong(3) != 0L) }
    } ?: RaidSettings()

    /** Changes the given settings only (null: keep); upserts the row. Out-of-range values throw [IllegalArgumentException]. */
    fun updateSettings(guild: Long, joins: Int? = null, windowSecs: Int? = null, autoLock: Boolean? = null) {
        db.tx { updateSettings(it, guild, joins, windowSecs, autoLock) }
    }

    /** [updateSettings] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun updateSettings(c: Connection, guild: Long, joins: Int? = null, windowSecs: Int? = null, autoLock: Boolean? = null) {
        require(joins == null || joins in RAID_JOINS_RANGE) { "joins is ${RAID_JOINS_RANGE.first} to ${RAID_JOINS_RANGE.last}" }
        require(windowSecs == null || windowSecs in RAID_WINDOW_RANGE) {
            "the window is ${RAID_WINDOW_RANGE.first} to ${RAID_WINDOW_RANGE.last} seconds"
        }
        c.execute(
            """INSERT INTO guild_settings (guild_id, created_at) VALUES (?, ?)
               ON CONFLICT(guild_id) DO NOTHING""",
            guild, nowUnix(),
        )
        c.execute(
            """UPDATE guild_settings SET raid_joins = COALESCE(?, raid_joins),
                      raid_window_secs = COALESCE(?, raid_window_secs),
                      raid_auto_lock = COALESCE(?, raid_auto_lock)
               WHERE guild_id = ?""",
            joins, windowSecs, autoLock?.let { if (it) 1 else 0 }, guild,
        )
    }

    fun state(guild: Long): RaidState? = db.read { c ->
        c.queryOne("SELECT guild_id, started_at FROM raid_state WHERE guild_id = ?", guild, map = ::stateFromRow)
    }

    /** Every guild in raid mode (read at startup, so raid mode survives a restart). */
    fun activeRaids(): List<RaidState> = db.read { c ->
        c.queryList("SELECT guild_id, started_at FROM raid_state ORDER BY guild_id", map = ::stateFromRow)
    }

    /** Turns raid mode on; false when it already was (the first start is kept). */
    fun start(guild: Long, now: Long = nowUnix()): Boolean = db.tx { c ->
        c.execute("INSERT OR IGNORE INTO raid_state (guild_id, started_at) VALUES (?, ?)", guild, now) > 0
    }

    /** Turns raid mode off; returns the state it had, or null when it was not on. */
    fun end(guild: Long): RaidState? = db.tx { c ->
        val s = c.queryOne("SELECT guild_id, started_at FROM raid_state WHERE guild_id = ?", guild, map = ::stateFromRow)
        if (s != null) c.execute("DELETE FROM raid_state WHERE guild_id = ?", guild)
        s
    }

    /** Records a detected join wave of [joins] members (counts only, for the weekly report). */
    fun recordDetection(guild: Long, joins: Int, now: Long = nowUnix()) {
        require(joins >= 0) { "joins cannot be negative" }
        db.tx { c ->
            c.execute("INSERT INTO raid_events (guild_id, detected_at, joins) VALUES (?, ?, ?)", guild, now, joins)
        }
    }

    /** Waves detected in [guild] at or after unix second [since]. */
    fun detectionsSince(guild: Long, since: Long): Long = db.read { c ->
        c.queryOne("SELECT COUNT(*) FROM raid_events WHERE guild_id = ? AND detected_at >= ?", guild, since) { it.getLong(1) }!!
    }

    /** Waves detected in [guild] from unix second [from] (inclusive) to [to] (exclusive). */
    fun detectionsBetween(guild: Long, from: Long, to: Long): Long = db.read { c ->
        c.queryOne(
            "SELECT COUNT(*) FROM raid_events WHERE guild_id = ? AND detected_at >= ? AND detected_at < ?", guild, from, to,
        ) { it.getLong(1) }!!
    }

    /** Deletes events older than [RAID_EVENT_RETENTION_SECS]; returns the rows deleted. */
    fun purgeEvents(nowUnix: Long): Int = db.tx { c ->
        c.execute("DELETE FROM raid_events WHERE detected_at < ?", nowUnix - RAID_EVENT_RETENTION_SECS)
    }

    private fun stateFromRow(rs: java.sql.ResultSet) =
        RaidState(idFromDb(rs.getLong(1), "raid_state.guild_id"), rs.getLong(2))
}
