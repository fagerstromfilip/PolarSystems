package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class PrivacyTest {
    @TempDir
    lateinit var tmp: Path

    private fun action(guild: Long, target: Long, kind: ModActionKind, reason: String) =
        NewModAction(guild, 99, target, kind, reason)

    @Test
    fun myDataListsOnlyCallersRows() {
        val db = openTempDb(tmp)
        val repo = ModLogRepo(db)
        val me = 1L
        // Mine, in two guilds.
        repo.insertModAction(action(10, me, ModActionKind.BAN, "ban10"))
        repo.insertModAction(action(11, me, ModActionKind.TIMEOUT, "to11"))
        repo.recordWarning(action(11, me, ModActionKind.WARN, "warn11"))
        // Someone else's, including actions where I was the moderator.
        repo.insertModAction(action(10, 2, ModActionKind.KICK, "other"))
        repo.recordWarning(action(10, 2, ModActionKind.WARN, "otherwarn"))
        repo.insertModAction(action(12, 3, ModActionKind.BAN, "i-moderated").copy(moderator = me))
        repo.addWarning(12, 3, me, "i-warned")
        db.exec("UPDATE mod_actions SET created_at = 100 WHERE reason = 'ban10'")
        db.exec("UPDATE mod_actions SET created_at = 300 WHERE reason = 'to11'")
        db.exec("UPDATE warnings SET created_at = 200 WHERE reason = 'warn11'")
        db.exec("UPDATE mod_actions SET created_at = 200 WHERE reason = 'warn11'")

        val privacy = PrivacyRepo(db)
        val (total, rows) = privacy.myPunishments(me, MY_DATA_LIMIT)
        assertEquals(3, total, "the warning is counted once")
        assertEquals(
            listOf(
                listOf(11L, ModActionKind.TIMEOUT, "to11", 300L),
                listOf(11L, ModActionKind.WARN, "warn11", 200L),
                listOf(10L, ModActionKind.BAN, "ban10", 100L),
            ),
            rows.map { listOf(it.guild, it.kind, it.reason, it.createdAt) },
        )
        val (none, noRows) = privacy.myPunishments(77, MY_DATA_LIMIT)
        assertEquals(0 to 0, none.toInt() to noRows.size)
    }

    @Test
    fun myDataIsLimitedButCountsEverything() {
        val db = openTempDb(tmp)
        val repo = ModLogRepo(db)
        for (i in 0 until 20) {
            repo.insertModAction(action(10, 1, ModActionKind.KICK, "k$i"))
            repo.addWarning(11, 1, 99, "w$i")
        }
        val (total, rows) = PrivacyRepo(db).myPunishments(1, MY_DATA_LIMIT)
        assertEquals(40, total)
        assertEquals(MY_DATA_LIMIT, rows.size)
        assertEquals(true, rows.zipWithNext().all { (a, b) -> a.createdAt >= b.createdAt }, "newest first")
    }
}
