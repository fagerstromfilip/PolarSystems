package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.effectiveLogLevel
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong

const val QUEUE_CAPACITY = 500
const val MAX_EMBEDS_PER_MESSAGE = 10
const val FLUSH_INTERVAL_MS = 2_000L
const val WORKER_IDLE_MS = 300_000L

/** Shortest time between two posts to one guild's log channel (Discord allows 5 per 5 s per channel; leaves room for modlog and scanner cards). */
const val MIN_POST_GAP_MS = 1_500L

/** Pause after a failed post, so a broken channel is not hammered. */
const val ERROR_BACKOFF_MS = 10_000L

/** Where log messages go. [post] throws when Discord refuses the post (the worker then backs off). */
fun interface LogGateway {
    /** Posts one message (never pinging anyone): [text] (may be null) and up to ten [embeds]. */
    suspend fun post(channel: Long, text: String?, embeds: List<MessageEmbed>)

    /** The parent of the thread [channel] if it is a cached thread; `null` for anything else. Never blocks. */
    fun threadParent(channel: Long): Long? = null
}

/** Timings (milliseconds); tests shorten them. */
internal data class LogTiming(
    val flushInterval: Long = FLUSH_INTERVAL_MS,
    val workerIdle: Long = WORKER_IDLE_MS,
    val minPostGap: Long = MIN_POST_GAP_MS,
    val errorBackoff: Long = ERROR_BACKOFF_MS,
)

/** Events taken for one message, plus how many were dropped before them. */
internal data class Batch(val events: List<LogEvent>, val dropped: Long)

/** One guild's pending events (pure state; the worker and `submit` share it under the dispatcher's lock). */
internal class GuildQueue {
    val events = ArrayDeque<LogEvent>()

    /** Events dropped since the last batch. */
    var dropped = 0L

    /** The log channel as of the last flush (lets `submit` skip its events early). */
    var logChannel: Long? = null

    /** Log everything as of the last flush (the purge of a changed log channel keeps what that mode posts). */
    var everything = false

    /** Identifies the running worker; 0 = none. */
    var worker = 0L
    val notify = Channel<Unit>(Channel.CONFLATED)

    val size: Int get() = events.size

    /** Appends [event]; when full, drops the oldest event first and counts it. */
    fun push(event: LogEvent) {
        if (events.size >= QUEUE_CAPACITY) {
            events.removeFirst()
            dropped++
        }
        events.addLast(event)
    }

    /**
     * Takes the oldest events while their embeds (a log-everything message is up to [FULL_MESSAGE_MAX_EMBEDS]) add up to at
     * most [MAX_EMBEDS_PER_MESSAGE] (always at least one event), so a batch is one message and [MIN_POST_GAP_MS] spaces
     * posts; resets the dropped counter.
     */
    fun takeBatch(): Batch {
        val taken = ArrayList<LogEvent>(minOf(events.size, MAX_EMBEDS_PER_MESSAGE))
        var embeds = 0
        while (events.isNotEmpty()) {
            val n = embedCount(events.first())
            if (taken.isNotEmpty() && embeds + n > MAX_EMBEDS_PER_MESSAGE) break
            taken += events.removeFirst()
            embeds += n
        }
        val d = dropped
        dropped = 0
        return Batch(taken, d)
    }
}

/**
 * True if [event] may be posted to [logChannel] by the bot [bot]: never the bot's own doings, never anything in the log
 * channel or a thread created under it.
 */
internal fun mayPost(event: LogEvent, logChannel: Long?, bot: Long, everything: Boolean = false): Boolean {
    // Log-everything extras (and the bot's own doings, wrapped as Own) only while the mode is on.
    if (event.requiresEverything && !everything) return false
    if (event.actorId == bot) return false
    if (logChannel == null) return true
    if (event.channelId == logChannel) return false
    val inner = if (event is LogEvent.Own) event.inner else event
    return !(inner is LogEvent.ThreadChange && inner.parentId == logChannel)
}

/**
 * Keeps the events a guild at [level] with [logChannel] posts. [threadParent] answers whether a channel is a thread
 * (cached) and under which channel: an event in a thread under the log channel is dropped too. An unknown channel
 * (not a cached thread) is kept, as Rust, which cannot know a thread's parent for a message event either.
 */
