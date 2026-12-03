package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.logging.LogEvent.*
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun gateway(n: Int) = Gateway(n.toString())

private fun kind(e: LogEvent) = (e as? Gateway)?.kind.orEmpty()

private data class Post(val channel: Long, val text: String?, val embeds: List<MessageEmbed>)

private class FakeGateway(private val parents: Map<Long, Long> = emptyMap()) : LogGateway {
    val posts: MutableList<Post> = Collections.synchronizedList(mutableListOf())
    val attempts = java.util.concurrent.atomic.AtomicInteger()

    @Volatile
    var failing = false

    @Volatile
    var hang = false

    override suspend fun post(channel: Long, text: String?, embeds: List<MessageEmbed>) {
        attempts.incrementAndGet()
        if (hang) awaitCancellation()
        if (failing) throw IllegalStateException("channel gone")
        // JDA's own send-time checks: throws for an embed or message over the limits.
        net.dv8tion.jda.api.utils.messages.MessageCreateBuilder().apply {
            text?.let { setContent(it) }
            setEmbeds(embeds)
        }.build()
        posts += Post(channel, text, embeds)
    }

    override fun threadParent(channel: Long): Long? = parents[channel]
}

private val FAST = LogTiming(flushInterval = 60, workerIdle = 60_000, minPostGap = 5, errorBackoff = 10_000)

private suspend fun until(ms: Long = 5_000, cond: () -> Boolean) {
    val end = System.nanoTime() + ms * 1_000_000
    while (!cond() && System.nanoTime() < end) delay(10)
}

class DispatcherTest {
    @TempDir
    lateinit var tmp: Path

    private val scopes = mutableListOf<CoroutineScope>()

    private fun scope(job: Job = SupervisorJob()) = CoroutineScope(job + Dispatchers.Default).also { scopes += it }

    private fun guildsWith(level: Int = 10, channel: Long? = 100): GuildsRepo {
        val g = GuildsRepo(openTempDb(tmp))
        if (channel != null) g.setLogChannel(1, channel)
        g.setLogLevel(1, level)
        return g
    }

    private fun dispatcher(g: FakeGateway, guilds: GuildsRepo, scope: CoroutineScope, bot: Long = 999, timing: LogTiming = FAST) =
        LogDispatcher(g, guilds, bot, scope, timing) { System.nanoTime() / 1_000_000 }

    @org.junit.jupiter.api.AfterEach
    fun stop() = scopes.forEach { it.cancel() }

    // ---- ports of the Rust tests ----

    @Test
    fun dispatcherDropsOldestWhenFull() {
        val q = GuildQueue()
        for (i in 0 until QUEUE_CAPACITY + 37) q.push(gateway(i))
        assertEquals(QUEUE_CAPACITY, q.size)
        val first = q.takeBatch()
        assertEquals(37L, first.dropped)
        // The oldest 37 are gone; the batch starts right after them, in order.
        assertEquals((37 until 47).map { it.toString() }, first.events.map(::kind))
        // The counter resets once reported.
        assertEquals(0L, q.takeBatch().dropped)
        assertEquals(QUEUE_CAPACITY - 20, q.size)
        // The newest event survived.
        val rest = generateSequence { q.takeBatch().events.takeIf { it.isNotEmpty() } }.flatten().toList()
        assertEquals((QUEUE_CAPACITY + 36).toString(), kind(rest.last()))
    }

    @Test
    fun aBatchStopsAtAboutTenEmbedsNotTenEvents() {
        val q = GuildQueue()
        val long = "x".repeat(5_000) // 4 embeds each: 3 of text and one of extras
        val extras = MessageExtras(listOf(AttachmentInfo("a.png", 1, "https://cdn.discordapp.com/a.png")))
        repeat(5) { q.push(LogEvent.FullMessage(false, 20, it.toLong(), 30, long, null, extras)) }
        q.push(gateway(1))
        assertEquals(listOf(2, 2, 2), (0 until 3).map { q.takeBatch().events.size })
        // One oversized event is still taken alone.
        assertEquals(0, q.size)
        q.push(LogEvent.FullMessage(false, 20, 9, 30, long, null, extras))
        assertEquals(1, q.takeBatch().events.size)
    }

