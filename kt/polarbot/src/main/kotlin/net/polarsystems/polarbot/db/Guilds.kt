package net.polarsystems.polarbot.db

import net.polarsystems.i18n.Locale
import java.sql.Connection
import org.slf4j.LoggerFactory

/** Log level of a guild without a stored one. */
const val DEFAULT_LOG_LEVEL = 2

/** Highest log level. */
const val MAX_LOG_LEVEL = 10

data class GuildSettings(
    val guildId: Long,
    /** Always [Locale.EN]: the bot is English-only; the `locale` column is kept but ignored. */
    val locale: Locale,
    val logChannelId: Long?,
    /** 0..=[MAX_LOG_LEVEL]; [DEFAULT_LOG_LEVEL] without a row. */
    val logLevel: Int,
    /** Staff announcements channel for update notices; `null`: auto-detected, else the log channel. */
    val announcementsChannelId: Long?,
    /** `/config weekly-report`: post the Monday report in the log channel (default on). */
    val weeklyReport: Boolean = true,
    /** `/config log-everything`: log level 10 plus the extras level 10 does not cover (default off). */
    val logEverything: Boolean = false,
)

/** The level that counts: [MAX_LOG_LEVEL] with `/config log-everything`, whatever the stored one. */
val GuildSettings.effectiveLogLevel: Int get() = if (logEverything) MAX_LOG_LEVEL else logLevel

/** One guild's stored channels for the update notice. */
data class NoticeSettings(
    val guildId: Long,
    val announcementsChannelId: Long?,
    val logChannelId: Long?,
    val logLevel: Int,
)

class GuildsRepo(private val db: Db) {
    private val log = LoggerFactory.getLogger(GuildsRepo::class.java)

    /** Missing row => defaults (no channel); writes nothing. */
    fun settings(guild: Long): GuildSettings {
        data class Row(
            val channel: Long?, val level: Long, val announcements: Long?,
            val weeklyReport: Boolean, val logEverything: Boolean,
        )
        val row = db.read { c ->
            c.queryOne(
                """SELECT log_channel_id, log_level, announcements_channel_id, weekly_report, log_everything
                   FROM guild_settings WHERE guild_id = ?""",
                guild,
            ) { Row(it.longOrNull(1), it.getLong(2), it.longOrNull(3), it.getLong(4) != 0L, it.getLong(5) != 0L) }
        } ?: Row(null, DEFAULT_LOG_LEVEL.toLong(), null, true, false)
        val channel = row.channel?.let { idFromDb(it, "guild_settings.log_channel_id") }
        val announcements = row.announcements?.let { idFromDb(it, "guild_settings.announcements_channel_id") }
        // The column has a CHECK constraint; a bad value must still not break every command in the guild.
        val level = if (row.level in 0..MAX_LOG_LEVEL) {
            row.level.toInt()
        } else {
            log.warn("invalid stored log level; using the default guild={} level={}", guild, row.level)
            DEFAULT_LOG_LEVEL
        }
        return GuildSettings(guild, Locale.EN, channel, level, announcements, row.weeklyReport, row.logEverything)
    }

    /** Sets (or with `null` clears) the staff announcements channel; upserts the row. */
    fun setAnnouncementsChannel(guild: Long, channel: Long?) {
        db.tx { setAnnouncementsChannel(it, guild, channel) }
    }

    /** [setAnnouncementsChannel] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun setAnnouncementsChannel(c: Connection, guild: Long, channel: Long?) {
        c.execute(
            """INSERT INTO guild_settings (guild_id, announcements_channel_id, created_at)
               VALUES (?, ?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET announcements_channel_id = excluded.announcements_channel_id""",
            guild, channel, nowUnix(),
        )
    }

    /** `/config weekly-report`; upserts the row. */
    fun setWeeklyReport(guild: Long, on: Boolean) {
        db.tx { setWeeklyReport(it, guild, on) }
    }

    /** [setWeeklyReport] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun setWeeklyReport(c: Connection, guild: Long, on: Boolean) {
        c.execute(
            """INSERT INTO guild_settings (guild_id, weekly_report, created_at) VALUES (?, ?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET weekly_report = excluded.weekly_report""",
            guild, if (on) 1 else 0, nowUnix(),
        )
    }

    /** Start (Monday 00:00 UTC, unix seconds) of the last week a report was posted for; `null`: never. */
    fun weeklyReportLastSent(guild: Long): Long? = db.read { c ->
        c.queryOne("SELECT weekly_report_last_sent FROM guild_settings WHERE guild_id = ?", guild) { it.longOrNull(1) }
    }

    /**
     * Marks the report of the week starting at [weekStart] (Monday 00:00 UTC in unix seconds; the caller computes it) as sent. Returns false (writing nothing) when that week or a
     * later one is already marked or the guild has no settings row, so one week is posted at most once.
     */
    fun markWeeklyReportSent(guild: Long, weekStart: Long): Boolean {
        require(weekStart >= 0) { "weekStart cannot be negative" }
        return db.tx { c ->
            c.execute(
                """UPDATE guild_settings SET weekly_report_last_sent = ?
                   WHERE guild_id = ? AND (weekly_report_last_sent IS NULL OR weekly_report_last_sent < ?)""",
                weekStart, guild, weekStart,
            ) > 0
        }
    }

