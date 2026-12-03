package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of the `behavior.rs` unit tests. */
class BehaviorTest {
    private val noFiles = emptyList<String>()
    private val scam = "Free nitro for everyone, claim here https://dlscord-gift.com/claim"

    private fun m(guild: Long, author: Long, channel: Long, id: Long, content: String, files: List<String> = noFiles) =
        msg(content, guild = guild, author = author, channel = channel, id = id, files = files)

    private fun has(signals: List<Signal>, kind: SignalKind) = signals.any { it.kind == kind }

    @Test
    fun bitVotesMatchNaiveCounters() {
        for (n in listOf(0L, 1, 2, 3, 4, 7, 64, 1000)) {
            val votes = BitVotes()
            val acc = LongArray(64)
            for (k in 0 until n) {
                val h = mix64(k * -0x61c8864680b583ebL xor n) // 0x9e3779b97f4a7c15
                votes.add(h)
                for (i in 0 until 64) acc[i] += if ((h ushr i) and 1L == 1L) 1 else -1
            }
            var naive = 0L
            for (i in 0 until 64) if (acc[i] > 0) naive = naive or (1L shl i)
            assertEquals(naive, votes.majority(), "n = $n")
        }
    }

    @Test
    fun hashCharsIsFnv1aOverLeBytes() {
        val chars = "aé🎁".codePoints().toArray()
        var h = 0xcbf29ce484222325uL.toLong() xor 7
        for (c in chars) {
            for (k in 0 until 4) {
                h = h xor ((c ushr (8 * k)) and 0xff).toLong()
                h *= 0x100000001b3L
            }
        }
        assertEquals(mix64(h), hashChars(7, chars, 0, chars.size))
    }

    @Test
    fun burstAcrossChannelsDetectedWithIds() {
        var t = BehaviorTracker()
        var (s, b) = t.observe(m(1, 7, 10, 100, scam), true, 1000)
        assertTrue(s.isEmpty() && b == null)
        t.observe(m(1, 7, 11, 101, scam), true, 1010).let { s = it.first; b = it.second }
        assertTrue(s.isEmpty() && b == null)
        t.observe(m(1, 7, 12, 102, scam), true, 1020).let { s = it.first; b = it.second }
        val sig = s.first { it.kind == SignalKind.HackedAccountBurst }
        assertEquals(5.0f, sig.weight)
        assertEquals("scan-reason-hacked-burst", sig.detail.key)
        assertEquals(listOf(10L to 100L, 11L to 101L, 12L to 102L), assertNotNull(b).messages)

        // Outside the window the old copies no longer count.
        t = BehaviorTracker()
        t.observe(m(1, 7, 10, 100, scam), true, 1000)
        t.observe(m(1, 7, 11, 101, scam), true, 1010)
        assertNull(t.observe(m(1, 7, 12, 102, scam), true, 1200).second)
    }

    @Test
    fun sameChannelRepeatsNotBurst() {
        val t = BehaviorTracker()
        for (i in 0L until 5) {
            val (s, b) = t.observe(m(1, 7, 10, 100 + i, scam), true, 1000 + 5 * i)
            assertNull(b)
            assertFalse(has(s, SignalKind.HackedAccountBurst))
        }
        // Two channels are still not enough.
        assertNull(t.observe(m(1, 7, 11, 200, scam), true, 1030).second)
    }

    @Test
    fun burstRequiresLink() {
        val meme = "look at this cat lmao it is so fat"
        val t = BehaviorTracker()
        for ((i, ch) in listOf(10L, 11, 12, 13).withIndex()) {
            val (s, b) = t.observe(m(1, 7, ch, 100L + i, meme), false, 1000L + i)
            assertNull(b)
            assertFalse(has(s, SignalKind.HackedAccountBurst))
        }
        // Earlier copies without a link do not count toward a later linked one.
        assertNull(t.observe(m(1, 7, 14, 200, meme), true, 1010).second)
    }

    @Test
    fun usersIsolated() {
        var t = BehaviorTracker()
        // Three different users post the same link in three channels.
        for ((i, author) in listOf(7L, 8, 9).withIndex()) {
            assertNull(t.observe(m(1, author, 10L + i, 100L + i, scam), true, 1000).second)
        }
        // The same user in three different guilds is not a burst either.
        t = BehaviorTracker()
        for (g in 1L..3) assertNull(t.observe(m(g, 7, 10 + g, 100 + g, scam), true, 1000).second)
        assertEquals(3, t.len())
    }

    @Test
    fun nearDuplicateTextMatches() {
        val variants = listOf(
            scam,
            "FREE NITRO for everyone,   claim here https://dlscord-gift.com/claim !!",
            "free​ nitro for everyone claim here https://dlscord-gift.com/claim",
            "Ｆｒｅｅ nitro for everyone, claim here https://dlscord-gift.com/claim",
        )
        for (v in variants) {
            assertTrue(hamming(fingerprint(scam, noFiles), fingerprint(v, noFiles)) <= MATCH_DISTANCE, v)
        }
        val t = BehaviorTracker()
        t.observe(m(1, 7, 10, 100, variants[0]), true, 1000)
        t.observe(m(1, 7, 11, 101, variants[1]), true, 1001)
        assertEquals(3, assertNotNull(t.observe(m(1, 7, 12, 102, variants[2]), true, 1002).second).messages.size)

        // Unrelated text does not match.
        val other = "hey does anyone want to play some minecraft tonight at https://minecraft.net"
        assertTrue(hamming(fingerprint(scam, noFiles), fingerprint(other, noFiles)) > MATCH_DISTANCE)

        // Attachment names are part of the fingerprint, in any order.
        val a = listOf("b.png", "a.png")
        val b = listOf("a.png", "b.png")
        val c = listOf("totally-different-file.exe")
        assertEquals(fingerprint("hi", a), fingerprint("hi", b))
        assertTrue(hamming(fingerprint("hi", a), fingerprint("hi", c)) > MATCH_DISTANCE)
    }

