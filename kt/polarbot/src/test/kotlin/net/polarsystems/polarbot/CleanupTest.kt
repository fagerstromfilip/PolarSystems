package net.polarsystems.polarbot

import org.slf4j.LoggerFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CleanupTest {
    private val log = LoggerFactory.getLogger(CleanupTest::class.java)
    private val ms = 1_000_000L

    private class Harness(var nowMs: Long = 0, val sleepsFully: Boolean = true) {
        val calls = mutableListOf<String>()
        val waits = mutableListOf<Long>()
        /** A wait that never succeeds: burns its whole budget on the fake clock. */
        fun wait(name: String, budget: Long): Boolean {
            calls += name; waits += budget
            if (sleepsFully) nowMs += budget
            return false
        }
    }

    private fun steps(h: Harness, closeDb: (Long) -> Unit = { h.calls += "db" }) = CleanupSteps(
        stopAccepting = { h.calls += "stop" },
        awaitHandlers = { h.wait("handlers", it) },
        shutdownJda = { h.calls += "jda.shutdown" },
        awaitJda = { h.wait("jda.await", it) },
        forceJda = { h.calls += "jda.force" },
        cancelHandlers = { h.calls += "cancel" },
        stopWorkers = { h.wait("workers", it) },
        closeDb = closeDb,
    )

    @Test
    fun handlersAreAwaitedBeforeJdaStops() {
        val h = Harness(sleepsFully = false)
        runCleanup(log, steps(h), 10_000) { h.nowMs * ms }
        assertEquals(
            listOf("stop", "handlers", "jda.shutdown", "jda.await", "jda.force", "cancel", "workers", "db"),
            h.calls,
        )
    }

    @Test
    fun totalTimeIsBoundedBySingleDeadline() {
        val h = Harness()
        runCleanup(log, steps(h), 10_000) { h.nowMs * ms }
        assertTrue(h.waits.sum() <= 10_000, "waited ${h.waits}")
        assertEquals(10_000, h.waits[0])
        assertEquals(0, h.waits[1])
        assertTrue(h.nowMs <= 10_000)
        assertTrue("db" in h.calls && "jda.force" in h.calls)
    }

    @Test
    fun dbClosesEvenIfEarlierStepsThrow() {
        val h = Harness(sleepsFully = false)
        val s = CleanupSteps(
            stopAccepting = { error("boom") },
            awaitHandlers = { error("boom") },
            shutdownJda = { error("boom") },
            awaitJda = { true },
            forceJda = { },
            cancelHandlers = { error("boom") },
            stopWorkers = { error("boom") },
            closeDb = { h.calls += "db" },
        )
        runCleanup(log, s, 10_000) { 0L }
        assertEquals(listOf("db"), h.calls)
    }

    @Test
    fun jdaIsForcedWhenTheBudgetIsSpent() {
        val h = Harness()
        val forever = mutableListOf<Long>()
        val s = CleanupSteps(
            stopAccepting = { },
            awaitHandlers = { h.wait("handlers", it) },
            shutdownJda = { },
            // JDA's awaitShutdown(0) means "wait forever".
            awaitJda = { ms -> if (ms <= 0) forever += ms; true },
            forceJda = { h.calls += "jda.force" },
            cancelHandlers = { },
            stopWorkers = { },
            closeDb = { },
        )
        runCleanup(log, s, 10_000) { h.nowMs * ms }
        assertTrue(forever.isEmpty(), "awaitJda called with $forever")
        assertTrue("jda.force" in h.calls)
    }

    @Test
    fun everyWaitIsInsideTheDeadline() {
        val h = Harness()
        val s = CleanupSteps(
            stopAccepting = { },
            awaitHandlers = { h.wait("handlers", minOf(it, 3_000)) },
            shutdownJda = { },
            awaitJda = { h.wait("jda.await", it) },
            forceJda = { },
            cancelHandlers = { },
            stopWorkers = { h.wait("workers", it) },
            closeDb = { h.wait("db", it) },
            announceStopped = { },
        )
        runCleanup(log, s, 10_000) { h.nowMs * ms }
        assertEquals(listOf("handlers", "jda.await", "workers", "db"), h.calls)
        assertTrue(h.nowMs <= 10_000, "took ${h.nowMs} ms: ${h.waits}")
    }

    @Test
    fun handlersStartedJustBeforeStoppingAreAwaited() {
        val scope = HandlerScope(Dispatchers.Default)
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val lateRan = AtomicBoolean(false)
        val early = scope.launch { started.complete(Unit); release.await() }
        runBlocking { started.await() }
        scope.stopAccepting()
        // Launched between "stopping" and the job being done: either refused or waited for, never orphaned.
        val late = scope.launch { lateRan.set(true); release.await() }
        assertFalse(scope.awaitIdle(100), "idle while a handler still runs")
        release.complete(Unit)
        assertTrue(scope.awaitIdle(5_000))
        runBlocking { late.join() }
        assertTrue(early.isCompleted && late.isCompleted)
        // Once idle, the door is shut.
        lateRan.set(false)
        runBlocking { scope.launch { lateRan.set(true) }.join() }
        assertFalse(lateRan.get(), "a handler launched after the scope is done must not run")
    }

    @Test
    fun stoppedIsAnnouncedLastAfterTheDbCloses() {
        val h = Harness(sleepsFully = false)
        val s = CleanupSteps(
            stopAccepting = { }, awaitHandlers = { true }, shutdownJda = { }, awaitJda = { true },
            forceJda = { }, cancelHandlers = { }, stopWorkers = { },
            closeDb = { h.calls += "db" },
            announceStopped = { h.calls += "stopped" },
        )
        runCleanup(log, s, 10_000) { 0L }
        assertEquals(listOf("db", "stopped"), h.calls)
    }

    @Test
    fun backgroundWorkStartedDuringTheDrainRunsBeforeJdaStopsWithinTheDeadline() {
        val h = Harness()
        val s = CleanupSteps(
            // Background is still open here: nothing cancels it before the drain.
            stopAccepting = { h.calls += "stop" },
            awaitHandlers = { ms -> h.calls += "handlers"; h.calls += "modlog.launched"; h.nowMs += minOf(ms, 4_000); true },
            stopBackground = { ms -> h.calls += "modlog.ran"; h.wait("background", ms) },
            shutdownJda = { h.calls += "jda.shutdown" },
            awaitJda = { h.wait("jda.await", it) },
            forceJda = { h.calls += "jda.force" },
            cancelHandlers = { },
            stopWorkers = { },
            closeDb = { h.calls += "db" },
        )
        runCleanup(log, s, 10_000) { h.nowMs * ms }
        assertEquals(
            listOf("stop", "handlers", "modlog.launched", "modlog.ran", "background", "jda.shutdown", "jda.force", "db"),
            h.calls.filter { it != "jda.await" },
        )
        assertTrue(h.waits.sum() + 4_000 <= 10_000, "waited ${h.waits}")
        assertTrue(h.nowMs <= 10_000, "took ${h.nowMs} ms")
    }
}
