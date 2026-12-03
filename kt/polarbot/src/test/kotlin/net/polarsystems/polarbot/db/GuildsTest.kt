package net.polarsystems.polarbot.db

import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuildsTest {
    @TempDir
    lateinit var tmp: Path

    private fun action(guild: Long, target: Long, kind: ModActionKind) =
        NewModAction(guild, 99, target, kind, "${kind.wire} $target")

    @Test
    fun defaultsForUnknownGuild() {
        val db = openTempDb(tmp)
        val s = GuildsRepo(db).settings(1)
        assertEquals(1, s.guildId)
        assertEquals(Locale.EN, s.locale)
        assertNull(s.logChannelId)
        assertEquals(0, db.count("SELECT COUNT(*) FROM guild_settings"), "reading defaults must not write")
    }

    @Test
    fun setAndGetSettings() {
        val repo = GuildsRepo(openTempDb(tmp))
        repo.setLogChannel(10, 20)
        assertEquals(20, repo.settings(10).logChannelId)
        assertEquals(Locale.EN, repo.settings(10).locale)
        repo.setLogChannel(10, null)
        assertNull(repo.settings(10).logChannelId)
    }

    @Test
    fun storedLocaleColumnIsIgnored() {
        val db = openTempDb(tmp)
        db.exec("INSERT INTO guild_settings (guild_id, locale, log_channel_id, created_at) VALUES (10, 'sv', 20, 0)")
        val s = GuildsRepo(db).settings(10)
        assertEquals(Locale.EN, s.locale)
        assertEquals(20, s.logChannelId)
    }

    @Test
    fun clearLogChannelOnlyIfMatching() {
        val repo = GuildsRepo(openTempDb(tmp))
        repo.setLogChannel(10, 1)
        assertFalse(repo.clearLogChannelIf(10, 2))
        assertEquals(1, repo.settings(10).logChannelId)
        assertTrue(repo.clearLogChannelIf(10, 1))
        assertNull(repo.settings(10).logChannelId)
        assertFalse(repo.clearLogChannelIf(77, 1), "unknown guild: nothing to clear")
    }

    @Test
    fun logLevelDefaultsRoundtripsAndValidates() {
        val db = openTempDb(tmp)
        val repo = GuildsRepo(db)
        val g = 42L
        assertEquals(DEFAULT_LOG_LEVEL, repo.settings(g).logLevel)
        // A row created by another setting gets the column default.
        repo.setLogChannel(g, 7)
        assertEquals(DEFAULT_LOG_LEVEL, repo.settings(g).logLevel)
        for (level in listOf(0, 7, MAX_LOG_LEVEL)) {
            repo.setLogLevel(g, level)
            val s = repo.settings(g)
            assertEquals(level, s.logLevel)
            assertEquals(7, s.logChannelId, "setting the level keeps the channel")
        }
        repo.setLogChannel(g, null)
        assertEquals(MAX_LOG_LEVEL, repo.settings(g).logLevel, "setting the channel keeps the level")
        // Out of range: rejected before the DB, and by the CHECK constraint.
        assertFailsWith<IllegalArgumentException> { repo.setLogLevel(g, MAX_LOG_LEVEL + 1) }
        assertFailsWith<SQLException> { db.exec("UPDATE guild_settings SET log_level = 11 WHERE guild_id = ?", g) }
        // A guild with only a level set has no channel; deleting the guild resets it.
        repo.setLogLevel(43, 0)
        val s = repo.settings(43)
        assertEquals(0 to null, s.logLevel to s.logChannelId)
        repo.deleteGuild(43)
        assertEquals(DEFAULT_LOG_LEVEL, repo.settings(43).logLevel)
    }

    @Test
    fun noticeSettingsAndAnnouncementsChannel() {
        val repo = GuildsRepo(openTempDb(tmp))
        repo.setLogChannel(3, 30)
        repo.setAnnouncementsChannel(1, 11)
        repo.setLogLevel(2, 0)
        // Setting one channel keeps the other.
        repo.setLogChannel(1, 10)
        val s = repo.settings(1)
        assertEquals(11, s.announcementsChannelId)
        assertEquals(10, s.logChannelId)
        assertEquals(
            listOf(
                NoticeSettings(1, 11, 10, DEFAULT_LOG_LEVEL),
                NoticeSettings(2, null, null, 0),
                NoticeSettings(3, null, 30, DEFAULT_LOG_LEVEL),
            ),
            repo.noticeSettings(),
        )
        // Clearing keeps the log channel; a guild without a row has none.
        repo.setAnnouncementsChannel(1, null)
        val after = repo.settings(1)
        assertNull(after.announcementsChannelId)
        assertEquals(10, after.logChannelId)
        assertNull(repo.settings(9).announcementsChannelId)
    }

    @Test
    fun noticeSettingsSkipsBadRows() {
        val db = openTempDb(tmp)
        db.exec("INSERT INTO guild_settings (guild_id, log_channel_id, created_at) VALUES (5, -3, 0)")
        db.exec("INSERT INTO guild_settings (guild_id, log_channel_id, created_at) VALUES (6, 60, 0)")
        assertEquals(listOf(6L), GuildsRepo(db).noticeSettings().map { it.guildId })
    }

    @Test
    fun deleteGuildRemovesEverythingButOtherGuilds() {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        val roles = RolesRepo(db)
        val modLog = ModLogRepo(db)
        val (g, other) = 10L to 11L
        for (guild in listOf(g, other)) {
            guilds.setLogChannel(guild, 5)
            roles.setRoleLevel(guild, 1, Level.MOD)
            modLog.insertModAction(action(guild, 1, ModActionKind.KICK))
            modLog.addWarning(guild, 1, 99, "spam")
        }
        guilds.deleteGuild(g)
        for (table in listOf("guild_settings", "role_levels", "mod_actions", "warnings")) {
            val sql = "SELECT COUNT(*) FROM $table WHERE guild_id = ?"
            assertEquals(0 to 1, db.count(sql, g).toInt() to db.count(sql, other).toInt(), "table $table")
        }
        assertNull(guilds.settings(g).logChannelId, "deleted guild falls back to defaults")
        assertEquals(1, modLog.warnings(other, 1).size)
    }

    @Test
    fun guildDeleteRemovesAllGuildData() {
        val db = openTempDb(tmp)
        val (g, other) = 10L to 11L
        // Every table that has a guild_id column, found from the schema so a new one cannot be forgotten.
        val tables = db.read { c ->
            c.queryList("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE '\\_%' ESCAPE '\\' AND name NOT LIKE 'sqlite_%'") { it.getString(1) }
        }.filter { t ->
            db.read { c -> c.queryList("SELECT name FROM pragma_table_info('$t')") { it.getString(1) } }.contains("guild_id")
        }
        assertEquals(GuildsRepo.GUILD_TABLES.toSet(), tables.toSet(), "GUILD_TABLES must list every guild-scoped table")
        for (guild in listOf(g, other)) {
            db.exec("INSERT INTO guild_settings (guild_id, log_channel_id, created_at) VALUES (?, 5, 0)", guild)
            db.exec("INSERT INTO role_levels (guild_id, role_id, level) VALUES (?, 1, 2)", guild)
            db.exec("INSERT INTO mod_actions (guild_id, moderator_id, target_id, action, created_at) VALUES (?, 9, 1, 'ban', 0)", guild)
            db.exec("INSERT INTO warnings (guild_id, user_id, moderator_id, reason, created_at) VALUES (?, 1, 9, 'x', 0)", guild)
            db.exec("INSERT INTO scan_settings (guild_id, updated_at) VALUES (?, 0)", guild)
            db.exec("INSERT INTO scan_channels (guild_id, channel_id, rule) VALUES (?, 1, 'monitor')", guild)
            db.exec("INSERT INTO scan_exempt_roles (guild_id, role_id) VALUES (?, 1)", guild)
            db.exec("INSERT INTO scan_domains (guild_id, domain, list) VALUES (?, 'a.com', 'allow')", guild)
            db.exec(
                "INSERT INTO guild_oauth (guild_id, encrypted_refresh_token, nonce, authorized_by, scope, updated_at) VALUES (?, x'00', x'000000000000000000000000', 1, 's', 0)",
                guild,
            )
            db.exec("INSERT INTO scan_stats (guild_id, day) VALUES (?, 0)", guild)
            db.exec("INSERT INTO raid_state (guild_id, started_at) VALUES (?, 0)", guild)
            db.exec("INSERT INTO raid_events (guild_id, detected_at, joins) VALUES (?, 0, 12)", guild)
            db.exec("INSERT INTO channel_locks (guild_id, channel_id, locked_at) VALUES (?, 1, 0)", guild)
            db.exec("INSERT INTO channel_lock_overwrites (guild_id, channel_id, target_id, target_type, had_overwrite) VALUES (?, 1, ?, 'role', 0)", guild, guild)
            db.exec("INSERT INTO mod_notes (guild_id, user_id, author_id, text, created_at) VALUES (?, 1, 9, 'n', 0)", guild)
            db.exec("INSERT INTO custom_phrases (guild_id, text, normalized, weight, created_at) VALUES (?, 'free nitro', 'free nitro', 3, 0)", guild)
            db.exec("INSERT INTO welcome_settings (guild_id, channel_id, message, enabled) VALUES (?, 5, 'hi', 1)", guild)
            db.exec("INSERT INTO role_menus (message_id, guild_id, channel_id, title, created_at) VALUES (?, ?, 5, 'Roles', 0)", guild, guild)
            db.exec("INSERT INTO role_menu_roles (message_id, guild_id, role_id, label, position) VALUES (?, ?, 1, 'A', 0)", guild, guild)
            db.exec("INSERT INTO tickets (guild_id, panel_channel_id, thread_id, opener_id, opened_at) VALUES (?, 5, ?, 1, 0)", guild, guild)
            db.exec("INSERT INTO game_channels (guild_id, game_id) VALUES (?, ?)", guild, "mc1")
            db.exec("INSERT INTO game_log_settings (guild_id, events) VALUES (?, 3)", guild)
            db.exec("INSERT INTO game_icons (guild_id, game_id, png) VALUES (?, 'mc1', x'89504e47')", guild)
            db.exec("INSERT INTO manager_links (link_id, guild_id, manager_name, token_sha256, caps, created_by, created_at) VALUES (?, ?, 'm', ?, 'chat', 1, 0)", "%016d".format(guild), guild, "a".repeat(64))
        }
        for (t in tables) assertEquals(1, db.count("SELECT COUNT(*) FROM $t WHERE guild_id = ?", g), "seeded $t")
        GuildsRepo(db).deleteGuild(g)
        for (t in tables) {
            assertEquals(0, db.count("SELECT COUNT(*) FROM $t WHERE guild_id = ?", g), "$t cleared")
            assertEquals(1, db.count("SELECT COUNT(*) FROM $t WHERE guild_id = ?", other), "$t of the other guild kept")
        }
    }

    @Test
    fun weeklyReportAndLogEverythingFlags() {
        val repo = GuildsRepo(openTempDb(tmp))
        val d = repo.settings(1)
        assertTrue(d.weeklyReport, "weekly report defaults to on")
        assertFalse(d.logEverything, "log everything defaults to off")
        repo.setWeeklyReport(1, false)
        repo.setLogEverything(1, true)
        repo.setLogChannel(1, 7) // other upserts keep the flags
        val s = repo.settings(1)
        assertFalse(s.weeklyReport)
        assertTrue(s.logEverything)
        assertEquals(7L, s.logChannelId)
        repo.setWeeklyReport(1, true)
        repo.setLogEverything(1, false)
        assertTrue(repo.settings(1).weeklyReport)
        assertFalse(repo.settings(1).logEverything)
        // A guild without a row defaults as well after the setter created it for another flag.
        repo.setLogEverything(2, true)
        assertTrue(repo.settings(2).weeklyReport)
    }

    @Test
    fun weeklyReportIsMarkedSentOncePerWeek() {
        val repo = GuildsRepo(openTempDb(tmp))
        // Unix day 0 (1970-01-01) was a Thursday, so a Monday 00:00 UTC is 4 days into a 7-day cycle:
        // weekStart(t) = t - floorMod(t - 4 days, 7 days) (Task 7 computes it this way).
        val t = 1_700_000_000L
        val week = t - Math.floorMod(t - 4 * 86_400L, 7 * 86_400L)
        assertEquals(java.time.DayOfWeek.MONDAY, java.time.Instant.ofEpochSecond(week).atZone(java.time.ZoneOffset.UTC).dayOfWeek)
        assertEquals(0L, week % 86_400L)
        assertNull(repo.weeklyReportLastSent(1))
        assertFalse(repo.markWeeklyReportSent(1, week), "no settings row: nothing to mark")
        repo.setWeeklyReport(1, true)
        assertNull(repo.weeklyReportLastSent(1))
        assertTrue(repo.markWeeklyReportSent(1, week))
        assertEquals(week, repo.weeklyReportLastSent(1))
        assertFalse(repo.markWeeklyReportSent(1, week), "the same week twice")
        assertFalse(repo.markWeeklyReportSent(1, week - 604_800), "an earlier week")
        assertTrue(repo.markWeeklyReportSent(1, week + 604_800))
        assertFailsWith<IllegalArgumentException> { repo.markWeeklyReportSent(1, -1) }
    }

    @Test
    fun largeSnowflakeRoundtrip() {
        val db = openTempDb(tmp)
        val big = 1_400_000_000_000_000_000L
        val guilds = GuildsRepo(db)
        guilds.setLogChannel(big, big + 1)
        val s = guilds.settings(big)
        assertEquals(big, s.guildId)
        assertEquals(big + 1, s.logChannelId)

        val roles = RolesRepo(db)
        roles.setRoleLevel(big, big + 2, Level.ADMIN)
        assertEquals(listOf((big + 2) to Level.ADMIN), roles.roleLevels(big))

        val modLog = ModLogRepo(db)
        val id = modLog.insertModAction(NewModAction(big, big + 3, big + 4, ModActionKind.BAN))
        val got = modLog.modActions(big, big + 4, 5)
        assertEquals(1, got.size)
        assertEquals(id, got[0].id)
        assertEquals(big, got[0].guild)
        assertEquals(big + 3, got[0].moderator)
        assertEquals(big + 4, got[0].target)
        assertNull(got[0].reason)

        modLog.addWarning(big, big + 4, big + 3, "x")
        val w = modLog.warnings(big, big + 4)
        assertEquals(big + 4, w[0].user)
        assertEquals(big + 3, w[0].moderator)
        assertEquals(big, w[0].guild)
    }
}
