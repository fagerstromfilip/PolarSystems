package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.db.MAX_LOG_LEVEL
import net.polarsystems.scan.Reason
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong

private const val UINT_MAX = 4_294_967_295L

/** Cards are posted only at log level 1 or above (with a log channel). */
fun postsCard(effectiveLogLevel: Int): Boolean = effectiveLogLevel >= 1

// ---- Queue (port of queue.rs) ----

/** A Delete-only card of the same author within this time of the last merged one is merged. */
const val MERGE_WINDOW_MS = 10_000L

/** How long a Delete-only card waits before it is posted (to collect a spam wave). */
const val MERGE_HOLD_MS = 3_000L

/** Shortest time between two cards in one guild (Discord allows 5 messages per 5 s per channel). */
private const val MIN_POST_GAP_MS = 1_000L

/** Pause after a failed post, so a broken channel is not hammered. */
private const val ERROR_BACKOFF_MS = 10_000L

/** An idle worker exits after this long. */
private const val WORKER_IDLE_MS = 120_000L

/** A queued card. Times are monotonic milliseconds. */
data class PendingCard(
    var input: CardInput,
    val queuedAt: Long,
    /** When the last message was merged into it ([queuedAt] until then). */
    var lastAt: Long,
)

/** One guild's queue (pure state behind the dispatcher's lock). */
class CardQueue {
    internal val cards = ArrayDeque<PendingCard>()
    var dropped = 0L
        internal set

    /** Identifies the running worker; 0 = none. */
    internal var worker = 0L
    internal val notify = Channel<Unit>(Channel.CONFLATED)

    val size: Int get() = cards.size

    /**
     * Queues [input], merging it into the newest queued card when mergeable; drops the oldest card when full. Returns
     * whether it was merged.
     */
    fun push(input: CardInput, now: Long): Boolean {
        val last = cards.lastOrNull()
        if (last != null && mergeable(last, input, now)) {
            val card = last.input
            val domains = card.domains.toMutableList()
            for (d in input.domains) if (domains.size < MAX_DOMAINS && d !in domains) domains.add(d)
            val risky = card.riskyDomains.toMutableList()
            for (d in input.riskyDomains) if (d in domains && d !in risky) risky.add(d)
            last.input = card.copy(
                extraMessages = (card.extraMessages + 1 + input.extraMessages).coerceAtMost(UINT_MAX),
                score = maxOf(card.score, input.score),
                domains = domains,
                riskyDomains = risky,
                actionError = card.actionError ?: input.actionError,
            )
            last.lastAt = now
            return true
        }
        if (cards.size >= QUEUE_CAPACITY) {
            cards.removeFirst()
            dropped++
        }
        cards.addLast(PendingCard(input, now, now))
        return false
    }

    /** When the front card may be posted (`null` when empty). */
    fun frontReadyAt(): Long? = cards.firstOrNull()?.let { if (it.input.action == ScanAction.DELETE) it.lastAt + MERGE_HOLD_MS else it.queuedAt }

    fun pop(): PendingCard? = cards.removeFirstOrNull()

    /** Whether [card] may absorb [next]: both Delete-only, same guild and author, [next] within [MERGE_WINDOW_MS] of the last merge. */
    private fun mergeable(card: PendingCard, next: CardInput, now: Long): Boolean =
        card.input.action == ScanAction.DELETE &&
            next.action == ScanAction.DELETE &&
            card.input.authorId == next.authorId &&
            card.input.guildId == next.guildId &&
            maxOf(0L, now - card.lastAt) <= MERGE_WINDOW_MS

    companion object {
        /** Cards waiting per guild; beyond this the oldest is dropped. */
        const val QUEUE_CAPACITY = 50
    }
}

/**
 * Per-guild card posting queue.
 *
 * The scanner never posts a card from its event handler: [submit] pushes the card into the guild's bounded queue
 * (drop-oldest, [QUEUE_CAPACITY]) and returns at once, so a slow or rate-limited log channel never holds an event-handler
 * slot. One worker per active guild posts the cards at most once per second and exits after two idle minutes.
 *
 * A spam wave becomes one card: a Delete-only card of the same author that arrives within [MERGE_WINDOW_MS] of the
 * previous one, while that one is still queued, is merged into it (the card then says how many more messages were
 * deleted). Delete-only cards wait [MERGE_HOLD_MS] before they are posted so such a wave can be collected; punishment
 * cards go out right away.
 *
 * The log channel and level are read when the card is posted: no channel or level 0 drops it. Nothing is stored.
 * [scope] runs the workers (the background scope; cancelled at shutdown).
 */
