package net.polarsystems.polarbot

import net.polarsystems.polarbot.config.BOT_TUNING
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.Logger
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.TimeUnit

/** One budget for the whole cleanup; systemd's `TimeoutStopSec` is 15 s. */
val SHUTDOWN_TIMEOUT_SECONDS: Long get() = BOT_TUNING["runtime.shutdown_timeout_secs"]

/** What cleanup does, in the order [runCleanup] calls it. Waits take the time left in milliseconds and say whether they finished. */
internal class CleanupSteps(
    val stopAccepting: () -> Unit,
    val awaitHandlers: (remainingMs: Long) -> Boolean,
    /** Lets background work started during the drain (modlog posts) finish, then stops the rest; runs while REST still works. Default: nothing. */
    val stopBackground: (remainingMs: Long) -> Unit = {},
    val shutdownJda: () -> Unit,
    val awaitJda: (remainingMs: Long) -> Boolean,
    val forceJda: () -> Unit,
    val cancelHandlers: () -> Unit,
    val stopWorkers: (remainingMs: Long) -> Unit,
    val closeDb: (remainingMs: Long) -> Unit,
    /** Logs "stopped" once everything else is done, so it is the last line even when the shutdown hook ends the process. Default: nothing. */
    val announceStopped: () -> Unit = {},
)

/**
 * Stops accepting interactions, lets handlers in flight finish while REST still works, then stops
 * JDA, and closes the database; all within one deadline of [totalMs] from [nanoTime]. Never throws:
 * every step is attempted even if an earlier one failed.
 */
internal fun runCleanup(
    log: Logger,
    steps: CleanupSteps,
    totalMs: Long = TimeUnit.SECONDS.toMillis(SHUTDOWN_TIMEOUT_SECONDS),
    nanoTime: () -> Long = System::nanoTime,
) {
    val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalMs)
    fun remainingMs(): Long = maxOf(0L, TimeUnit.NANOSECONDS.toMillis(deadline - nanoTime()))
    fun step(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            log.warn("cleanup: {} failed: {}", what, t.toString())
        }
    }

    step("refusing new interactions") { steps.stopAccepting() }
    step("draining interaction handlers") {
        if (!steps.awaitHandlers(remainingMs())) {
            log.warn("interaction handlers still running at the shutdown deadline; exiting anyway")
        }
    }
    step("stopping background work") { steps.stopBackground(remainingMs()) }
    step("stopping JDA") {
        steps.shutdownJda()
        // JDA's awaitShutdown(0) means "wait forever", so a spent budget goes straight to forcing.
        val left = remainingMs()
        if (left <= 0 || !steps.awaitJda(left)) {
            log.warn("JDA did not shut down in time; forcing")
            steps.forceJda()
        }
    }
    step("cancelling the handler scope") { steps.cancelHandlers() }
    step("stopping gif workers") { steps.stopWorkers(remainingMs()) }
    step("closing the database") { steps.closeDb(remainingMs()) }
    step("announcing the stop") { steps.announceStopped() }
}

/**
 * The coroutine scope interaction handlers run in. Stopping completes its job: every handler that
 * got in before that is a child the job waits for, and a launch after it is cancelled before it
 * runs, so there is no window between "check if stopping" and "launch" for a handler to slip through.
 */
internal class HandlerScope(context: CoroutineContext) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(context + job)

    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    /** No new handler runs from now on; the ones that started keep going. */
    fun stopAccepting() {
        job.complete()
    }

    /** Waits up to [ms] for every handler to finish; true if they did. Call after [stopAccepting]. */
    fun awaitIdle(ms: Long): Boolean = runBlocking { withTimeoutOrNull(ms) { job.join() } != null }

    fun cancel() = scope.cancel()
}