internal fun filterBatch(
    events: List<LogEvent>,
    level: Int,
    logChannel: Long,
    bot: Long,
    everything: Boolean = false,
    threadParent: (Long) -> Long? = { null },
): List<LogEvent> {
    val parents = HashMap<Long, Long?>()
    return events.filter { e ->
        isLogged(level, e) && mayPost(e, logChannel, bot, everything) && e.channelId.let { ch ->
            ch == null || (if (parents.containsKey(ch)) parents[ch] else runCatching { threadParent(ch) }.getOrNull().also { parents[ch] = it }) != logChannel
        }
    }
}

/**
 * Batched per-guild log posting (port of `logging/dispatcher.rs`).
 *
 * [submit] never blocks: it pushes into the guild's bounded queue ([QUEUE_CAPACITY], drop-oldest with a counter) under a
 * short never-suspending lock. One worker per active guild (running in [scope]) flushes every [FLUSH_INTERVAL_MS] or at
 * [MAX_EMBEDS_PER_MESSAGE] events and exits after [WORKER_IDLE_MS]. Memory is bounded by active guilds x
 * [QUEUE_CAPACITY]; an idle guild's entry is removed when its worker exits.
 *
 * At flush time the worker reads the guild's settings (log channel, level), drops events that happened in the log
 * channel (or a thread under it) and events now above the level, and posts the rest as one message per chunk, with "N
 * events dropped" as the message text when the queue overflowed. Chunks are re-fitted to Discord's UTF-16 limits first
 * ([sendableMessages]). The worker never posts more than once per [MIN_POST_GAP_MS]. Nothing is ever stored.
 */
