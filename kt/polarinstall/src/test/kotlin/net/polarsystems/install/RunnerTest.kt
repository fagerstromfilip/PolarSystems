package net.polarsystems.install

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RunnerTest {
    private val stage = Paths.get("/stage")
    private val tokenStep = Step("t", listOf("x", "--token-file", TOKEN_PLACEHOLDER), true)
    private val plain = Step("p", listOf("y"), false)

    private object NoListener : FlowListener

    @Test
    fun tokenPassedAsFileNotArgvContent() {
        val calls = mutableListOf<List<String>>()
        var content = ""
        var mode = ""
        var dirMode = ""
        val code = Runner(Sums(emptyMap())) { cmd, dir ->
            calls += cmd
            assertEquals(stage, dir)
            if (cmd.size < 3) return@Runner 0
            val f = Paths.get(cmd[2])
            content = Files.readString(f)
            mode = PosixFilePermissions.toString(Files.getPosixFilePermissions(f))
            dirMode = PosixFilePermissions.toString(Files.getPosixFilePermissions(f.parent))
            0
        }.run(listOf(plain, tokenStep), stage, "s3cret-token".toCharArray(), NoListener)
        assertEquals(0, code)
        assertEquals("s3cret-token", content)
        assertEquals("rw-------", mode)
        assertEquals("rwx------", dirMode)
        assertTrue(calls.flatten().none { it.contains("s3cret") })
    }

    @Test
    fun tokenFileDeletedOnFailure() {
        var file: Path = stage
        val token = "abc".toCharArray()
        val code = Runner(Sums(emptyMap())) { cmd, _ -> file = Paths.get(cmd[2]); 1 }.run(listOf(tokenStep), stage, token, NoListener)
        assertEquals(1, code)
        assertFalse(Files.exists(file))
        assertFalse(Files.exists(file.parent))
        assertTrue(token.all { it == '\u0000' })
    }

    @Test
    fun stopsAtFirstFailure() {
        var n = 0
        val code = Runner(Sums(emptyMap())) { _, _ -> n++; 3 }.run(listOf(plain, plain, plain), stage, null, NoListener)
        assertEquals(3, code)
        assertEquals(1, n)
    }

    @Test
    fun noTokenDropsFlagAndPlaceholder() {
        val calls = mutableListOf<List<String>>()
        Runner(Sums(emptyMap())) { cmd, _ -> calls += cmd; 0 }.run(listOf(tokenStep), stage, null, NoListener)
        assertEquals(listOf(listOf("x")), calls)
    }

    @Test
    fun tokenFileDeletedWhenWriteFails() {
        var file: Path = stage
        val code = runCatching {
            Runner(Sums(emptyMap()), exec = { _, _ -> 0 }, writeToken = { p, _ -> file = p; throw java.io.IOException("disk full") })
                .run(listOf(tokenStep), stage, "abc".toCharArray(), NoListener)
        }
        assertTrue(code.isFailure)
        assertTrue(Files.notExists(file))
        assertTrue(Files.notExists(file.parent))
    }

    @Test
    fun reportsEachStepToTheListener() {
        val events = mutableListOf<String>()
        val listener = object : FlowListener {
            override fun stepStarted(index: Int, count: Int, description: String) { events += "start:$index/$count:$description" }
            override fun stepFinished(index: Int, exitCode: Int) { events += "finish:$index:$exitCode" }
        }
        var n = 0
        Runner(Sums(emptyMap())) { _, _ -> if (++n == 2) 4 else 0 }.run(listOf(plain, plain, plain), stage, null, listener)
        assertEquals(listOf("start:1/3:p", "finish:1:0", "start:2/3:p", "finish:2:4"), events)
    }

    @Test
    fun sudoStepsRunFromOneRootOwnedCopyAndAreCleanedUp() {
        val calls = mutableListOf<List<String>>()
        val steps = listOf(Step("s", listOf("sudo", "/bin/bash", "/stage/deploy/install.sh", "--x"), false))
        assertEquals(0, Runner(Sums(emptyMap())) { cmd, _ -> calls += cmd; 0 }.run(steps, stage, null, NoListener))
        assertEquals(listOf("sudo", "/bin/bash", "-c"), calls[0].take(3))
        val root = Regex("mkdir -m 0700 (\\S+)").find(calls[0][3])!!.groupValues[1]
        assertTrue(root.startsWith("/var/tmp/polarinstall-root-"), root)
        assertEquals(listOf("sudo", "/bin/bash", "$root/deploy/install.sh", "--x"), calls[1])
        assertEquals(listOf("sudo", "rm", "-rf", "--", root), calls[2])
    }
}