    /**
     * Guilds that should get the report for the week starting [week] (Monday 00:00 UTC): weekly report on, a log channel,
     * log level 1 or higher (log everything counts as 10), and no report for that week or a later one sent yet. Ordered by guild id.
     */
    fun weeklyReportCandidates(week: Long): List<Long> {
        val rows = db.read { c ->
            c.queryList(
                """SELECT guild_id FROM guild_settings
                   WHERE weekly_report = 1 AND log_channel_id IS NOT NULL AND (log_level >= 1 OR log_everything = 1)
                     AND (weekly_report_last_sent IS NULL OR weekly_report_last_sent < ?)
                   ORDER BY guild_id""",
                week,
            ) { it.getLong(1) }
        }
        return rows.mapNotNull { runCatching { idFromDb(it, "guild_settings.guild_id") }.getOrNull() }
    }

    /** `/config log-everything`; upserts the row. */
    fun setLogEverything(guild: Long, on: Boolean) {
        db.tx { setLogEverything(it, guild, on) }
    }

    /** [setLogEverything] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun setLogEverything(c: Connection, guild: Long, on: Boolean) {
        c.execute(
            """INSERT INTO guild_settings (guild_id, log_everything, created_at) VALUES (?, ?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET log_everything = excluded.log_everything""",
            guild, if (on) 1 else 0, nowUnix(),
        )
    }

    /** Every stored guild's notice channels, ordered by guild id; a row with a bad id is skipped (logged). */
    fun noticeSettings(): List<NoticeSettings> {
        data class Row(val guild: Long, val announcements: Long?, val channel: Long?, val level: Long)
        val rows = db.read { c ->
            c.queryList(
                """SELECT guild_id, announcements_channel_id, log_channel_id, log_level
                   FROM guild_settings ORDER BY guild_id""",
            ) { Row(it.getLong(1), it.longOrNull(2), it.longOrNull(3), it.getLong(4)) }
        }
        return rows.mapNotNull { r ->
            try {
                NoticeSettings(
                    idFromDb(r.guild, "guild_settings.guild_id"),
                    r.announcements?.let { idFromDb(it, "guild_settings.announcements_channel_id") },
                    r.channel?.let { idFromDb(it, "guild_settings.log_channel_id") },
                    if (r.level in 0..255) r.level.toInt() else DEFAULT_LOG_LEVEL,
                )
            } catch (e: CorruptRowException) {
                log.warn("skipping invalid guild_settings row: {}", e.message)
                null
            }
        }
    }

    /** Stores the guild's log level (0..=[MAX_LOG_LEVEL]); upserts the settings row. */
    fun setLogLevel(guild: Long, level: Int) {
        db.tx { setLogLevel(it, guild, level) }
    }

    /** [setLogLevel] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun setLogLevel(c: Connection, guild: Long, level: Int) {
        require(level in 0..MAX_LOG_LEVEL) { "log level $level is above $MAX_LOG_LEVEL" }
        c.execute(
            """INSERT INTO guild_settings (guild_id, log_level, created_at) VALUES (?, ?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET log_level = excluded.log_level""",
            guild, level, nowUnix(),
        )
    }

    fun setLogChannel(guild: Long, channel: Long?) {
        db.tx { setLogChannel(it, guild, channel) }
    }

    /** [setLogChannel] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun setLogChannel(c: Connection, guild: Long, channel: Long?) {
        c.execute(
            """INSERT INTO guild_settings (guild_id, log_channel_id, created_at) VALUES (?, ?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET log_channel_id = excluded.log_channel_id""",
            guild, channel, nowUnix(),
        )
    }

    /** Clears the log channel only if it currently equals [channel]. Returns whether it cleared. */
    fun clearLogChannelIf(guild: Long, channel: Long): Boolean = db.tx { c ->
        c.execute(
            "UPDATE guild_settings SET log_channel_id = NULL WHERE guild_id = ? AND log_channel_id = ?",
            guild, channel,
        ) > 0
    }

    /** Deletes the guild's rows from every guild-scoped table in one transaction. */
    fun deleteGuild(guild: Long) {
        db.tx { c ->
            for (table in GUILD_TABLES) c.execute("DELETE FROM $table WHERE guild_id = ?", guild)
        }
    }

    companion object {
        /** Every table with a `guild_id` column (`training_examples` has none, by design). */
        val GUILD_TABLES = listOf(
            "guild_settings", "role_levels", "mod_actions", "warnings",
            "scan_settings", "scan_channels", "scan_exempt_roles", "scan_domains",
            "guild_oauth", "scan_stats", "raid_state", "raid_events", "channel_locks", "channel_lock_overwrites", "mod_notes", "custom_phrases",
            "welcome_settings", "role_menus", "role_menu_roles", "tickets", "game_channels", "manager_links", "game_log_settings", "game_icons",
        )
    }
}
