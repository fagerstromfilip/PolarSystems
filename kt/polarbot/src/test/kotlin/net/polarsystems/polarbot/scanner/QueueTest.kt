package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.openTempDb
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun card(author: Long, action: ScanAction, domain: String) = CardInput(
    guildId = 1,
    channelId = 2,
    messageId = null,
    authorId = author,
    score = 91,
    action = action,
    content = "spam",
    reasons = emptyList(),
    domains = listOf(domain, "twitter.com"),
    riskyDomains = listOf(domain),
    extraMessages = 0,
    pingRoles = emptyList(),
    actionError = null,
    undoable = false,
)

class QueueTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun consecutiveDeleteCardsOfOneAuthorMerge() {
        val q = CardQueue()
        val t0 = 1_000_000L
        assertFalse(q.push(card(5, ScanAction.DELETE, "a.example"), t0))
        assertTrue(q.push(card(5, ScanAction.DELETE, "b.example"), t0 + MERGE_WINDOW_MS / 2))
        // The window runs from the last merge.
        assertTrue(q.push(card(5, ScanAction.DELETE, "a.example"), t0 + MERGE_WINDOW_MS / 2 + MERGE_WINDOW_MS))
        assertEquals(1, q.size)
        val merged = q.cards[0].input
        assertEquals(2, merged.extraMessages)
        assertEquals(listOf("a.example", "twitter.com", "b.example"), merged.domains)
        assertEquals(listOf("a.example", "b.example"), merged.riskyDomains)
        // The hold restarts with every merge.
        assertEquals(t0 + MERGE_WINDOW_MS / 2 + MERGE_WINDOW_MS + MERGE_HOLD_MS, q.frontReadyAt())

        // Too late, another author, or not Delete-only: a new card.
        val late = t0 + 3 * MERGE_WINDOW_MS
        assertFalse(q.push(card(5, ScanAction.DELETE, "a.example"), late))
        assertFalse(q.push(card(6, ScanAction.DELETE, "a.example"), late))
        assertFalse(q.push(card(6, ScanAction.TIMEOUT, "a.example"), late))
        assertFalse(q.push(card(6, ScanAction.DELETE, "a.example"), late))
        assertEquals(5, q.size)
        // A punishment card is ready at once.
        val p = CardQueue()
        p.push(card(6, ScanAction.TIMEOUT, "a.example"), t0)
        assertEquals(t0, p.frontReadyAt())
    }

    @Test
    fun mergeKeepsTheHighestScoreAndTheFirstError() {
        val q = CardQueue()
        q.push(card(5, ScanAction.DELETE, "a.example").copy(score = 70, actionError = null), 0)
        q.push(card(5, ScanAction.DELETE, "b.example").copy(score = 95, actionError = "boom", extraMessages = 3), 1)
        q.push(card(5, ScanAction.DELETE, "c.example").copy(score = 80, actionError = "later"), 2)
        val merged = q.cards.single().input
        assertEquals(95, merged.score)
        assertEquals("boom", merged.actionError)
        assertEquals(1 + 3 + 1, merged.extraMessages)
    }

    @Test
    fun queueIsBoundedAndDropsOldest() {
        val q = CardQueue()
        for (i in 0 until CardQueue.QUEUE_CAPACITY + 7L) q.push(card(100 + i, ScanAction.LOG, "a.example"), 0)
        assertEquals(CardQueue.QUEUE_CAPACITY, q.size)
        assertEquals(7, q.dropped)
        assertEquals(107L, q.pop()?.input?.authorId)
    }

    @Test
    fun submitNeverBlocksAndDropsWithoutLogChannel() = runBlocking {
        // No settings row => no log channel: the worker drops the card without posting anything.
        val posted = Collections.synchronizedList(mutableListOf<CardInput>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val d = CardDispatcher(GuildsRepo(openTempDb(tmp)), { _, _, input -> posted += input }, scope)
            d.submit(1, card(5, ScanAction.TIMEOUT, "a.example"))
            d.submit(1, card(5, ScanAction.KICK, "a.example"))
            assertTrue(d.queued(1) >= 1)
            val until = System.nanoTime() + 5_000_000_000L
            while (d.queued(1) > 0 && System.nanoTime() < until) delay(20)
            assertEquals(0, d.queued(1))
            assertTrue(posted.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aCardIsPostedToTheLogChannelAtLevelOneOrAbove() = runBlocking {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        guilds.setLogChannel(1, 99)
        guilds.setLogLevel(1, 1)
        val posted = Collections.synchronizedList(mutableListOf<Pair<Long, CardInput>>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val d = CardDispatcher(guilds, { channel, _, input -> posted += channel to input }, scope)
            d.submit(1, card(5, ScanAction.BAN, "a.example"))
            val until = System.nanoTime() + 5_000_000_000L
            while (posted.isEmpty() && System.nanoTime() < until) delay(20)
            assertEquals(99L, posted.single().first)

            // Level 0: dropped.
            guilds.setLogLevel(1, 0)
            d.submit(1, card(6, ScanAction.BAN, "a.example"))
            delay(1_500)
            assertEquals(1, posted.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aFailedPostIsNotRetriedAndTheWorkerBacksOff() = runBlocking {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        guilds.setLogChannel(1, 99)
        var attempts = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val d = CardDispatcher(guilds, { _, _, _ -> attempts++; throw IllegalStateException("channel gone") }, scope)
            d.submit(1, card(5, ScanAction.BAN, "a.example"))
            d.submit(1, card(6, ScanAction.BAN, "a.example"))
            delay(1_500)
            // The first post failed; the second waits out the error backoff.
            assertEquals(1, attempts)
            assertEquals(1, d.queued(1))
            d.forget(1)
            assertEquals(0, d.queued(1))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun closeEndsIdleWorkersAtOnce() = runBlocking {
        val guilds = GuildsRepo(openTempDb(tmp))
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        try {
            val d = CardDispatcher(guilds, { _, _, _ -> }, scope)
            d.submit(1, card(5, ScanAction.BAN, "a.example")) // dropped (no log channel); the worker now idles
            val until = System.nanoTime() + 5_000_000_000L
            while (d.queued(1) > 0 && System.nanoTime() < until) delay(20)
            delay(100)
            assertTrue(job.children.any { it.isActive })
            d.close()
            val t0 = System.nanoTime()
            kotlinx.coroutines.withTimeout(2_000) { job.children.toList().forEach { it.join() } }
            assertTrue(System.nanoTime() - t0 < 2_000_000_000L)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun closeDrainsQueuedCardsWithoutTheMergeHold() = runBlocking {
        val guilds = GuildsRepo(openTempDb(tmp))
        guilds.setLogChannel(1, 99)
        val posted = Collections.synchronizedList(mutableListOf<CardInput>())
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        try {
            val d = CardDispatcher(guilds, { _, _, input -> posted += input }, scope)
            // Delete-only cards are held for 3 s to collect a spam wave; at shutdown they go out at once.
            d.submit(1, card(5, ScanAction.DELETE, "a.example"))
            d.submit(1, card(6, ScanAction.DELETE, "a.example"))
            d.close()
            kotlinx.coroutines.withTimeout(2_900) { job.children.toList().forEach { it.join() } }
            assertEquals(2, posted.size)
            assertEquals(0, d.queued(1))
        } finally {
            scope.cancel()
        }
    }
}
