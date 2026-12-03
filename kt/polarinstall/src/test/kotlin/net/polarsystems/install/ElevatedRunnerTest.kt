package net.polarsystems.install

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ElevatedRunnerTest {
    private val tmp: Path = createTempDirectory("elevtest-")
    private val stage: Path = Files.createDirectories(tmp.resolve("stage"))
    private val sums = Sums(
        mapOf(
            "polarbot.jar" to "a".repeat(64),
            "polarmanager.jar" to "b".repeat(64),
            DEPLOY_TARBALL to "c".repeat(64),
            "polarinstall.jar" to "d".repeat(64),
        ),
    )

    @AfterTest
    fun cleanup() {
        tmp.toFile().deleteRecursively()
    }

    private class Recorder : FlowListener {
        val events = mutableListOf<String>()
        override fun stepStarted(index: Int, count: Int, description: String) { synchronized(this) { events += "start:$index/$count:$description" } }
        override fun stepFinished(index: Int, exitCode: Int) { synchronized(this) { events += "finish:$index:$exitCode" } }
        override fun log(line: String) { synchronized(this) { events += "log:$line" } }
    }

    private fun step(desc: String, vararg cmd: String) = Step(desc, cmd.toList(), false)

    @Test
    fun runScriptChecksHashesBeforeSteps() {
        Files.writeString(stage.resolve("polarbot.jar"), "x")
        val script = renderRunScript(
            listOf(step("One", "/bin/echo", "a b"), step("Two", "/bin/true")), stage, sums,
        )
        val lines = script.lines()
        assertEquals("set -euo pipefail", lines[1])
        assertTrue(lines[2].startsWith("W=\$(mktemp -d /var/tmp/"), lines[2])
        val hash = lines.indexOfFirst { "sha256sum -c" in it }
        val first = lines.indexOfFirst { it.startsWith("/bin/echo") }
        assertTrue(hash in 3 until first, script)
        assertTrue("a".repeat(64) in lines[hash] && "polarbot.jar" in lines[hash], lines[hash])
        assertFalse("polarmanager.jar" in script, "only staged files are checked")
        assertTrue(lines.filter { it.startsWith("/bin/") }.all { it.endsWith(" </dev/null") }, script)
        assertTrue(lines.any { it.startsWith("trap ") && "rm -rf" in it && it.endsWith(" EXIT") }, script)
        assertFalse("sudo" in script)
        assertTrue("/bin/echo 'a b' </dev/null" in script)
        assertTrue("echo '== polarinstall step 1/2: One'" in script)
        assertTrue("== polarinstall step 2/2 exit \$rc" in script)
    }

    @Test
    fun macScriptUsesShasum() {
        Files.writeString(stage.resolve("polarbot.jar"), "x")
        val script = renderRunScript(listOf(step("One", "/bin/true")), stage, sums, Os.MAC)
        assertTrue("shasum -a 256 -c -" in script && "sha256sum" !in script, script)
    }

    @Test
    fun scriptWithNoStagedCoreFilesHasNoHashCheck() {
        val script = renderRunScript(listOf(step("One", "/bin/true")), stage, sums)
        assertFalse("sha256sum" in script)
    }

    @Test
    fun runScriptActuallyRunsAndStops() {
        val x = tmp.resolve("x")
        val script = tmp.resolve("run.sh")
        Files.writeString(
            script,
            renderRunScript(
                listOf(step("T", "true"), step("F", "false"), step("X", "touch", x.toString())),
                stage, sums,
            ),
        )
        val out = ProcessBuilder("bash", script.toString()).redirectErrorStream(true).start().let {
            val text = it.inputStream.readBytes().decodeToString()
            assertEquals(1, it.waitFor(), text)
            text
        }
        assertFalse(Files.exists(x), "a step after the failing one must not run")
        assertTrue("== polarinstall step 2/3 exit 1" in out, out)
        assertFalse("step 3/3" in out, out)
    }

    @Test
    fun runScriptStopsOnWrongHashBeforeAnyStep() {
        Files.writeString(stage.resolve("polarbot.jar"), "tampered")
        val x = tmp.resolve("x")
        val script = tmp.resolve("run.sh")
        Files.writeString(
            script,
            renderRunScript(listOf(step("X", "touch", x.toString())), stage, sums),
        )
        val p = ProcessBuilder("bash", script.toString()).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        assertNotEquals(0, p.waitFor(), out)
        assertFalse(Files.exists(x))
        assertTrue("does not match its checksum" in out, out)
    }

    @Test
    fun runScriptAcceptsRightHash() {
        val jar = stage.resolve("polarbot.jar")
        Files.writeString(jar, "payload")
        val x = tmp.resolve("x")
        val script = tmp.resolve("run.sh")
        Files.writeString(
            script,
            renderRunScript(
                listOf(step("X", "touch", x.toString())), stage,
                Sums(mapOf("polarbot.jar" to sha256(jar))),
            ),
        )
        assertEquals(0, ProcessBuilder("bash", script.toString()).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor())
        assertTrue(Files.exists(x))
    }

    @Test
    fun cancelledMapsToCancelled() {
        val linux = ElevatedRunner(Os.LINUX, sums, { _, _, _ -> 126 }, pkexecFound = { true })
        assertEquals(126, linux.run(listOf(step("One", "/bin/true")), stage, null, Recorder()))
        assertEquals(RunResult.Cancelled, linux.lastResult)

        val mac = ElevatedRunner(Os.MAC, sums, { _, _, onLine -> onLine("execution error: User canceled. (-128)"); 1 })
        val rec = Recorder()
        assertEquals(1, mac.run(listOf(step("One", "/bin/true")), stage, null, rec))
        assertEquals(RunResult.Cancelled, mac.lastResult)
        assertTrue(rec.events.isEmpty(), rec.events.toString())
    }

    @Test
    fun scriptFailureWithCancelLikeCodeIsNotCancelled() {
        // A step that exits 127 (command not found) after the script started must not look like a dismissed dialog.
        val r = ElevatedRunner(Os.LINUX, sums, { _, _, onLine ->
            onLine("== polarinstall step 1/1: One")
            onLine("== polarinstall step 1/1 exit 127")
            127
        }, pkexecFound = { true })
        assertEquals(127, r.run(listOf(step("One", "/bin/true")), stage, null, Recorder()))
        assertEquals(RunResult.Done(127), r.lastResult)
    }

    @Test
    fun linuxRunsPkexecOnceAndTurnsOutputIntoEvents() {
        val calls = mutableListOf<List<String>>()
        val r = ElevatedRunner(Os.LINUX, sums, { cmd, dir, onLine ->
            calls += cmd
            assertEquals(stage, dir)
            onLine("== polarinstall step 1/2: One")
            onLine("hello")
            onLine("== polarinstall step 1/2 exit 0")
            onLine("== polarinstall step 2/2: Two")
            onLine("== polarinstall step 2/2 exit 5")
            5
        }, pkexecFound = { true })
        val rec = Recorder()
        assertEquals(5, r.run(listOf(step("One", "/bin/true"), step("Two", "/bin/false")), stage, null, rec))
        assertEquals(listOf("pkexec", "/bin/bash", "-c"), calls.single().take(3))
        assertEquals(renderRunScript(listOf(step("One", "/bin/true"), step("Two", "/bin/false")), stage, sums), calls.single()[3])
        assertFalse(Files.exists(stage.resolve("run.sh")), "nothing executable is left in the user-writable stage")
        assertEquals(
            listOf("start:1/2:One", "log:hello", "finish:1:0", "start:2/2:Two", "finish:2:5"),
            rec.events,
        )
        assertEquals(RunResult.Done(5), r.lastResult)
    }

    @Test
    fun macRunsOsascriptAndFollowsRunLog() {
        val calls = mutableListOf<List<String>>()
        val r = ElevatedRunner(Os.MAC, sums, { cmd, _, _ ->
            calls += cmd
            // What the elevated shell would write, appended in pieces with a partial last line.
            val log = stage.resolve("run.log")
            Files.writeString(log, "== polarinstall step 1/1: One\nhel")
            Thread.sleep(250)
            Files.writeString(log, "lo\n== polarinstall step 1/1 exit 0\n", java.nio.file.StandardOpenOption.APPEND)
            0
        })
        val rec = Recorder()
        assertEquals(0, r.run(listOf(step("One", "/bin/true")), stage, null, rec))
        assertEquals(listOf("osascript", "-e"), calls.single().take(2))
        assertTrue(calls.single()[2].startsWith("do shell script \"set -C; /bin/bash -c '"), calls.single()[2])
        assertFalse(Files.exists(stage.resolve("run.sh")))
        assertEquals(listOf("start:1/1:One", "log:hello", "finish:1:0"), rec.events)
    }

    @Test
    fun windowsRunsStepsDirectly() {
        val calls = mutableListOf<List<String>>()
        val r = ElevatedRunner(Os.WINDOWS, sums, { cmd, _, onLine -> calls += cmd; onLine("out ${calls.size}"); if (calls.size == 2) 7 else 0 })
        val rec = Recorder()
        val steps = listOf(step("A", "a.exe"), step("B", "b.exe"), step("C", "c.exe"))
        assertEquals(7, r.run(steps, stage, null, rec))
        assertEquals(listOf(listOf("a.exe"), listOf("b.exe")), calls)
        assertEquals(
            listOf("start:1/3:A", "log:out 1", "finish:1:0", "start:2/3:B", "log:out 2", "finish:2:7"),
            rec.events,
        )
        assertFalse(Files.exists(stage.resolve("run.sh")))
    }

    @Test
    fun windowsRechecksStagedFilesBeforeRunningAnything() {
        Files.writeString(stage.resolve("polarbot.jar"), "tampered")
        var ran = false
        val r = ElevatedRunner(Os.WINDOWS, sums, { _, _, _ -> ran = true; 0 })
        assertEquals(1, r.run(listOf(step("A", "a.exe")), stage, null, Recorder()))
        assertFalse(ran)
    }

    @Test
    fun tokenNotInScript() {
        var scriptText = ""
        var tokenPath = ""
        val tokenStep = Step("Bot", listOf("/bin/bash", "install.sh", "--token-file", TOKEN_PLACEHOLDER), true)
        val r = ElevatedRunner(Os.LINUX, sums, { it_cmd, _, _ ->
            scriptText = it_cmd.last()
            tokenPath = Regex("--token-file (\\S+)").find(scriptText)!!.groupValues[1]
            assertEquals("s3cret-token", Files.readString(Path.of(tokenPath.trim('\''))))
            0
        }, pkexecFound = { true })
        val token = "s3cret-token".toCharArray()
        assertEquals(0, r.run(listOf(tokenStep), stage, token, Recorder()))
        assertFalse("s3cret" in scriptText)
        assertFalse(TOKEN_PLACEHOLDER in scriptText)
        assertTrue(token.all { it == '\u0000' })
        assertTrue(Files.notExists(Path.of(tokenPath.trim('\''))), "token file is deleted afterwards")
    }

    @Test
    fun noStepsMeansNoElevation() {
        var ran = false
        val r = ElevatedRunner(Os.LINUX, sums, { _, _, _ -> ran = true; 0 }, pkexecFound = { true })
        assertEquals(0, r.run(emptyList(), stage, null, Recorder()))
        assertFalse(ran)
    }

    @Test
    fun stepCodeSurvivesCleanupTrap() {
        val script = tmp.resolve("run.sh")
        Files.writeString(script, renderRunScript(listOf(step("S", "sh", "-c", "exit 7")), stage, sums))
        val p = ProcessBuilder("bash", script.toString()).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        assertEquals(7, p.waitFor(), out)
    }

    @Test
    fun rootRunsOnlyTheVerifiedCopyNeverTheStage() {
        val src = Files.createDirectories(tmp.resolve("src/deploy"))
        Files.writeString(src.resolve("install.sh"), "echo good > \"\$1\"\n")
        val tar = stage.resolve(DEPLOY_TARBALL)
        assertEquals(0, ProcessBuilder("tar", "-czf", tar.toString(), "-C", tmp.resolve("src").toString(), "deploy").start().waitFor())
        // What an unprivileged process could have left behind after the download was verified.
        Files.createDirectories(stage.resolve("deploy"))
        Files.writeString(stage.resolve("deploy/install.sh"), "echo evil > \"\$1\"\n")
        Files.createDirectories(stage.resolve("kt"))
        Files.writeString(stage.resolve("kt/x"), "evil\n")
        val jre = Files.createDirectories(stage.resolve("jre/bin"))
        Files.writeString(jre.resolve("java"), "j")
        Files.setPosixFilePermissions(jre.resolve("java"), PosixFilePermissions.fromString("rwxrwxrwx"))
        val mark = tmp.resolve("mark")
        val seen = tmp.resolve("jre-mode")
        val s = stage.toString()
        val script = renderRunScript(
            listOf(
                step("T", "bash", "$s/deploy/install.sh", mark.toString()),
                step("J", "sh", "-c", "stat -c %a \"\$1\" > \"\$2\"", "x", "$s/jre/bin/java", seen.toString()),
            ),
            stage, Sums(mapOf(DEPLOY_TARBALL to sha256(tar))),
        )
        assertTrue("\"\$W\"/deploy/install.sh" in script && "$s/deploy" !in script.substringAfter("echo '== polarinstall step 1"), script)
        val file = tmp.resolve("run.sh")
        Files.writeString(file, script)
        val p = ProcessBuilder("bash", file.toString()).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        assertEquals(0, p.waitFor(), out)
        assertEquals("good\n", Files.readString(mark))
        assertEquals("755", Files.readString(seen).trim(), "group/other write bits are dropped from the copied JRE")
        assertEquals("echo evil > \"\$1\"\n", Files.readString(stage.resolve("deploy/install.sh")), "the stage is left untouched")
    }

    @Test
    fun macReturnsRealStepCodeFromRunLog() {
        val r = ElevatedRunner(Os.MAC, sums, { _, _, onLine ->
            Files.writeString(
                stage.resolve("run.log"),
                "== polarinstall step 1/1: One\n== polarinstall step 1/1 exit 7\n",
            )
            onLine("execution error: script failed (7)")
            1
        })
        assertEquals(7, r.run(listOf(step("One", "/bin/false")), stage, null, Recorder()))
        assertEquals(RunResult.Done(7), r.lastResult)
    }

    @Test
    fun macQuotesAwkwardStagePath() {
        val odd = Files.createDirectories(tmp.resolve("a b'c\"d\\e"))
        val calls = mutableListOf<List<String>>()
        val r = ElevatedRunner(Os.MAC, sums, { cmd, _, _ -> calls += cmd; 0 })
        r.run(listOf(step("One", "/bin/true")), odd, null, Recorder())
        val cmd = calls.single()
        assertEquals(listOf("osascript", "-e"), cmd.take(2))
        // AppleScript: \ and " escaped with a backslash; the odd stage path survives inside the quoted log path.
        assertTrue(cmd[2].contains("a b'\\\\''c\\\"d\\\\e/run.log"), cmd[2])
    }

    private val noAgent = "pkexec: No authentication agent found."

    @Test
    fun missingPkexecFailsFastWithoutExec() {
        var ran = false
        val r = ElevatedRunner(Os.LINUX, sums, { _, _, _ -> ran = true; 0 }, pkexecFound = { false })
        val rec = Recorder()
        assertNotEquals(0, r.run(listOf(step("One", "/bin/true")), stage, null, rec))
        assertFalse(ran)
        assertEquals(
            listOf("log:pkexec was not found: use the one-line installer instead (curl -fsSL https://get.polarsystems.net/install.sh | sh)"),
            rec.events,
        )
        assertTrue(r.lastResult is RunResult.Done && r.lastResult != RunResult.Done(0))
        assertTrue(Files.notExists(stage.resolve("run.sh")))
    }

    @Test
    fun missingPolkitAgentIsNotCancelled() {
        val r = ElevatedRunner(Os.LINUX, sums, { _, _, onLine -> onLine(noAgent); 127 }, pkexecFound = { true })
        val rec = Recorder()
        assertEquals(127, r.run(listOf(step("One", "/bin/true")), stage, null, rec))
        assertEquals(RunResult.Done(127), r.lastResult)
        assertTrue(
            "log:No graphical password prompt is available: use the one-line installer instead (curl -fsSL https://get.polarsystems.net/install.sh | sh)" in rec.events,
            rec.events.toString(),
        )
    }

    @Test
    fun oemCodePageParsing() {
        val out = "\r\nHKEY_LOCAL_MACHINE\\SYSTEM\\CurrentControlSet\\Control\\Nls\\CodePage\r\n    OEMCP    REG_SZ    437\r\n\r\n"
        assertEquals("Cp437", parseOemCodePage(out))
        assertEquals(null, parseOemCodePage("ERROR: The system was unable to find the specified registry key"))
        assertEquals(null, parseOemCodePage(""))
    }
}
