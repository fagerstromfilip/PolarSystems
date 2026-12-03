package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModLogTest {
    @TempDir
    lateinit var tmp: Path

    private fun action(guild: Long, target: Long, kind: ModActionKind) =
        NewModAction(guild, 99, target, kind, "${kind.wire} $target")

    @Test
    fun modActionsNewestFirstAndFiltered() {
        val repo = ModLogRepo(openTempDb(tmp))
        val g = 10L
        val timeout = action(10, 2, ModActionKind.TIMEOUT).copy(duration = Duration.ofSeconds(600))
        val a = repo.insertModAction(action(10, 1, ModActionKind.WARN))
        val b = repo.insertModAction(timeout)
        val c = repo.insertModAction(action(10, 1, ModActionKind.BAN))
        repo.insertModAction(action(11, 1, ModActionKind.KICK))

        val all = repo.modActions(g, null, 25)
        assertEquals(listOf(c, b, a), all.map { it.id })
        assertEquals(ModActionKind.TIMEOUT, all[1].kind)
        assertEquals(Duration.ofSeconds(600), all[1].duration)
        assertEquals(99, all[1].moderator)
        assertEquals("timeout 2", all[1].reason)
        assertTrue(all[1].createdAt > 0)

        val t1 = repo.modActions(g, 1, 25)
        assertEquals(listOf(c, a), t1.map { it.id })
        assertTrue(t1.all { it.target == 1L })

        val latest = repo.modActions(g, null, 1)
        assertEquals(1, latest.size)
        assertEquals(c, latest[0].id)
        assertEquals(ModActionKind.BAN, latest[0].kind)

        assertEquals(1, repo.modActions(g, null, 0).size, "limit 0 clamps up to 1")
    }

    @Test
    fun warningsNewestFirst() {
        val repo = ModLogRepo(openTempDb(tmp))
        val g = 10L
        val first = repo.addWarning(g, 1, 99, "one")
        val second = repo.addWarning(g, 1, 99, "two")
        repo.addWarning(g, 2, 99, "other user")
        val w = repo.warnings(g, 1)
        assertEquals(listOf(second, first), w.map { it.id })
        assertEquals("two", w[0].reason)
    }

    @Test
    fun recordWarningWritesBothRows() {
        val repo = ModLogRepo(openTempDb(tmp))
        val (actionId, warningId) = repo.recordWarning(action(10, 1, ModActionKind.WARN))
        val actions = repo.modActions(10, 1, 25)
        assertEquals(1, actions.size)
        assertEquals(actionId, actions[0].id)
        assertEquals(ModActionKind.WARN, actions[0].kind)
        val warnings = repo.warnings(10, 1)
        assertEquals(1, warnings.size)
        assertEquals(warningId, warnings[0].id)
        assertEquals("warn 1", warnings[0].reason)
        assertEquals(99, warnings[0].moderator)
    }

    @Test
    fun recordWarningIsAtomic() {
        val db = openTempDb(tmp)
        db.exec("DROP TABLE warnings") // make the second insert fail
        assertFailsWith<Exception> { ModLogRepo(db).recordWarning(action(10, 1, ModActionKind.WARN)) }
        assertEquals(0, db.count("SELECT COUNT(*) FROM mod_actions"), "mod action must be rolled back")
    }

    @Test
    fun warningsAreLimitedAndCounted() {
        val repo = ModLogRepo(openTempDb(tmp))
        val g = 10L
        for (i in 0 until 30) repo.addWarning(g, 1, 99, "w$i")
        repo.addWarning(g, 2, 99, "other")
        val w = repo.warnings(g, 1)
        assertEquals(WARNINGS_LIMIT, w.size)
        assertEquals("w29", w[0].reason)
        assertEquals(30, repo.warningCount(g, 1))
        assertEquals(1, repo.warningCount(g, 2))
        assertEquals(0, repo.warningCount(g, 3))
    }

    @Test
    fun purgePunishmentHistory180Days() {
        val db = openTempDb(tmp)
        val repo = ModLogRepo(db)
        val now = 1_000_000_000L
        val day = 24 * 60 * 60L
        val g = 10L
        // Old rows (just over the window) and fresh rows (just inside it).
        repo.insertModAction(action(10, 1, ModActionKind.BAN))
        repo.addWarning(g, 1, 99, "old")
        db.exec("UPDATE mod_actions SET created_at = ?", now - PUNISHMENT_RETENTION_SECS - 1)
        db.exec("UPDATE warnings SET created_at = ?", now - PUNISHMENT_RETENTION_SECS - 1)
        repo.insertModAction(action(10, 1, ModActionKind.KICK))
        repo.addWarning(g, 1, 99, "fresh")
        db.exec("UPDATE mod_actions SET created_at = ? WHERE action = 'kick'", now - PUNISHMENT_RETENTION_SECS)
        db.exec("UPDATE warnings SET created_at = ? WHERE reason = 'fresh'", now - day)

        assertEquals(2, repo.purgePunishmentHistory(now))
        val actions = repo.modActions(g, null, 25)
        assertEquals(1, actions.size)
        assertEquals(ModActionKind.KICK, actions[0].kind)
        val warnings = repo.warnings(g, 1)
        assertEquals(1, warnings.size)
        assertEquals("fresh", warnings[0].reason)
        assertEquals(0, repo.purgePunishmentHistory(now), "idempotent")
    }

    @Test
    fun punishmentSummaryCountsRetentionWindowOnly() {
        val db = openTempDb(tmp)
        val repo = ModLogRepo(db)
        val now = 1_000_000_000L
        repo.insertModAction(action(10, 1, ModActionKind.BAN))
        repo.insertModAction(action(10, 1, ModActionKind.KICK))
        repo.insertModAction(action(10, 1, ModActionKind.KICK))
        repo.insertModAction(action(10, 1, ModActionKind.TIMEOUT))
        repo.insertModAction(action(10, 2, ModActionKind.BAN))
        repo.insertModAction(action(11, 1, ModActionKind.BAN))
        db.exec("UPDATE mod_actions SET created_at = ?", now - 10)
        db.exec("UPDATE mod_actions SET created_at = ? WHERE action = 'timeout'", now - PUNISHMENT_RETENTION_SECS - 1)
        val s = repo.punishmentSummary(10, 1, now, 2)
        assertEquals(listOf(ModActionKind.BAN to 1, ModActionKind.KICK to 2), s.counts)
        assertEquals(2, s.count(ModActionKind.KICK))
        assertEquals(0, s.count(ModActionKind.TIMEOUT))
        assertEquals(2, s.recent.size)
        assertTrue(s.recent.all { it.target == 1L && it.guild == 10L })
        assertEquals(PunishmentSummary(), repo.punishmentSummary(10, 77, now, 5))
    }

    @Test
    fun modActionKindWireForms() {
        assertEquals(
            listOf("ban", "unban", "kick", "timeout", "untimeout", "warn"),
            ModActionKind.ALL.map { it.asStr() },
        )
        for (k in ModActionKind.ALL) assertEquals(k, ModActionKind.parse(k.asStr()))
        assertNull(ModActionKind.parse("nope"))
    }
}