class LogDispatcher internal constructor(
    private val gateway: LogGateway,
    private val guilds: GuildsRepo,
    private val botUserId: Long,
    private val scope: CoroutineScope,
    private val timing: LogTiming,
    private val clock: () -> Long,
) {
    constructor(gateway: LogGateway, guilds: GuildsRepo, botUserId: Long, scope: CoroutineScope) :
        this(gateway, guilds, botUserId, scope, LogTiming(), { System.nanoTime() / 1_000_000 })

    private val log = LoggerFactory.getLogger(LogDispatcher::class.java)
    private val lock = Any()
    private val queues = HashMap<Long, GuildQueue>()

    @Volatile
    private var closing = false

    /**
     * Shutdown: idle workers end at once (instead of waiting out their idle time, which would eat the whole shutdown
     * budget), and workers with queued events flush them without the collection wait and then end.
     */
    fun close() {
        closing = true
        synchronized(lock) { queues.values.forEach { it.notify.trySend(Unit) } }
    }

    /** Queues [event] for [guild] (the caller has already checked the guild's level). Never blocks. */
    fun submit(guild: Long, event: LogEvent) {
        if (event.actorId == botUserId) return
        var spawn: Pair<Long, GuildQueue>? = null
        synchronized(lock) {
            val q = queues.getOrPut(guild) { GuildQueue() }
            // The everything-only extras are checked against the settings at flush (they are not known here).
            if (!mayPost(event, q.logChannel, botUserId, everything = true)) return
            q.push(event)
            q.notify.trySend(Unit)
            if (q.worker == 0L) {
                q.worker = NEXT_WORKER.getAndIncrement()
                spawn = q.worker to q
            }
        }
        spawn?.let { (id, q) -> spawnWorker(guild, id, q) }
    }

    /** Drops the guild's queued events (the bot left the guild). */
    fun forget(guild: Long) {
        synchronized(lock) { queues[guild]?.let { it.events.clear(); it.dropped = 0 } }
    }

    /** Events waiting for [guild]. */
    fun queued(guild: Long): Int = synchronized(lock) { queues[guild]?.size ?: 0 }

    /** Guilds with a queue entry (a running worker). */
    internal fun activeGuilds(): Int = synchronized(lock) { queues.size }

    private fun spawnWorker(guild: Long, id: Long, q: GuildQueue) {
        val job = scope.launch {
            try {
                worker(guild, id, q)
            } finally {
                // Whatever ended the worker (incl. a crash), unless a newer worker owns the guild by now.
                synchronized(lock) { if (queues[guild]?.worker == id) queues.remove(guild) }
            }
        }
        // A scope cancelled before dispatch never runs the body (nor its finally): forget the queue then.
        job.invokeOnCompletion { synchronized(lock) { if (queues[guild]?.worker == id) queues.remove(guild) } }
        if (job.isCancelled) {
            synchronized(lock) { if (queues[guild]?.worker == id) queues.remove(guild) }
            log.debug("no running scope; log events discarded guild={}", guild)
        }
    }

    /** Ends the worker if its queue is still empty (under the lock, so no event is lost). */
    private fun retireIfIdle(guild: Long, id: Long): Boolean = synchronized(lock) {
        val q = queues[guild]
        when {
            q != null && q.worker == id && q.events.isEmpty() -> {
                queues.remove(guild)
                true
            }
            q != null && q.worker == id -> false
            else -> true
        }
    }

    private fun lost(guild: Long, id: Long): Boolean = synchronized(lock) { queues[guild]?.worker != id }

    private fun takeBatch(guild: Long, id: Long): Batch? = synchronized(lock) {
        queues[guild]?.takeIf { it.worker == id }?.takeBatch()
    }

    private fun setLogChannel(guild: Long, id: Long, channel: Long?, everything: Boolean) = synchronized(lock) {
        val q = queues[guild]?.takeIf { it.worker == id } ?: return@synchronized
        q.logChannel = channel
        q.everything = everything
        // Purge queued events that happened in the (new) log channel, and the extras of a mode that was turned off.
        q.events.removeAll { !mayPost(it, channel, botUserId, everything) }
    }

    private fun clear(guild: Long, id: Long) = synchronized(lock) {
        queues[guild]?.takeIf { it.worker == id }?.let { it.events.clear(); it.dropped = 0 }
    }

    private suspend fun worker(guild: Long, id: Long, q: GuildQueue) {
        var nextPost = clock()
        var backingOff = false
        while (true) {
            // Idle: wait for the first event.
            while (queued(guild) == 0) {
                if (lost(guild, id)) return
                if (closing) {
                    if (retireIfIdle(guild, id)) return
                    continue
                }
                if (withTimeoutOrNull(timing.workerIdle) { q.notify.receive() } == null && retireIfIdle(guild, id)) return
            }
            // Collect for up to the flush interval, or until a full message is queued (not at shutdown).
            val deadline = clock() + timing.flushInterval
            while (!closing && queued(guild) < MAX_EMBEDS_PER_MESSAGE) {
                val left = deadline - clock()
                if (left <= 0 || withTimeoutOrNull(left) { q.notify.receive() } == null) break
            }
            // Shutdown cuts a failed post's backoff short (the gap after a good post is kept).
            var wait = nextPost - clock()
            while (wait > 0 && !(closing && backingOff)) {
                if (backingOff) {
                    withTimeoutOrNull(wait) { q.notify.receive() }
                } else {
                    delay(wait)
                }
                wait = nextPost - clock()
            }
            val batch = takeBatch(guild, id) ?: return
            val ok = flush(guild, id, batch)
            backingOff = !ok
            nextPost = clock() + if (ok) timing.minPostGap else timing.errorBackoff
        }
    }

    /** Posts one batch. Returns false if Discord refused a post. */
    private suspend fun flush(guild: Long, id: Long, batch: Batch): Boolean {
        val settings: GuildSettings = try {
            withContext(Dispatchers.IO) { guilds.settings(guild) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("log flush: cannot read settings; batch dropped guild={} error={}", guild, e.toString())
            return true
        }
        setLogChannel(guild, id, settings.logChannelId, settings.logEverything)
        // Log everything counts as level 10 whatever the stored level.
        val level = settings.effectiveLogLevel
        val channel = settings.logChannelId?.takeIf { level > 0 }
        if (channel == null) {
            // Logging is off: nothing queued can ever be posted.
            clear(guild, id)
            return true
        }
        val events = filterBatch(batch.events, level, channel, botUserId, settings.logEverything, gateway::threadParent)
        val embeds = ArrayList<MessageEmbed>(events.size)
        for (e in events) {
            try {
                embeds += toEmbeds(e)
            } catch (ex: Exception) {
                log.warn("log event not formatted; skipped guild={} error={}", guild, ex.toString())
            }
        }
        var text: String? = if (batch.dropped > 0) logT("log-events-dropped", mapOf("count" to batch.dropped)) else null
        val messages = sendableMessages(pack(embeds)).ifEmpty { if (text != null) listOf(emptyList()) else emptyList() }
        for (message in messages) {
            try {
                gateway.post(channel, text, message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("failed to post log batch guild={} channel={} error={}", guild, channel, e.toString())
                return false
            }
            text = null
        }
        return true
    }

    private companion object {
        val NEXT_WORKER = AtomicLong(1)
    }
}
