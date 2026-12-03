package net.polarsystems.install.gui

import net.polarsystems.install.Component
import net.polarsystems.install.ElevatedRunner
import net.polarsystems.install.FlowListener
import net.polarsystems.install.InstallFlow
import net.polarsystems.install.Os
import net.polarsystems.install.Platform
import net.polarsystems.install.RunResult
import net.polarsystems.install.Step
import net.polarsystems.install.StepRunner
import net.polarsystems.install.Sums
import net.polarsystems.install.bases
import net.polarsystems.install.parse
import java.io.InputStream
import java.net.URI
import java.nio.file.Path
import javax.swing.SwingWorker

const val NO_RELEASE_DATA =
    "This build has no release data. Download PolarInstall from https://docs.polarsystems.net/polarinstall/app.html"

/** The release this build installs and the SHA-256 sums its downloads are checked against. */
data class ReleaseData(val release: String, val sums: Sums)

private const val SUMS_RESOURCE = "/net/polarsystems/install/core-sums.txt"
private const val RELEASE_RESOURCE = "/net/polarsystems/install/release.txt"

/** Reads the baked-in release data; null when either resource is missing or unusable (a dev build). */
fun loadReleaseData(open: (String) -> InputStream? = { ReleaseData::class.java.getResourceAsStream(it) }): ReleaseData? = try {
    val release = open(RELEASE_RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }?.trim()?.lineSequence()?.firstOrNull()?.trim()
    val sums = open(SUMS_RESOURCE)?.use { Sums.parse(it.readBytes().toString(Charsets.UTF_8)) }
    if (release.isNullOrEmpty() || sums == null || sums.entries.isEmpty()) null else ReleaseData(release, sums)
} catch (_: Exception) {
    null
}

sealed interface Request {
    /** [token] is wiped by the flow; null keeps the stored one. */
    class Install(val components: Set<Component>, val token: CharArray?, val acceptEula: Boolean = false) : Request
    data class Uninstall(val purge: Boolean) : Request
}

/** Progress that reaches the window; all of it is delivered on the event dispatch thread. */
sealed interface UiEvent {
    data class Phase(val text: String) : UiEvent
    data class Download(val name: String, val done: Long, val total: Long?) : UiEvent
    data class StepStarted(val index: Int, val count: Int, val description: String) : UiEvent
    data class Log(val line: String) : UiEvent
    /** The privileged step has begun: Cancel no longer works. */
    data object Privileged : UiEvent
}

sealed interface Outcome {
    /** The steps ran; [failedStep] describes the one that stopped them when [code] is not 0. */
    data class Finished(val code: Int, val failedStep: String?) : Outcome
    data object Cancelled : Outcome
    data class Failed(val message: String) : Outcome
}

const val WAITING_FOR_ADMIN = "Waiting for administrator rights"

/**
 * Runs an install or uninstall off the event dispatch thread. Cancel ([tryCancel]) works until the runner
 * starts the privileged step; after that the current work finishes.
 */
class FlowWorker(
    private val platform: Platform,
    private val data: ReleaseData,
    private val request: Request,
    private val onEvent: (UiEvent) -> Unit,
    private val onFinished: (Outcome) -> Unit,
    private val bases: List<URI> = bases(data.release),
    private val newRunner: (Os, Sums) -> ElevatedRunner = ::ElevatedRunner,
    private val state: net.polarsystems.install.SystemState = net.polarsystems.install.SystemState.detect(platform.os),
) : SwingWorker<Outcome, UiEvent>() {
    private val lock = Any()
    private var thread: Thread? = null
    private var privileged = false
    private var cancelRequested = false

    @Volatile private var lastStep: String? = null

    /** True when the work was stopped before the privileged step; false when it is too late (or already over). */
    fun tryCancel(): Boolean = synchronized(lock) {
        if (privileged || isDone) return false
        cancelRequested = true
        thread?.interrupt()
        true
    }

    private val listener = object : FlowListener {
        override fun phase(text: String) = publish(UiEvent.Phase(text))
        override fun download(name: String, done: Long, total: Long?) = publish(UiEvent.Download(name, done, total))
        override fun stepStarted(index: Int, count: Int, description: String) {
            lastStep = "Step $index of $count: $description"
            publish(UiEvent.StepStarted(index, count, description))
        }
        override fun log(line: String) = publish(UiEvent.Log(line))
    }

    override fun doInBackground(): Outcome {
        synchronized(lock) { thread = Thread.currentThread() }
        val runner = newRunner(platform.os, data.sums)
        val gate = StepRunner { steps: List<Step>, dir: Path, token: CharArray?, l: FlowListener ->
            synchronized(lock) {
                if (cancelRequested) throw InterruptedException("cancelled")
                privileged = true
            }
            publish(UiEvent.Privileged)
            publish(UiEvent.Phase(WAITING_FOR_ADMIN))
            runner.run(steps, dir, token, l)
        }
        val flow = InstallFlow(platform, data.release, data.sums, bases, listener, gate, isRoot = platform.os != Os.WINDOWS, state = state)
        return try {
            val code = when (request) {
                is Request.Install -> flow.install(request.components, request.token, request.acceptEula)
                is Request.Uninstall -> flow.uninstall(request.purge)
            }
            if (runner.lastResult == RunResult.Cancelled) Outcome.Cancelled
            else Outcome.Finished(code, if (code != 0) lastStep else null)
        } catch (e: Exception) {
            if (synchronized(lock) { cancelRequested }) Outcome.Cancelled
            else Outcome.Failed(e.message ?: e.toString())
        } finally {
            (request as? Request.Install)?.token?.fill('\u0000')
            synchronized(lock) { thread = null }
            Thread.interrupted() // do not leak a late cancel into the pool thread
        }
    }

    override fun process(chunks: List<UiEvent>) = chunks.forEach(onEvent)

    override fun done() {
        val outcome = try {
            get()
        } catch (e: Exception) {
            Outcome.Failed(e.cause?.message ?: e.message ?: e.toString())
        }
        onFinished(outcome)
    }
}
