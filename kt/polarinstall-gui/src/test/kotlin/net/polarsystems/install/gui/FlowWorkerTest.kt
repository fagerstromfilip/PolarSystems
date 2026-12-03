package net.polarsystems.install.gui

import net.polarsystems.install.DEPLOY_TARBALL
import net.polarsystems.install.ElevatedRunner
import net.polarsystems.install.Os
import net.polarsystems.install.Platform
import net.polarsystems.install.Sums
import net.polarsystems.install.sha256
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlowWorkerTest {
    private val dir: Path = Files.createTempDirectory("flowworker")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    /** A file: "download base" with a real (tiny) deploy tarball and its sums. */
    private fun data(): ReleaseData {
        val src = Files.createDirectory(dir.resolve("src"))
        Files.writeString(src.resolve("hello.txt"), "hi")
        val tarball = dir.resolve("serve").also { Files.createDirectory(it) }.resolve(DEPLOY_TARBALL)
        val rc = ProcessBuilder("tar", "-czf", tarball.toString(), "-C", src.toString(), "hello.txt").inheritIO().start().waitFor()
        assertEquals(0, rc)
        return ReleaseData("v1", Sums(mapOf(DEPLOY_TARBALL to sha256(tarball))))
    }

    private fun run(os: Os, exec: (List<String>) -> Int, beforeStart: (FlowWorker) -> Unit = {}): Pair<Outcome, List<UiEvent>> {
        val data = data()
        val events = java.util.Collections.synchronizedList(mutableListOf<UiEvent>())
        val result = CompletableFuture<Outcome>()
        lateinit var worker: FlowWorker
        worker = FlowWorker(
            Platform(os, "x64"), data, Request.Uninstall(false), { events += it }, { result.complete(it) },
            bases = listOf(dir.resolve("serve").toUri()),
            newRunner = { o, sums ->
                beforeStart(worker)
                ElevatedRunner(o, sums, exec = { cmd, _, _ -> exec(cmd) }, pkexecFound = { true })
            },
            // Hermetic: whatever is installed on the machine running the tests must not matter.
            state = net.polarsystems.install.SystemState(emptyMap(), setOf(net.polarsystems.install.Component.POLARBOT)),
        )
        worker.execute()
        return result.get(20, TimeUnit.SECONDS) to events.toList()
    }

    @Test
    fun successIsFinishedWithCodeZeroAndAnnouncesTheAdminWait() {
        val (outcome, events) = run(Os.WINDOWS, { 0 })
        assertEquals(Outcome.Finished(0, null), outcome)
        assertTrue(UiEvent.Privileged in events)
        assertTrue(UiEvent.Phase(WAITING_FOR_ADMIN) in events)
    }

    @Test
    fun aFailingStepIsNamed() {
        val (outcome, _) = run(Os.WINDOWS, { 7 })
        outcome as Outcome.Finished
        assertEquals(7, outcome.code)
        assertTrue(outcome.failedStep!!.startsWith("Step 1 of "), outcome.failedStep)
    }

    @Test
    fun dismissedPasswordDialogIsCancelled() {
        val (outcome, _) = run(Os.LINUX, { 126 })
        assertEquals(Outcome.Cancelled, outcome)
    }

    @Test
    fun cancelBeforeThePrivilegedStepStopsTheRun() {
        var ran = false
        val (outcome, events) = run(Os.WINDOWS, { ran = true; 0 }, beforeStart = { assertTrue(it.tryCancel()) })
        assertEquals(Outcome.Cancelled, outcome)
        assertTrue(!ran)
        assertTrue(UiEvent.Privileged !in events)
    }
}
