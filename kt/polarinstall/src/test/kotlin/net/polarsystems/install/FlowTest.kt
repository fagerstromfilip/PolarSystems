package net.polarsystems.install

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InstallFlowTest {
    private val tmp: Path = createTempDirectory("flowtest-")
    private val linux = Platform(Os.LINUX, "x64")

    /** Bigger than the 256 KiB progress interval, so several progress events arrive. */
    private val jar = ByteArray(700 * 1024) { (it % 251).toByte() }
    private val tarball: ByteArray = run {
        val src = Files.createDirectories(tmp.resolve("src/deploy/linux"))
        Files.writeString(src.resolve("deps.sh"), "#!/bin/sh\n")
        Files.writeString(src.parent.resolve("install.sh"), "#!/bin/sh\n")
        val out = tmp.resolve("deploy.tar.gz")
        val p = ProcessBuilder("tar", "-czf", out.toString(), "-C", tmp.resolve("src").toString(), "deploy")
            .inheritIO().start()
        check(p.waitFor() == 0)
        Files.readAllBytes(out)
    }
    private val javaHome: Path = Files.createDirectories(tmp.resolve("javahome/bin")).also {
        Files.writeString(it.resolve("java"), "fake java\n")
    }.parent

    private val files = mapOf("polarbot.jar" to jar, DEPLOY_TARBALL to tarball)
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/rel/") { ex ->
            val body = files[ex.requestURI.path.removePrefix("/rel/")]
            if (body == null) {
                ex.sendResponseHeaders(404, -1)
            } else {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            ex.close()
        }
        start()
    }
    private val bases = listOf(URI("http://127.0.0.1:${server.address.port}/rel"))

    private fun sha(b: ByteArray) =
        java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val goodSums = Sums(files.mapValues { sha(it.value) })

    @AfterTest
    fun cleanup() {
        server.stop(0)
        tmp.toFile().deleteRecursively()
    }

    private class Call(
        val steps: List<Step>,
        val stageDir: Path,
        val token: String?,
        val deployUnpacked: Boolean,
        val jarStaged: Boolean,
        val jreCopied: Boolean,
        val listener: FlowListener,
    )

    private class FakeRunner(val code: Int = 0) : StepRunner {
        val calls = mutableListOf<Call>()
        override fun run(steps: List<Step>, stageDir: Path, token: CharArray?, listener: FlowListener): Int {
            calls += Call(
                steps, stageDir, token?.let(::String),
                Files.isRegularFile(stageDir.resolve("deploy/install.sh")),
                Files.isRegularFile(stageDir.resolve("polarbot.jar")),
                Files.isRegularFile(stageDir.resolve("jre/bin/java")),
                listener,
            )
            return code
        }
    }

    private class Recorder : FlowListener {
        val events = mutableListOf<String>()
        val downloads = mutableListOf<Triple<String, Long, Long?>>()
        override fun phase(text: String) { synchronized(this) { events += "phase:$text" } }
        override fun download(name: String, done: Long, total: Long?) { synchronized(this) { downloads += Triple(name, done, total) } }
        override fun stepStarted(index: Int, count: Int, description: String) { synchronized(this) { events += "start:$index/$count:$description" } }
        override fun stepFinished(index: Int, exitCode: Int) { synchronized(this) { events += "finish:$index:$exitCode" } }
        override fun log(line: String) { synchronized(this) { events += "log:$line" } }
    }

    private val ours = SystemState(emptyMap(), setOf(Component.POLARBOT, Component.POLARMANAGER))

    private fun flow(runner: StepRunner, listener: FlowListener = Recorder(), sums: Sums = goodSums) =
        InstallFlow(linux, "v-test", sums, bases, listener, runner, isRoot = false, javaHome = javaHome, state = ours)

    private fun stagesInTmp(): Set<Path> =
        Files.list(Paths.get(System.getProperty("java.io.tmpdir"))).use { s ->
            s.filter { it.fileName.toString().startsWith("polarinstall-stage-") }.toList().toSet()
        }

    @Test
    fun installRunsRound1StepsInOrder() {
        val runner = FakeRunner()
        val token = "secret-token".toCharArray()
        assertEquals(0, flow(runner).install(setOf(Component.POLARBOT), token))
        val call = runner.calls.single()
        assertEquals(installSteps(linux, setOf(Component.POLARBOT), call.stageDir, false, InstallPolicy(record = true, exact = true, release = "v-test")), call.steps)
        assertEquals("secret-token", call.token)
        assertTrue(call.deployUnpacked && call.jarStaged && call.jreCopied)
        assertFalse(Files.exists(call.stageDir), "stage must be deleted afterwards")
        assertTrue(token.all { it == '\u0000' }, "the flow wipes the token")
    }

    @Test
    fun failingStepCodeIsReturnedAndStageDeleted() {
        val runner = FakeRunner(code = 3)
        assertEquals(3, flow(runner).install(setOf(Component.POLARBOT), null))
        assertFalse(Files.exists(runner.calls.single().stageDir))
    }

    @Test
    fun downloadFailureReportsAndRunsNothing() {
        val runner = FakeRunner()
        val before = stagesInTmp()
        val rec = Recorder()
        val bad = Sums(goodSums.entries + ("polarbot.jar" to "0".repeat(64)))
        assertFailsWith<VerificationException> { flow(runner, rec, sums = bad).install(setOf(Component.POLARBOT), null) }
        assertTrue(runner.calls.isEmpty())
        assertTrue(rec.events.none { it.startsWith("start:") || it.startsWith("finish:") }, rec.events.toString())
        assertTrue("phase:Download" in rec.events, rec.events.toString())
        assertEquals(before, stagesInTmp(), "no stage left behind")
    }

    @Test
    fun progressReported() {
        val rec = Recorder()
        val runner = FakeRunner()
        flow(runner, rec).install(setOf(Component.POLARBOT), null)
        val jarEvents = rec.downloads.filter { it.first == "polarbot.jar" }
        assertTrue(jarEvents.size >= 3, "start, at least one intermediate, end: $jarEvents")
        assertEquals(Triple("polarbot.jar", jar.size.toLong(), jar.size.toLong()), jarEvents.last())
        val tarEvents = rec.downloads.filter { it.first == DEPLOY_TARBALL }
        assertEquals(tarball.size.toLong(), tarEvents.last().second)
        assertTrue(runner.calls.single().listener === rec, "the flow hands its listener to the runner")
        assertTrue(rec.events.none { it.startsWith("start:") || it.startsWith("finish:") }, "step events are the runner's")
        assertTrue(rec.events.none { "secret" in it })
    }

    @Test
    fun storedTokenPassesNoTokenAndClosedStdin() {
        val runner = FakeRunner()
        flow(runner).install(setOf(Component.POLARBOT), null)
        assertNull(runner.calls.single().token)
    }

    @Test
    fun stageHoldsDownloadsAndIsDeletedOnClose() {
        val st = flow(FakeRunner()).stage(setOf(Component.POLARBOT))
        val dir = st.dir
        st.use {
            assertContentEquals(jar, Files.readAllBytes(dir.resolve("polarbot.jar")))
            assertTrue(Files.isRegularFile(dir.resolve("deploy/linux/deps.sh")))
            assertTrue(Files.isRegularFile(dir.resolve(DEPLOY_TARBALL)), "tarball stays for the root-side re-check")
            assertNotNull(Files.readString(dir.resolve("jre/bin/java")))
        }
        assertFalse(Files.exists(dir))
    }

    @Test
    fun uninstallFetchesDeployAndRunsUninstallSteps() {
        val runner = FakeRunner()
        assertEquals(0, flow(runner).uninstall(purge = true, managerInstalled = false))
        val call = runner.calls.single()
        assertEquals(uninstallSteps(linux, true, call.stageDir, false, managerInstalled = false, ours = ours.ours), call.steps)
        assertEquals(3, call.steps.size) // purge: remove PolarBot, update the list of instances and the record
        assertNull(call.token)
        assertTrue(call.deployUnpacked)
        assertFalse(call.jreCopied)
        assertFalse(Files.exists(call.stageDir))
    }

    @Test
    fun planTextRendersInstallSteps() {
        val text = flow(FakeRunner()).planText(setOf(Component.POLARBOT))
        assertTrue(text.startsWith("# Install Java and system dependencies\nsudo /bin/bash "), text)
        assertTrue(text.contains("record.sh add polarbot"), text)
        assertTrue(text.contains("--token-file <token file>"), text)
        assertTrue(text.contains("instances.sh add polarbot bot - stable v-test"), text)
    }
}