    @Test
    fun flood() {
        var t = BehaviorTracker()
        for (i in 0L until 7) {
            val text = "message number $i with distinct words ${i * 31}"
            val (s, _) = t.observe(m(1, 7, 10, 100 + i, text), false, 1000 + i)
            assertFalse(has(s, SignalKind.Flood), "early flood at $i")
        }
        val (s, _) = t.observe(m(1, 7, 10, 107, "eighth"), false, 1008)
        val f = s.first { it.kind == SignalKind.Flood }
        assertEquals(1.5f, f.weight)
        assertEquals("scan-reason-flood", f.detail.key)

        // Spread over more than the flood window: no flood.
        t = BehaviorTracker()
        for (i in 0L until 12) {
            val (s2, _) = t.observe(m(1, 7, 10, 100 + i, "hello"), false, 1000 + 2 * i)
            assertFalse(has(s2, SignalKind.Flood))
        }
    }

    @Test
    fun snapshotReadsWithoutChangingState() {
        val t = BehaviorTracker()
        assertNull(t.snapshot(1, 7, 1000))
        assertTrue(t.isEmpty(), "a snapshot of an unknown user must not create one")

        val link = "bro check this out https://example.com/clip"
        for ((i, ch) in listOf(10L, 11, 12).withIndex()) t.observe(m(1, 7, ch, 100 + ch, link), true, 1000L + i)
        for (i in 0L until 6) t.observe(m(1, 7, 10, 200 + i, "chatter $i about ${i * 17}"), false, 1003)
        val snap = assertNotNull(t.snapshot(1, 7, 1005))
        assertEquals(9, snap.recentMessages)
        assertEquals(9, snap.floodWindowMessages)
        assertTrue(snap.flooding)
        assertEquals(3, snap.burstChannels)
        assertTrue(snap.burst)
        assertEquals(1003, snap.lastSeen)
        // Reading twice gives the same answer: nothing was recorded or pruned.
        assertEquals(snap, t.snapshot(1, 7, 1005))
        assertEquals(9, t.maxRingLen())

        // Other users and guilds are separate.
        assertNull(t.snapshot(2, 7, 1005))
        assertNull(t.snapshot(1, 8, 1005))

        // Past the flood window but inside the burst window: no flood, burst still visible.
        val later = assertNotNull(t.snapshot(1, 7, 1050))
        assertEquals(0, later.floodWindowMessages)
        assertFalse(later.flooding)
        assertTrue(later.burst)
        // Past the horizon: nothing, but the entries stay until a sweep.
        assertNull(t.snapshot(1, 7, 1000 + 10_000))
        assertEquals(1, t.len())
    }

    @Test
    fun sweepAndMaxUsersBoundMemory() {
        val t = BehaviorTracker(BehaviorConfig(maxUsers = 64))
        for (u in 0L until 10_000) {
            t.observe(m(1, u, 10, u, "hi there"), false, 1000)
            assertTrue(t.len() <= 64)
        }
        assertFalse(t.isEmpty())
        // The ring per user stays bounded.
        for (i in 0L until 1000) t.observe(m(1, 1, 10, 50_000 + i, "spam"), false, 1000)
        assertTrue(t.maxRingLen() <= RING_CAPACITY)
        // Recent entries survive a sweep, stale ones go.
        t.sweep(1050)
        assertFalse(t.isEmpty())
        t.sweep(1000 + 121)
        assertEquals(0, t.len())
        assertTrue(t.isEmpty())
    }

    @Test
    fun editsNotDoubleCounted() {
        var t = BehaviorTracker()
        t.observe(m(1, 7, 10, 100, scam), true, 1000)
        for (k in 0L until 3) {
            val e = m(1, 7, 10, 100, scam).copy(isEdit = true)
            assertNull(t.observe(e, true, 1001 + k).second)
        }
        assertNull(t.observe(m(1, 7, 11, 101, scam), true, 1005).second, "edits must not add channels")

        // Edits do not count toward a flood either.
        t = BehaviorTracker()
        t.observe(m(1, 7, 10, 100, "hello"), false, 1000)
        for (k in 0L until 20) {
            val e = m(1, 7, 10, 100, "hello again").copy(isEdit = true)
            assertFalse(has(t.observe(e, false, 1000 + k % 5).first, SignalKind.Flood))
        }

        // An edit that turns a message into the scam joins a burst with its own id once.
        t = BehaviorTracker()
        t.observe(m(1, 7, 10, 100, "hello"), false, 1000)
        t.observe(m(1, 7, 11, 101, scam), true, 1001)
        t.observe(m(1, 7, 12, 102, scam), true, 1002)
        val e = m(1, 7, 10, 100, scam).copy(isEdit = true)
        assertEquals(
            listOf(10L to 100L, 11L to 101L, 12L to 102L),
            assertNotNull(t.observe(e, true, 1003).second).messages,
        )
    }

    @Test
    fun concurrentObserveIsSafe() {
        val t = BehaviorTracker(BehaviorConfig(maxUsers = 256))
        val threads = (0 until 8).map { n ->
            Thread {
                for (i in 0L until 2000) t.observe(m(1, i % 300, n.toLong(), n * 10_000L + i, scam), true, 1000 + i % 5)
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertTrue(t.len() <= 256)
        assertTrue(t.maxRingLen() <= RING_CAPACITY)
    }
}
