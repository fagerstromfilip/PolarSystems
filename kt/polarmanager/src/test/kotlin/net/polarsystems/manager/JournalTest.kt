package net.polarsystems.manager

import kotlinx.coroutines.runBlocking
import net.polarsystems.manager.games.ControlException
import net.polarsystems.manager.games.JournalctlReader
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [JournalctlReader] against a stand-in script that records its arguments. */
class JournalTest {
    private fun fake(body: String): Pair<String, java.nio.file.Path> {
        val dir = Files.createTempDirectory("journal")
        val args = dir.resolve("args")
        val script = dir.resolve("journalctl")
        Files.writeString(script, "#!/bin/sh\nprintf '%s\\n' \"\$@\" > '$args'\n$body\n")
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
        return script.toString() to args
    }

    @Test
    fun runsAFixedArgvAndMasksAndCuts() = runBlocking {
        val (script, args) = fake("""printf 'one\npassword=hunter2\n'; head -c 3000 /dev/zero | tr '\0' 'x'; printf '\n'""")
        val lines = JournalctlReader(script).tail("polar-game@mc1.service", 3)
        assertEquals(listOf("-u", "polar-game@mc1.service", "-n", "3", "-o", "cat", "--no-pager"), Files.readAllLines(args))
        assertEquals(listOf("one", "password=[hidden]", "x".repeat(2000)), lines)
    }

    @Test
    fun ansiIsStrippedBeforeMasking() = runBlocking {
        val (script, _) = fake("printf '\\033[1mpassword\\033[0m: hunter2\\n'")
        assertEquals(listOf("password: [hidden]"), JournalctlReader(script).tail("polar-game@mc1.service", 1))
    }

    @Test
    fun keepsTheLastLinesOnly() = runBlocking {
        val (script, _) = fake("printf 'a\\nb\\nc\\nd\\n'")
        assertEquals(listOf("c", "d"), JournalctlReader(script).tail("polar-game@mc1.service", 2))
    }

    @Test
    fun refusesOtherUnitsAndFailures() {
        val (script, _) = fake("echo boom >&2; exit 1")
        val reader = JournalctlReader(script)
        for (unit in listOf("sshd.service", "polar-game@mc1", "polar-game@../x.service", "-u", "polarmanager.service")) {
            assertFailsWith<ControlException>(unit) { runBlocking { reader.tail(unit, 5) } }
        }
        val e = assertFailsWith<ControlException> { runBlocking { reader.tail("polar-game@mc1.service", 5) } }
        assertTrue("exit status" in e.message!!)
        assertFailsWith<ControlException> { runBlocking { JournalctlReader("/nonexistent/journalctl").tail("polar-game@mc1.service", 5) } }
    }

    @Test
    fun stopsAfterFiveSeconds() {
        val (script, _) = fake("sleep 30")
        val t0 = System.nanoTime()
        assertFailsWith<ControlException> { runBlocking { JournalctlReader(script).tail("polar-game@mc1.service", 5) } }
        assertTrue((System.nanoTime() - t0) / 1_000_000_000 < 10)
    }

    @Test
    fun overTheCapKeepsTheNewestLines() = runBlocking {
        val (script, _) = fake("seq 1 1500000")
        assertEquals(listOf("1499999", "1500000"), JournalctlReader(script).tail("polar-game@mc1.service", 2))
    }
}