    @Test
    fun dispatcherBatchesUpTo10() {
        val q = GuildQueue()
        for (i in 0 until 25) q.push(gateway(i))
        assertEquals(listOf(10, 10, 5, 0), (0 until 4).map { q.takeBatch().events.size })
        assertEquals(MESSAGE_EMBEDS_MAX, MAX_EMBEDS_PER_MESSAGE)
        // Even at maximum size, a batch fits Discord's per-message limits once packed.
        val huge = samples("ü".repeat(10_000), 300).let { s -> List(MAX_EMBEDS_PER_MESSAGE) { toEmbed(s[it % s.size]) } }
        for (msg in pack(huge)) {
            assertTrue(msg.size <= MAX_EMBEDS_PER_MESSAGE)
            assertTrue(msg.sumOf { embedChars(it) } <= MESSAGE_EMBEDS_TOTAL_MAX)
        }
    }

    @Test
    fun neverLogsOwnLogChannel() {
        val bot = 999L
        val log = 100L // `samples` puts events in channel 100.
        val other = 555L
        val events = samples("x", 1)
        for (e in events) {
            val inLog = e.channelId == log || (e is ThreadChange && e.parentId == log)
            assertEquals(!inLog, mayPost(e, log, bot), "$e")
            assertTrue(mayPost(e, other, bot), "$e")
            assertTrue(mayPost(e, null, bot), "$e")
        }
        // A thread created under the log channel is skipped too.
        assertFalse(mayPost(events[23], log, bot))
        // The bot's own messages and edits, wherever they are.
        val own = MessageCreate(other, 1, bot, "card", emptyList())
        assertFalse(mayPost(own, log, bot))
        assertFalse(mayPost(own, null, bot))
        assertFalse(mayPost(MessageEdit(other, 1, bot, null, "x"), null, bot))

        // `filterBatch` applies both rules plus the level.
        val kept = filterBatch(events, 10, log, bot)
        assertTrue(kept.all { it.channelId != log })
        assertTrue(kept.any { it.channelId == null })
        val low = filterBatch(events, 2, other, bot)
        assertTrue(low.all { minLevel(it) <= 2 })
        assertEquals(2, low.size)
    }

    @Test
    fun submitSkipsBotAndKnownLogChannel() = runBlocking {
        val g = FakeGateway()
        val bot = 999L
        val d = dispatcher(g, guildsWith(), scope(), bot)
        d.submit(1, MessageCreate(5, 6, bot, "own", emptyList()))
        assertEquals(0, d.queued(1))
        assertEquals(0, d.activeGuilds())

        // Once the worker knows the log channel, `submit` skips its events at once.
        d.submit(1, gateway(0))
        until { g.posts.isNotEmpty() }
        assertEquals(1, g.posts.size)
        for (e in samples("x", 1).filter { it.channelId == 100L }) {
            d.submit(1, e)
            assertEquals(0, d.queued(1), "$e")
        }
        // Bounded however much is submitted.
        for (i in 0 until 2 * QUEUE_CAPACITY) d.submit(1, gateway(i))
        assertTrue(d.queued(1) <= QUEUE_CAPACITY)
    }

    @Test
    fun theScannerPipelineSeamPostsEveryScanScoreThroughTheDispatcher() = runBlocking {
        val g = FakeGateway()
        val d = dispatcher(g, guildsWith(level = 9, channel = 100), scope())
        scanScoreLog(d).log(1, net.polarsystems.polarbot.scanner.ScanScoreEvent(20, 5, 30, 12, listOf("reason one")))
        until { g.posts.isNotEmpty() }
        val embed = g.posts.single().embeds.single()
        assertTrue(embed.fields.any { it.value?.contains("12") == true } || embed.description?.contains("12") == true, "$embed")
        assertTrue(embed.toData().toString().contains("reason one"))
        // Below level 9 the worker's level gate drops it.
        val low = FakeGateway()
        val l = dispatcher(low, guildsWith(level = 8, channel = 100), scope())
        scanScoreLog(l).log(1, net.polarsystems.polarbot.scanner.ScanScoreEvent(20, 5, 30, 12, listOf("reason one")))
        until(300) { low.posts.isNotEmpty() }
        assertTrue(low.posts.isEmpty())
    }