class CardDispatcher(
    private val guilds: GuildsRepo,
    private val sink: CardSink,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val log = LoggerFactory.getLogger(CardDispatcher::class.java)
    private val lock = Any()
    private val queues = HashMap<Long, CardQueue>()

    @Volatile
    private var closing = false

    /**
     * Shutdown: idle workers end at once (instead of waiting out their two idle minutes, which would eat the whole
     * shutdown budget), and workers that still have queued cards drain them without the merge hold and then end.
     */
    fun close() {
        closing = true
        synchronized(lock) { queues.values.forEach { it.notify.trySend(Unit) } }
    }

    /** Queues a card for [guild]. Never blocks. */
    fun submit(guild: Long, input: CardInput) {
        var spawn: Pair<Long, CardQueue>? = null
        synchronized(lock) {
            val q = queues.getOrPut(guild) { CardQueue() }
            if (q.push(input, clock())) log.debug("scanner card merged into a queued one guild={}", guild)
            if (q.dropped > 0) {
                log.warn("scanner card queue full; dropped the oldest guild={} dropped={}", guild, q.dropped)
                q.dropped = 0
            }
            q.notify.trySend(Unit)
            if (q.worker == 0L) {
                q.worker = NEXT_WORKER.getAndIncrement()
                spawn = q.worker to q
            }
        }
        spawn?.let { (id, q) -> spawnWorker(guild, id, q) }
    }

    /** Drops the guild's queued cards (the bot left the guild). */
    fun forget(guild: Long) {
        synchronized(lock) { queues[guild]?.cards?.clear() }
    }

    private fun spawnWorker(guild: Long, id: Long, q: CardQueue) {
        val job = scope.launch {
            try {
                worker(guild, id, q)
            } finally {
                // Whatever ended the worker (incl. a crash), unless a newer worker owns the guild by now.
                synchronized(lock) { if (queues[guild]?.worker == id) queues.remove(guild) }
            }
        }
        // A cancelled scope never starts the body: discard, as Rust does without a runtime.
        if (job.isCancelled) {
            synchronized(lock) { if (queues[guild]?.worker == id) queues.remove(guild) }
            log.debug("no running scope; scanner cards discarded guild={}", guild)
        }
    }

    /** Cards waiting for [guild]. */
    fun queued(guild: Long): Int = synchronized(lock) { queues[guild]?.size ?: 0 }

    private sealed interface Ready {
        /** This worker no longer owns the queue. */
        data object Lost : Ready
        data object Empty : Ready
        data class At(val time: Long) : Ready
    }

    private fun ready(guild: Long, id: Long): Ready = synchronized(lock) {
        val q = queues[guild]
        when {
            q == null || q.worker != id -> Ready.Lost
            else -> q.frontReadyAt()?.let { Ready.At(it) } ?: Ready.Empty
        }
    }

    /** Ends the worker if its queue is still empty (under the lock, so no card is lost). */
    private fun retireIfIdle(guild: Long, id: Long): Boolean = synchronized(lock) {
        val q = queues[guild]
        when {
            q != null && q.worker == id && q.cards.isEmpty() -> {
                queues.remove(guild)
                true
            }
            q != null && q.worker == id -> false
            else -> true
        }
    }

    private fun pop(guild: Long, id: Long): PendingCard? = synchronized(lock) {
        queues[guild]?.takeIf { it.worker == id }?.pop()
    }

    private suspend fun worker(guild: Long, id: Long, q: CardQueue) {
        var nextPost = clock()
        while (true) {
            val readyAt = when (val r = ready(guild, id)) {
                Ready.Lost -> return
                Ready.Empty -> {
                    if (closing && retireIfIdle(guild, id)) return
                    if (closing) continue
                    if (withTimeoutOrNull(WORKER_IDLE_MS) { q.notify.receive() } == null && retireIfIdle(guild, id)) return
                    continue
                }
                is Ready.At -> r.time
            }
            // A merge moves the front card's ready time; re-check after waking.
            val wake = maxOf(if (closing) 0L else readyAt, nextPost)
            val now = clock()
            if (now < wake) {
                delay(wake - now)
                continue
            }
            val card = pop(guild, id) ?: continue
            val ok = post(guild, card.input)
            nextPost = clock() + if (ok) MIN_POST_GAP_MS else ERROR_BACKOFF_MS
        }
    }

    /** Posts one card to the guild's current log channel (level >= 1). Returns false if Discord refused the post. */
    private suspend fun post(guild: Long, input: CardInput): Boolean {
        val settings = try {
            withContext(Dispatchers.IO) { guilds.settings(guild) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("scanner card dropped: cannot read settings guild={} error={}", guild, e.toString())
            return true
        }
        val channel = settings.logChannelId?.takeIf { postsCard(settings.effectiveLogLevel.coerceIn(0, MAX_LOG_LEVEL)) } ?: return true
        return try {
            sink.post(channel, settings.locale, input)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to post scanner card guild={} channel={} error={}", guild, channel, e.toString())
            false
        }
    }

    private companion object {
        val NEXT_WORKER = AtomicLong(1)
    }
}
