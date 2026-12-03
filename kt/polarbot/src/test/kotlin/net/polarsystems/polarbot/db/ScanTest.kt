package net.polarsystems.polarbot.db

import net.polarsystems.polarbot.scanner.AnonOnly
import net.polarsystems.polarbot.scanner.AnonymizedText
import net.polarsystems.polarbot.scanner.ScanAction
import net.polarsystems.polarbot.scanner.decideAction
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScanTest {
    @TempDir
    lateinit var tmp: Path

    private val day = 24L * 60 * 60

    private fun action(guild: Long, target: Long, kind: ModActionKind, moderator: Long = 99) =
        NewModAction(guild, moderator, target, kind)

    /**
     * Moves rows written just now (real clock, > 2017) to [createdAt]; rows already moved into the tests'
     * fake past (around 2001) are left alone.
     */
    private fun Db.ageAll(table: String, createdAt: Long) {
        exec("UPDATE $table SET created_at = ? WHERE created_at > 1500000000", createdAt)
    }

    @Test
    fun scanSettingsDefaultAndRoundtrip() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        val g = 10L
        assertEquals(ScanSettings.defaults(g), repo.scanSettings(g))
        assertEquals(0, db.count("SELECT COUNT(*) FROM scan_settings"))

        val big = 1_400_000_000_000_000_000L
        val s = ScanSettings(
            guildId = g,
            enabled = false,
            logThreshold = 50,
            deleteThreshold = 50,
            punishThreshold = 100,
            punishAction = PunishAction.BAN,
            timeoutSecs = 60,
            hackedAction = HackedAction.DELETE,
            modRoleId = big,
            allowInvites = true,
            channelMode = ChannelMode.SELECTED,
            actionsEnabled = false,
            nsfwAction = NsfwAction.DELETE_TIMEOUT,
        )
        repo.updateScanSettings(s)
        assertEquals(s, repo.scanSettings(g))

        val s2 = ScanSettings.defaults(g).copy(modRoleId = null, timeoutSecs = TIMEOUT_SECS_RANGE.last)
        repo.updateScanSettings(s2)
        assertEquals(s2, repo.scanSettings(g))
        assertEquals(ScanSettings.defaults(11), repo.scanSettings(11))
    }

    @Test
    fun thresholdOrderEnforced() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        val g = 10L
        val base = ScanSettings.defaults(g)
        for ((log, delete, punish) in listOf(Triple(91, 90, 97), Triple(60, 98, 97), Triple(0, 90, 97), Triple(60, 90, 101))) {
            val s = base.copy(logThreshold = log, deleteThreshold = delete, punishThreshold = punish)
            assertFailsWith<IllegalArgumentException>("$log/$delete/$punish") { repo.updateScanSettings(s) }
        }
        for (timeout in listOf(0, 59, 2_419_201)) {
            assertFailsWith<IllegalArgumentException> { repo.updateScanSettings(base.copy(timeoutSecs = timeout)) }
        }
        assertEquals(0, db.count("SELECT COUNT(*) FROM scan_settings"))
        // The table enforces the same order even for raw writes.
        assertFailsWith<java.sql.SQLException> {
            db.exec("INSERT INTO scan_settings (guild_id, log_threshold, delete_threshold, updated_at) VALUES (10, 95, 90, 0)")
        }
        repo.updateScanSettings(base.copy(logThreshold = 1, deleteThreshold = 1, punishThreshold = 1))
    }

    @Test
    fun channelRulesSetReplaceRemove() {
        val repo = ScanRepo(openTempDb(tmp))
        val g = 10L
        repo.setChannelRule(g, 2, ChannelRule.EXEMPT)
        repo.setChannelRule(g, 1, ChannelRule.EXEMPT)
        repo.setChannelRule(g, 1, ChannelRule.MONITOR)
        repo.setChannelRule(11, 3, ChannelRule.MONITOR)
        assertEquals(listOf(1L to ChannelRule.MONITOR, 2L to ChannelRule.EXEMPT), repo.channelRules(g))
        repo.setChannelRule(g, 2, null)
        repo.setChannelRule(g, 9, null)
        assertEquals(listOf(1L to ChannelRule.MONITOR), repo.channelRules(g))
    }

    @Test
    fun corruptChannelRuleRowsAreSkipped() {
        val db = openTempDb(tmp)
        db.exec("INSERT INTO scan_channels (guild_id, channel_id, rule) VALUES (10, 0, 'exempt')")
        db.exec("INSERT INTO scan_channels (guild_id, channel_id, rule) VALUES (10, 4, 'monitor')")
        assertEquals(listOf(4L to ChannelRule.MONITOR), ScanRepo(db).channelRules(10))
    }

    @Test
    fun exemptRolesAddIdempotentRemove() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        val g = 10L
        repo.setExemptRole(g, 5, true)
        repo.setExemptRole(g, 5, true)
        repo.setExemptRole(g, 4, true)
        repo.setExemptRole(11, 6, true)
        assertEquals(listOf(4L, 5L), repo.exemptRoles(g))
        repo.setExemptRole(g, 5, false)
        repo.setExemptRole(g, 7, false)
        assertEquals(listOf(4L), repo.exemptRoles(g))
        // A corrupt row is skipped, not fatal.
        db.exec("INSERT INTO scan_exempt_roles (guild_id, role_id) VALUES (10, 0)")
        assertEquals(listOf(4L), repo.exemptRoles(g))
    }

    @Test
    fun domainsAllowBlockMoveAndUnlist() {
        val repo = ScanRepo(openTempDb(tmp))
        val g = 10L
        repo.setDomain(g, "example.com", DomainList.ALLOW)
        repo.setDomain(g, "evil.example", DomainList.BLOCK)
        repo.setDomain(g, "xn--dscord-6ve.com", DomainList.BLOCK)
        repo.setDomain(11, "other.example", DomainList.BLOCK)
        var (allow, block) = repo.domains(g)
        assertEquals(setOf("example.com"), allow)
        assertEquals(setOf("evil.example", "xn--dscord-6ve.com"), block)

        // Moving between lists replaces the entry.
        repo.setDomain(g, "example.com", DomainList.BLOCK)
        repo.setDomain(g, "evil.example", null)
        repo.domains(g).let { allow = it.first; block = it.second }
        assertTrue(allow.isEmpty())
        assertEquals(setOf("example.com", "xn--dscord-6ve.com"), block)

        for (bad in listOf("", "Example.com", "nodot", ".a.com", "a.com.", "a b.com", "dіscord.com")) {
            assertFailsWith<IllegalArgumentException>("\"$bad\"") { repo.setDomain(g, bad, DomainList.ALLOW) }
        }
        assertFailsWith<IllegalArgumentException> { repo.setDomain(g, "a".repeat(250) + ".com", DomainList.ALLOW) }
    }

    @Test
    fun badDomainRowCanAlwaysBeUnlisted() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        db.exec("INSERT INTO scan_domains (guild_id, domain, list) VALUES (10, 'Bad Domain', 'block')")
        repo.setDomain(10, "Bad Domain", null)
        assertEquals(0, db.count("SELECT COUNT(*) FROM scan_domains"))
    }

    @Test
    fun trainingExampleIsTruncatedAndValidated() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        val id = repo.insertTrainingExample(anonymized("hi [user], [name] here: https://evil.example/[path]"), "scam", TrainingVerdict.VIOLATION)
        val text = db.read { c -> c.queryOne("SELECT text FROM training_examples WHERE id = ?", id) { it.getString(1) } }
        assertEquals("hi [user], [name] here: https://evil.example/[path]", text)

        val long = "é".repeat(TRAINING_TEXT_MAX + 500)
        val id2 = repo.insertTrainingExample(anonymized(long), "spam", TrainingVerdict.OK)
        assertEquals(TRAINING_TEXT_MAX.toLong(), db.count("SELECT length(text) FROM training_examples WHERE id = ?", id2))

        // Characters outside the BMP count once, never cut in half.
        val astral = "😀".repeat(TRAINING_TEXT_MAX + 5)
        val id3 = repo.insertTrainingExample(anonymized(astral), "spam", TrainingVerdict.OK)
        assertEquals(TRAINING_TEXT_MAX.toLong(), db.count("SELECT length(text) FROM training_examples WHERE id = ?", id3))

        for (bad in listOf("", "Scam", "sc am", "a".repeat(33))) {
            assertFailsWith<IllegalArgumentException> { repo.insertTrainingExample(anonymized("x"), bad, TrainingVerdict.OK) }
        }
    }

    @Test
    fun existingGuildsStartLogOnlyNewGuildsGetDefaults() {
        val path = tmp.resolve("legacy.db")
        DriverManager.getConnection("jdbc:sqlite:$path").use { c ->
            Migrator.run(c, Migrator.load().filter { it.version <= 1 })
            c.createStatement().use { it.execute("INSERT INTO guild_settings (guild_id, created_at) VALUES (7, 0)") }
        }
        val db = Db.open(path) // runs the remaining migrations
        val repo = ScanRepo(db)

        val existing = repo.scanSettings(7)
        assertEquals(ScanSettings.defaults(7).copy(actionsEnabled = false, nsfwAction = NsfwAction.LOG), existing)
        // Log-only: logged from 60, but no action at any score, not even for a burst.
        assertNull(decideAction(59, false, existing))
        for (score in listOf(60, 90, 97, 100)) {
            for (hacked in listOf(false, true)) {
                assertEquals(ScanAction.LOG, decideAction(score, hacked, existing), "$score $hacked")
            }
        }

        val fresh = repo.scanSettings(8)
        assertEquals(ScanSettings.defaults(8), fresh)
        assertTrue(fresh.actionsEnabled)
        assertEquals(NsfwAction.DELETE, fresh.nsfwAction)
        assertEquals(ScanAction.TIMEOUT, decideAction(97, false, fresh))
        assertEquals(ScanAction.HACKED, decideAction(60, true, fresh))

        // `/scanner actions enabled:true` turns them on.
        repo.updateScanSettings(existing.copy(actionsEnabled = true))
        assertTrue(repo.scanSettings(7).actionsEnabled)
    }

    @Test
    fun trainingExampleKeepsOnlyTheDay() {
        val db = openTempDb(tmp)
        val id = ScanRepo(db).insertTrainingExample(anonymized("hi"), "scam", TrainingVerdict.OK)
        val at = db.count("SELECT created_at FROM training_examples WHERE id = ?", id)
        assertEquals(0, at % 86_400)
        assertTrue(nowUnix() - at < 86_400)
        assertEquals(86_400L * 3, dayStart(86_400L * 3 + 5))
        assertEquals(-86_400L, dayStart(-1))
        // The table refuses an exact time.
        assertFailsWith<java.sql.SQLException> {
            db.exec("INSERT INTO training_examples (text, category, verdict, created_at) VALUES ('x', 'scam', 'ok', 86401)")
        }
    }

    @Test
    fun trainingRowsHaveNoIdentityColumns() {
        val columns = openTempDb(tmp).read { c ->
            c.queryList("SELECT name FROM pragma_table_info('training_examples')") { it.getString(1) }
        }
        assertEquals(listOf("id", "text", "category", "verdict", "created_at"), columns)
        assertFalse(columns.any { "guild" in it || "user" in it || "author" in it })
    }

    @Test
    fun exportDeletesRows() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        val a = repo.insertTrainingExample(anonymized("one"), "scam", TrainingVerdict.VIOLATION)
        val b = repo.insertTrainingExample(anonymized("two"), "spam", TrainingVerdict.OK)
        val exported = repo.exportTrainingExamples()
        assertEquals(listOf(a, b), exported.map { it.id })
        assertEquals("one", exported[0].text)
        assertEquals("scam", exported[0].category)
        assertEquals(TrainingVerdict.VIOLATION, exported[0].verdict)
        assertEquals(TrainingVerdict.OK, exported[1].verdict)
        assertTrue(exported[1].createdAt > 0)
        assertEquals(0, db.count("SELECT COUNT(*) FROM training_examples"))
        assertTrue(repo.exportTrainingExamples().isEmpty())

        // Ids are never reused, so a later export can't be confused with an earlier one.
        val c = repo.insertTrainingExample(anonymized("three"), "scam", TrainingVerdict.OK)
        assertTrue(c > b)
    }

    @Test
    fun failedExportWriteKeepsRows() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        repo.insertTrainingExample(anonymized("one"), "scam", TrainingVerdict.VIOLATION)
        assertFailsWith<IOException> {
            repo.exportTrainingExamplesWith { rows ->
                assertEquals(1, rows.size)
                throw IOException("disk full")
            }
        }
        assertEquals(1, db.count("SELECT COUNT(*) FROM training_examples"))
    }

    @Test
    fun purgePunishmentHistory180Days() {
        val db = openTempDb(tmp)
        val log = ModLogRepo(db)
        val now = 1_000_000_000L
        val g = 10L
        // Old rows (just over the window) and fresh rows (just inside it).
        log.insertModAction(action(10, 1, ModActionKind.BAN))
        log.addWarning(g, 1, 99, "old")
        db.ageAll("mod_actions", now - PUNISHMENT_RETENTION_SECS - 1)
        db.ageAll("warnings", now - PUNISHMENT_RETENTION_SECS - 1)
        log.insertModAction(action(10, 1, ModActionKind.KICK))
        log.addWarning(g, 1, 99, "fresh")
        db.ageAll("mod_actions", now - PUNISHMENT_RETENTION_SECS)
        db.ageAll("warnings", now - day)

        assertEquals(2, log.purgePunishmentHistory(now))
        val actions = log.modActions(g, null, 25)
        assertEquals(1, actions.size)
        assertEquals(ModActionKind.KICK, actions[0].kind)
        val warnings = log.warnings(g, 1)
        assertEquals(1, warnings.size)
        assertEquals("fresh", warnings[0].reason)
        // Idempotent.
        assertEquals(0, log.purgePunishmentHistory(now))
    }

    @Test
    fun deleteScannerActionRemovesOnlyTheCardsRow() {
        val db = openTempDb(tmp)
        val log = ModLogRepo(db)
        val repo = ScanRepo(db)
        val (g, bot, user) = Triple(10L, 99L, 1L)
        val cardAt = 1_000_000_000L
        // The card's row (2 s before the card), an older scanner timeout of the same user, a manual timeout by
        // a human mod at the same time and a scanner ban.
        val ids = listOf(
            Triple(99L, ModActionKind.TIMEOUT, cardAt - 2),
            Triple(99L, ModActionKind.TIMEOUT, cardAt - 200),
            Triple(7L, ModActionKind.TIMEOUT, cardAt - 2),
            Triple(99L, ModActionKind.BAN, cardAt - 1),
        ).map { (moderator, kind, at) ->
            log.insertModAction(action(10, 1, kind, moderator)).also {
                db.exec("UPDATE mod_actions SET created_at = ? WHERE id = ?", at, it)
            }
        }
        fun remaining() = db.read { c -> c.queryList("SELECT id FROM mod_actions ORDER BY id") { it.getLong(1) } }
        fun del(guild: Long, target: Long, kind: ModActionKind, at: Long) =
            repo.deleteScannerAction(guild, bot, target, kind, at, 300)

        // Wrong user, wrong guild, wrong kind, outside the window: nothing.
        assertFalse(del(10, 2, ModActionKind.TIMEOUT, cardAt))
        assertFalse(del(11, 1, ModActionKind.TIMEOUT, cardAt))
        assertFalse(del(10, 1, ModActionKind.KICK, cardAt))
        assertFalse(del(10, 1, ModActionKind.TIMEOUT, cardAt + 10_000))
        assertEquals(4, remaining().size)

        // The closest scanner timeout goes; the human mod's row and the ban stay.
        assertTrue(del(10, 1, ModActionKind.TIMEOUT, cardAt))
        assertEquals(listOf(ids[1], ids[2], ids[3]), remaining())
        assertEquals(3, repo.recentPunishments(g, user, cardAt))
        // A second press removes the next closest one within the window, then nothing.
        assertTrue(del(10, 1, ModActionKind.TIMEOUT, cardAt))
        assertFalse(del(10, 1, ModActionKind.TIMEOUT, cardAt))
        assertEquals(listOf(ids[2], ids[3]), remaining())
    }

    @Test
    fun recentPunishmentsCountsOnlyWindow() {
        val db = openTempDb(tmp)
        val log = ModLogRepo(db)
        val repo = ScanRepo(db)
        val now = 1_000_000_000L
        val (g, user) = 10L to 1L
        // Too old.
        log.insertModAction(action(10, 1, ModActionKind.BAN))
        log.addWarning(g, user, 99, "old")
        db.ageAll("mod_actions", now - PUNISHMENT_RETENTION_SECS - 1)
        db.ageAll("warnings", now - PUNISHMENT_RETENTION_SECS - 1)
        // In the window: ban, kick, timeout and one /warn (mod action + warning row).
        for (kind in listOf(ModActionKind.BAN, ModActionKind.KICK, ModActionKind.TIMEOUT)) {
            log.insertModAction(action(10, 1, kind))
        }
        log.recordWarning(action(10, 1, ModActionKind.WARN))
        // Not punishments, other users, other guilds.
        log.insertModAction(action(10, 1, ModActionKind.UNBAN))
        log.insertModAction(action(10, 1, ModActionKind.UNTIMEOUT))
        log.insertModAction(action(10, 2, ModActionKind.BAN))
        log.insertModAction(action(11, 1, ModActionKind.BAN))
        log.addWarning(11, user, 99, "elsewhere")
        db.ageAll("mod_actions", now - day)
        db.ageAll("warnings", now - day)

        assertEquals(4, repo.recentPunishments(g, user, now))
        assertEquals(1, repo.recentPunishments(g, 2, now))
        assertEquals(0, repo.recentPunishments(g, 3, now))
        // Later, everything has aged out.
        assertEquals(0, repo.recentPunishments(g, user, now + PUNISHMENT_RETENTION_SECS))
    }

    @Test
    fun deleteGuildIncludesScanTables() {
        val db = openTempDb(tmp)
        val repo = ScanRepo(db)
        val (g, other) = 10L to 11L
        for (guild in listOf(g, other)) {
            repo.updateScanSettings(ScanSettings.defaults(guild).copy(enabled = false))
            repo.setChannelRule(guild, 1, ChannelRule.EXEMPT)
            repo.setExemptRole(guild, 2, true)
            repo.setDomain(guild, "example.com", DomainList.BLOCK)
        }
        repo.insertTrainingExample(anonymized("text"), "scam", TrainingVerdict.OK)
        GuildsRepo(db).deleteGuild(g)

        assertEquals(ScanSettings.defaults(g), repo.scanSettings(g))
        assertTrue(repo.channelRules(g).isEmpty())
        assertTrue(repo.exemptRoles(g).isEmpty())
        val (allow, block) = repo.domains(g)
        assertTrue(allow.isEmpty() && block.isEmpty())

        assertFalse(repo.scanSettings(other).enabled)
        assertEquals(1, repo.channelRules(other).size)
        assertEquals(1, repo.exemptRoles(other).size)
        assertEquals(1, repo.domains(other).second.size)
        assertEquals(1, db.count("SELECT COUNT(*) FROM training_examples"))
    }

    @Test
    fun retentionIndexesExist() {
        val names = openTempDb(tmp).read { c ->
            c.queryList("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE '%created_at'") { it.getString(1) }
        }
        assertTrue("mod_actions_created_at" in names)
        assertTrue("warnings_created_at" in names)
    }
}

/** Test-only path to a stored value (the repo's tests check storage, not anonymisation). */
@OptIn(AnonOnly::class)
private fun anonymized(s: String) = AnonymizedText.wrap(s)
