package net.polarsystems.polarbot.visibility

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VisibilityServiceTest {
    @Test
    fun statesAreSingleUseAndBounded() {
        val vis = testVisibility(secrets = null)
        assertTrue(vis.consumeState("a", 100, 0))
        assertFalse(vis.consumeState("a", 100, 50))
        assertTrue(vis.consumeState("b", 100, 50))
        // Expired entries are pruned; an expired state never verifies anyway.
        assertTrue(vis.consumeState("a", 300, 200))
        for (i in 0 until MAX_USED_STATES - 1) assertTrue(vis.consumeState("s$i", 1_000, 250))
        // Full: refuse instead of growing.
        assertFalse(vis.consumeState("one-more", 1_000, 250))
        // Room again once they expire.
        assertTrue(vis.consumeState("one-more", 2_000, 1_000))
    }

    @Test
    fun retryDelaysDouble() {
        assertEquals(SYNC_MIN_INTERVAL_MS, retryDelayMs(1))
        assertEquals(SYNC_MIN_INTERVAL_MS * 2, retryDelayMs(2))
        assertEquals(SYNC_MIN_INTERVAL_MS * 4, retryDelayMs(3))
        assertTrue(retryDelayMs(Int.MAX_VALUE) <= SYNC_MIN_INTERVAL_MS * 64)
        assertEquals(SYNC_MIN_INTERVAL_MS, retryDelayMs(0))
    }

    @Test
    fun revokedFlag() {
        val vis = testVisibility(secrets = null)
        assertFalse(vis.isRevoked(5))
        vis.markRevoked(5)
        assertTrue(vis.isRevoked(5))
        assertFalse(vis.isRevoked(6))
        vis.clearRevoked(5)
        assertFalse(vis.isRevoked(5))
    }

    @Test
    fun noSecretsNoSync() = runBlocking {
        val runs = AtomicInteger()
        val vis = testVisibility(secrets = null) { runs.incrementAndGet(); true }
        vis.requestSync(1)
        delay(100)
        assertEquals(0, runs.get())
        assertFalse(vis.syncAlive(1))
    }

    @Test
    fun burstIsCoalescedIntoOneFollowUpSync() = runBlocking {
        val runs = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val vis = testVisibility(minIntervalMs = 50) {
            if (runs.incrementAndGet() == 1) gate.await()
            true
        }
        vis.requestSync(7)
        withTimeout(2_000) { while (runs.get() == 0) delay(5) }
        // Requests while the first sync runs only set the flag.
        repeat(20) { vis.requestSync(7) }
        gate.complete(Unit)
        withTimeout(2_000) { while (vis.syncAlive(7)) delay(5) }
        assertEquals(2, runs.get())
    }

    @Test
    fun failedSyncIsRetriedThenGivesUp() = runBlocking {
        val runs = AtomicInteger()
        val vis = testVisibility(minIntervalMs = 5) { runs.incrementAndGet(); false }
        vis.requestSync(9)
        withTimeout(5_000) { while (vis.syncAlive(9)) delay(5) }
        assertEquals(1 + SYNC_RETRIES, runs.get())
    }

    @Test
    fun aThrowingSyncCountsAsFailed() = runBlocking {
        val runs = AtomicInteger()
        val vis = testVisibility(minIntervalMs = 5) { if (runs.incrementAndGet() == 1) error("boom") else true }
        vis.requestSync(3)
        withTimeout(5_000) { while (vis.syncAlive(3)) delay(5) }
        assertEquals(2, runs.get())
    }
}