    @Test
    fun workerDiscardsBatchWhenLoggingIsOff() = runBlocking {
        // No settings row => no log channel: the worker drops the queue without posting, and keeps running until idle.
        val g = FakeGateway()
        val d = dispatcher(g, GuildsRepo(openTempDb(tmp)), scope())
        for (i in 0 until 3) d.submit(1, gateway(i))
        assertEquals(3, d.queued(1))
        until { d.queued(1) == 0 }
        assertEquals(0, d.queued(1))
        assertEquals(1, d.activeGuilds()) // a worker is registered for the guild, exactly one
        assertTrue(g.posts.isEmpty())
        assertEquals(0, g.attempts.get())
    }

    // ---- posting ----

    @Test
    fun postsOneMessageOfUpTo10EmbedsWithTheLevelFooter() = runBlocking {
        val g = FakeGateway()
        val d = dispatcher(g, guildsWith(), scope())
        for (i in 0 until 25) d.submit(1, gateway(i))
        until { g.posts.sumOf { it.embeds.size } == 25 }
        assertEquals(25, g.posts.sumOf { it.embeds.size })
        assertTrue(g.posts.all { it.channel == 100L && it.embeds.size <= 10 && it.text == null })
    }

    @Test
    fun eventsAboveTheLevelAreDroppedAtFlushTime() = runBlocking {
        val g = FakeGateway()
        val guilds = guildsWith(level = 2, channel = 555)
        val d = dispatcher(g, guilds, scope())
        for (e in samples("x", 1)) d.submit(1, e)
        until { g.posts.isNotEmpty() }
        delay(200)
        val titles = g.posts.flatMap { it.embeds }
        assertEquals(2, titles.size) // the two level <= 2 variants (scanner action, bot moderation)
        assertEquals(0, d.queued(1))
    }

    @Test
    fun eventsInTheLogChannelAndThreadsUnderItAreNeverPosted() = runBlocking {
        // Review Focus 1: no feedback loop.
        val g = FakeGateway(parents = mapOf(777L to 100L, 888L to 300L))
        val d = dispatcher(g, guildsWith(), scope())
        val inLog = MessageCreate(100, 1, 5, "in the log channel", emptyList())
        val inThreadUnderLog = MessageCreate(777, 2, 5, "in a thread under the log channel", emptyList())
        val newThreadUnderLog = ThreadChange(778, 100, ChangeKind.CREATE, "t")
        val inOtherThread = MessageCreate(888, 3, 5, "in a thread elsewhere", emptyList())
        val elsewhere = MessageCreate(300, 4, 5, "elsewhere", emptyList())
        val own = MessageCreate(300, 5, 999, "the bot", emptyList())
        d.submit(1, inLog) // the log channel is not known yet: queued, filtered at flush
        d.submit(1, inThreadUnderLog)
        d.submit(1, newThreadUnderLog)
        d.submit(1, inOtherThread)
        d.submit(1, elsewhere)
        d.submit(1, own)
        until { g.posts.isNotEmpty() }
        delay(200)
        val descriptions = g.posts.flatMap { it.embeds }.map { it.description.orEmpty() }
        assertEquals(2, descriptions.size, "$descriptions")
        assertTrue(descriptions.any { "in a thread elsewhere" in it })
        assertTrue(descriptions.any { "elsewhere" in it && "thread" !in it })
        assertTrue(descriptions.none { "log channel" in it || "under the log" in it || "the bot" in it })
        // Now that the worker knows the log channel, submit drops its events right away.
        d.submit(1, inLog)
        assertEquals(0, d.queued(1))
    }

    @Test
    fun theParentLookupIsMemoisedAlsoForNonThreads() {
        var calls = 0
        val events = List(5) { MessageCreate(300, it.toLong(), 5, "x", emptyList()) }
        assertEquals(5, filterBatch(events, 10, 100, 999) { calls++; null }.size)
        assertEquals(1, calls)
    }

    @Test
    fun aThreadParentLookupThatFailsKeepsTheEvent() {
        val e = MessageCreate(777, 2, 5, "x", emptyList())
        assertEquals(listOf(e), filterBatch(listOf(e), 10, 100, 999) { throw IllegalStateException("not cached") })
        assertEquals(emptyList(), filterBatch(listOf(e), 10, 100, 999) { 100L })
    }

