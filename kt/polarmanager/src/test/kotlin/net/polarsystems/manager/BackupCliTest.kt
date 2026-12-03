package net.polarsystems.manager

import net.polarsystems.manager.backup.readIndex
import net.polarsystems.manager.backup.runBackupCommand
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupCliTest {
    private val dir: Path = Files.createTempDirectory("bk")
    private val config = Config.fromToml(TEST_CONFIG.replace("[[games]]\nid = \"mc1\"", "[database]\npath = \"${dir.resolve("m.db")}\"\n\n[[games]]\nid = \"mc1\""))
    private val index = dir.resolve("index.txt")
    private val spool = dir.resolve("backup")
    private val status = Files.createDirectories(dir.resolve("status"))
    private val out = mutableListOf<String>()
    private val err = mutableListOf<String>()

    private fun run(vararg rest: String, yes: Boolean = false, interactive: Boolean = false, answer: String? = null) =
        runBackupCommand(rest.toList(), config, yes, out::add, err::add, { answer }, "cli:alice", interactive, index, spool, status, pollMs = 1, timeoutSecs = 1)

    private fun events() = Store.open(config.database.path).auditList(0, null, 50).map { it.action to it.detail }

    @Test
    fun listReadsTheIndexAndSkipsGarbage() {
        Files.writeString(index, "game-mc1\t20260102T000000Z\t2048\tabcdef0123456789\ngame-mc1\t20260101T000000Z\t1024\t00\nbad line\n../x\t20260101T000000Z\t1\t0\n")
        assertEquals(listOf("20260101T000000Z", "20260102T000000Z"), readIndex(index).map { it.ts })
        assertEquals(0, run("list", "game-mc1"))
        assertEquals(listOf("game-mc1\t20260101T000000Z\t1 KB\t00", "game-mc1\t20260102T000000Z\t2 KB\tabcdef012345"), out)
        out.clear(); assertEquals(0, run("list", "bot")); assertEquals(listOf("no backups yet"), out.map { it.substringBefore(" (") })
    }

    @Test
    fun nowWritesAFixedRequestAndFollowsTheStatus() {
        // the helper's status appears under the request's name: find it once the request exists
        val t = Thread { while (!Files.exists(spool) || Files.list(spool).noneMatch { it.fileName.toString().endsWith(".req") }) Thread.sleep(1); val n = Files.list(spool).filter { it.fileName.toString().endsWith(".req") }.findFirst().get().fileName.toString().removeSuffix(".req"); Files.writeString(status.resolve("$n.status"), "done\n") }
        t.start()
        assertEquals(0, runBackupCommand(listOf("now", "game-mc1"), config, false, out::add, err::add, { null }, "cli:alice", false, index, spool, status, pollMs = 1, timeoutSecs = 5))
        t.join()
        val req = Files.list(spool).filter { it.fileName.toString().endsWith(".req") }.findFirst().get()
        assertEquals("op=now\ntarget=game-mc1\nts=none\nactor=cli:alice\n", Files.readString(req))
        assertTrue(events().contains("backup_now" to "game-mc1"))
    }

    @Test
    fun badTargetsAndTimestampsNeverBecomeRequests() {
        for (bad in listOf(arrayOf("now", "../etc"), arrayOf("now", "game-X"), arrayOf("now", "a", "b"), arrayOf("restore", "bot"), arrayOf("restore", "bot", "yesterday"), arrayOf("restore", "game-a;b", "20260101T000000Z"), arrayOf("nope")))
            assertEquals(2, run(*bad, yes = true), bad.joinToString(" "))
        assertFalse(Files.exists(spool))
    }

    @Test
    fun restoreNeedsAnExistingBackupAndAConfirmation() {
        Files.writeString(index, "bot\t20260101T000000Z\t1\tab\n")
        assertEquals(1, run("restore", "bot", "20250101T000000Z", yes = true)); assertFalse(Files.exists(spool))
        assertEquals(2, run("restore", "bot", "20260101T000000Z")); assertFalse(Files.exists(spool)) // not interactive, no --yes
        assertEquals(1, run("restore", "bot", "20260101T000000Z", interactive = true, answer = "no")); assertFalse(Files.exists(spool))
        assertEquals(1, run("restore", "bot", "20260101T000000Z", interactive = true, answer = "yes")) // asked; the helper never answers here
        assertEquals("op=restore\ntarget=bot\nts=20260101T000000Z\nactor=cli:alice\n", Files.readString(Files.list(spool).findFirst().get()))
        assertTrue(events().contains("backup_restore" to "bot 20260101T000000Z"))
    }

    @Test
    fun theHelpersEventsLandInTheEventLog() {
        assertEquals(0, run("event", "alert", "manager", "backup", "skipped:", "low", "disk", "space"))
        assertEquals(2, run("event", "weird", "manager")); assertEquals(2, run("event", "ok", "../x"))
        assertEquals(listOf("backup_alert" to "manager: backup skipped: low disk space"), events())
    }
}