    @Test
    fun overflowShowsTheDroppedCountInTheNextPost() = runBlocking {
        // Review Focus 4. The worker is held back (its only thread is busy) while 537 events arrive.
        val exec = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        exec.execute { release.await() }
        val sc = CoroutineScope(SupervisorJob() + exec.asCoroutineDispatcher()).also { scopes += it }
        val g = FakeGateway()
        val d = dispatcher(g, guildsWith(), sc)
        for (i in 0 until QUEUE_CAPACITY + 37) d.submit(1, gateway(i))
        assertEquals(QUEUE_CAPACITY, d.queued(1))
        release.countDown()
        until { g.posts.isNotEmpty() }
        val first = g.posts.first()
        assertEquals("37 events were dropped because too many happened at once.", first.text)
        assertEquals(10, first.embeds.size)
        until { d.queued(1) == 0 }
        delay(100)
        // Reported once.
        assertEquals(1, g.posts.count { it.text != null })
        assertEquals(QUEUE_CAPACITY, g.posts.sumOf { it.embeds.size })
        exec.shutdown()
    }

    @Test
    fun aSingleDroppedEventIsSingular() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        exec.execute { release.await() }
        val sc = CoroutineScope(SupervisorJob() + exec.asCoroutineDispatcher()).also { scopes += it }
        val g = FakeGateway()
        val d = dispatcher(g, guildsWith(), sc)
        for (i in 0 until QUEUE_CAPACITY + 1) d.submit(1, gateway(i))
        release.countDown()
        until { g.posts.isNotEmpty() }
        assertEquals("1 event was dropped because too many happened at once.", g.posts.first().text)
        exec.shutdown()
    }

    @Test
    fun theCountIsPostedEvenWhenEveryEventIsFilteredOut() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        exec.execute { release.await() }
        val sc = CoroutineScope(SupervisorJob() + exec.asCoroutineDispatcher()).also { scopes += it }
        val g = FakeGateway()
        val d = dispatcher(g, guildsWith(level = 2), sc) // Gateway events need level 10
        for (i in 0 until QUEUE_CAPACITY + 5) d.submit(1, gateway(i))
        release.countDown()
        until { g.posts.isNotEmpty() }
        val post = g.posts.first()
        assertEquals("5 events were dropped because too many happened at once.", post.text)
        assertTrue(post.embeds.isEmpty())
        exec.shutdown()
    }

    @Test
    fun submitNeverBlocksFromManyThreadsEvenWhenPostingHangs() = runBlocking {
        val g = FakeGateway().also { it.hang = true }
        val d = dispatcher(g, guildsWith(), scope())
        val threads = 16
        val perThread = 5_000
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val t0 = System.nanoTime()
        repeat(threads) { t ->
            thread {
                start.await()
                for (i in 0 until perThread) d.submit(1L + (i % 3), gateway(t * perThread + i))
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(20, java.util.concurrent.TimeUnit.SECONDS), "submit blocked")
        assertTrue((System.nanoTime() - t0) < 20_000_000_000L)
        // Bounded: three guilds, one queue each.
        assertTrue(d.activeGuilds() <= 3)
        for (guild in 1L..3L) assertTrue(d.queued(guild) <= QUEUE_CAPACITY, "guild $guild queued ${d.queued(guild)}")
    }

    @Test
    fun aFailedPostIsNotRetriedAndTheWorkerBacksOff() = runBlocking {
        val g = FakeGateway().also { it.failing = true }
        val d = dispatcher(g, guildsWith(), scope())
        for (i in 0 until 10) d.submit(1, gateway(i))
        until { g.attempts.get() >= 1 }
        for (i in 0 until 10) d.submit(1, gateway(100 + i))
        delay(400)
        assertEquals(1, g.attempts.get())
        assertEquals(10, d.queued(1))
        d.forget(1)
        assertEquals(0, d.queued(1))
    }

    @Test
    fun closeCutsTheErrorBackoffShort() = runBlocking {
        val g = FakeGateway().also { it.failing = true }
        val job = SupervisorJob()
        val d = LogDispatcher(g, guildsWith(), 999, scope(job), LogTiming(10, 60_000, 5, 60_000)) { System.nanoTime() / 1_000_000 }
        d.submit(1, gateway(0))
        until { g.attempts.get() == 1 }
        d.submit(1, gateway(1)) // waits out the 60 s backoff
        delay(100)
        d.close()
        withTimeout(2_000) { job.children.toList().forEach { it.join() } }
        assertEquals(2, g.attempts.get())
    }

    @Test
    fun theWorkerWaitsOutTheMinimumGapBetweenPosts() = runBlocking {
        val g = FakeGateway()
        val d = LogDispatcher(g, guildsWith(), 999, scope(), LogTiming(flushInterval = 10, workerIdle = 60_000, minPostGap = 300, errorBackoff = 10_000)) {
            System.nanoTime() / 1_000_000
        }
        for (i in 0 until 20) d.submit(1, gateway(i)) // two full messages
        val t0 = System.nanoTime()
        until { g.posts.size == 2 }
        assertEquals(2, g.posts.size)
        assertTrue((System.nanoTime() - t0) >= 250_000_000L, "the second post came too soon")
    }

    // ---- idle exit and shutdown ----

    @Test
    fun anIdleWorkerExitsAndFreesTheGuildEntry() = runBlocking {
        val job = SupervisorJob()
        val d = dispatcher(FakeGateway(), GuildsRepo(openTempDb(tmp)), scope(job), timing = LogTiming(60, 500, 5, 10_000))
        d.submit(1, gateway(0))
        until { d.queued(1) == 0 }
        assertEquals(1, d.activeGuilds())
        until(5_000) { d.activeGuilds() == 0 }
        assertEquals(0, d.activeGuilds())
        withTimeout(2_000) { job.children.toList().forEach { it.join() } }
        // A later event starts a fresh worker.
        d.submit(1, gateway(1))
        assertEquals(1, d.activeGuilds())
    }

    @Test
    fun closeEndsIdleWorkersAtOnce() = runBlocking {
        val job = SupervisorJob()
        val d = LogDispatcher(FakeGateway(), GuildsRepo(openTempDb(tmp)), 999, scope(job)) // real timings: 300 s idle
        d.submit(1, gateway(0)) // dropped (no log channel); the worker now idles
        until { d.queued(1) == 0 }
        delay(100)
        assertTrue(job.children.any { it.isActive })
        d.close()
        val t0 = System.nanoTime()
        withTimeout(2_000) { job.children.toList().forEach { it.join() } }
        assertTrue(System.nanoTime() - t0 < 2_000_000_000L)
        assertEquals(0, d.activeGuilds())
    }

    @Test
    fun closeDrainsQueuedBatchesWithoutTheCollectionWait() = runBlocking {
        val g = FakeGateway()
        val job = SupervisorJob()
        val d = LogDispatcher(g, guildsWith(), 999, scope(job)) // real timings: 2 s collection wait
        for (i in 0 until 3) d.submit(1, gateway(i))
        d.close()
        withTimeout(1_500) { job.children.toList().forEach { it.join() } }
        assertEquals(3, g.posts.sumOf { it.embeds.size })
        assertEquals(0, d.queued(1))
        assertEquals(0, d.activeGuilds())
    }

    @Test
    fun aCancelledScopeDiscardsTheQueue() {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        sc.cancel()
        val d = dispatcher(FakeGateway(), guildsWith(), sc)
        d.submit(1, gateway(0))
        assertEquals(0, d.activeGuilds())
        assertEquals(0, d.queued(1))
    }

    // ---- the send path (R4-5) ----

    @Test
    fun astralHeavyEventsArePostedAsAcceptableMessages() = runBlocking {
        val g = FakeGateway() // its post() runs JDA's MessageCreateBuilder checks, which throw for a bad embed
        val d = dispatcher(g, guildsWith(), scope())
        for (n in listOf(10, 600, 1200, 3000)) for (e in samples("😀".repeat(n), 5)) d.submit(1, e)
        // Level-10 events in channel 100 are dropped; the rest of the 124 samples are posted.
        until(15_000) { d.queued(1) == 0 }
        delay(500)
        assertEquals(0, g.posts.count { it.embeds.isEmpty() })
        assertTrue(g.posts.isNotEmpty())
        for ((i, p) in g.posts.withIndex()) assertSendable(p.embeds, "post $i")
        assertEquals(0, g.attempts.get() - g.posts.size, "a post was refused")
    }

    // ---- log everything (0.5.0, Review Focus 5) ----

    private fun full(channel: Long, author: Long, text: String = "hello") =
        FullMessage(false, channel, 6, author, text, null, MessageExtras())

    @Test
    fun everythingPostsAtLevel10WhateverTheStoredLevelAndTheBotsOwnDoings() = runBlocking {
        val g = FakeGateway()
        val bot = 999L
        val guilds = guildsWith(level = 0, channel = 100)
        guilds.setLogEverything(1, true)
        val d = dispatcher(g, guilds, scope(), bot)
        d.submit(1, full(5, 30, "member text"))
        d.submit(1, Own(full(5, bot, "bot text")))
        d.submit(1, Typing(5, 30)) // level 10 event, stored level 0
        until { g.posts.sumOf { it.embeds.size } >= 3 }
        val texts = g.posts.flatMap { it.embeds }.map { it.description.orEmpty() + it.title.orEmpty() }
        assertEquals(3, g.posts.sumOf { it.embeds.size })
        assertTrue(texts.any { "member text" in it } && texts.any { "bot text" in it })
        assertTrue(g.posts.flatMap { it.embeds }.any { e -> e.fields.any { it.value == logT("log-actor-own") } })
    }

    @Test
    fun everythingEventsNeverLoopThroughTheLogChannelOrItsThreads() = runBlocking {
        val bot = 999L
        val log = 100L
        // The bot's own post in the log channel, and a thread under it, are never kept.
        assertFalse(mayPost(Own(full(log, bot)), log, bot, everything = true))
        assertFalse(mayPost(full(log, 30), log, bot, everything = true))
        assertFalse(mayPost(Own(ThreadChange(7, log, ChangeKind.CREATE, "t")), log, bot, everything = true))
        assertTrue(mayPost(Own(full(5, bot)), log, bot, everything = true))
        assertTrue(filterBatch(listOf(Own(full(77, bot))), 10, log, bot, true) { log }.isEmpty())
        assertEquals(1, filterBatch(listOf(Own(full(77, bot))), 10, log, bot, true) { null }.size)
        // The dispatcher: with the log channel known, the events are skipped at submit.
        val g = FakeGateway(mapOf(77L to log))
        val guilds = guildsWith(channel = log)
        guilds.setLogEverything(1, true)
        val d = dispatcher(g, guilds, scope(), bot)
        d.submit(1, gateway(0))
        until { g.posts.isNotEmpty() }
        d.submit(1, Own(full(log, bot)))
        assertEquals(0, d.queued(1))
        d.submit(1, Own(full(77, bot))) // a thread under the log channel: dropped at flush
        delay(400)
        assertEquals(1, g.posts.size)
    }

    @Test
    fun everythingOffDropsTheExtrasAndTheBotsOwnAtFlush() = runBlocking {
        val g = FakeGateway()
        val bot = 999L
        val guilds = guildsWith(level = 10, channel = 100)
        // Queued while the mode was on, flushed after it was turned off.
        val d = dispatcher(g, guilds, scope(), bot, LogTiming(flushInterval = 300, workerIdle = 60_000, minPostGap = 5, errorBackoff = 10_000))
        d.submit(1, Own(full(5, bot)))
        d.submit(1, full(5, 30))
        d.submit(1, EverythingGateway("FOO", 5, listOf("id" to 1L)))
        d.submit(1, Typing(5, 30))
        until { g.posts.isNotEmpty() }
        assertEquals(1, g.posts.sumOf { it.embeds.size }) // only the Typing event
        assertEquals(1, g.posts.single().embeds.size)
    }

    @Test
    fun aSpamBurstOfFullMessagesStaysBounded() = runBlocking {
        val g = FakeGateway()
        val guilds = guildsWith()
        guilds.setLogEverything(1, true)
        val d = dispatcher(g, guilds, scope())
        val long = "x".repeat(50_000)
        for (i in 0 until 5 * QUEUE_CAPACITY) d.submit(1, full(5, 30, long))
        assertTrue(d.queued(1) <= QUEUE_CAPACITY)
        val q = GuildQueue()
        for (i in 0 until 3 * QUEUE_CAPACITY) q.push(full(5, 30, long))
        assertEquals(QUEUE_CAPACITY, q.size)
        assertEquals(2L * QUEUE_CAPACITY, q.takeBatch().dropped)
        // One event never becomes more than FULL_MESSAGE_MAX_EMBEDS embeds, and every message stays sendable.
        assertTrue(toEmbeds(full(5, 30, long)).size <= FULL_MESSAGE_MAX_EMBEDS)
    }
}
