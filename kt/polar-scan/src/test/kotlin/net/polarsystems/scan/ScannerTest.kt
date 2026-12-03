package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of the `lib.rs` unit tests. */
class ScannerTest {
    private val now = 1_800_000_000L
    private val old = now - 400 * 86_400

    private fun input(content: String, channel: Long, message: Long) =
        msg(content, channel = channel, id = message, accountCreatedAt = old, joinedAt = old)

    private fun scanner(list: String) = Scanner(ScannerConfig(), SharedThreatIndex(ThreatIndex.fromText(list)))

    private fun kinds(v: Verdict) = v.signals.map { it.kind }

    @Test
    fun plainChatScoresLow() {
        val v = scanner("").scan(input("anyone up for ranked tonight?", 1, 1), NO_LISTS, now)
        assertTrue(v.signals.isEmpty())
        assertTrue(v.domains.isEmpty())
        assertNull(v.hacked)
        assertEquals(2, v.score)
    }

    @Test
    fun threatListFloorAndDomains() {
        val s = scanner("listed-phish.xyz\n")
        val v = s.scan(
            input("look https://www.listed-phish.xyz/a and https://github.com/x https://listed-phish.xyz/b", 1, 1),
            NO_LISTS, now,
        )
        assertContains(kinds(v), SignalKind.ThreatListDomain)
        assertTrue(v.score >= 90, "score ${v.score}")
        assertEquals(listOf("listed-phish.xyz", "github.com"), v.domains)
    }

    @Test
    fun guildAllowlistNeverOverridesThreatList() {
        val s = scanner("listed-phish.xyz\n")
        val allow = setOf("listed-phish.xyz")
        var v = s.scan(input("https://listed-phish.xyz/a", 1, 1), lists(allow = allow), now)
        assertContains(kinds(v), SignalKind.ThreatListDomain)
        assertTrue(v.score >= 90, "score ${v.score}")
        assertEquals(listOf("listed-phish.xyz"), v.riskyDomains)

        v = s.scan(input("https://listed-phish.xyz/a", 1, 2), lists(allow = allow, block = allow), now)
        assertContains(kinds(v), SignalKind.ThreatListDomain)
        assertContains(kinds(v), SignalKind.GuildBlockedDomain)
        assertTrue(v.score >= 90)
    }

    @Test
    fun allowlistStillSuppressesHeuristics() {
        val v = scanner("").scan(input("https://bit.ly/abc", 1, 1), lists(allow = setOf("bit.ly")), now)
        assertFalse(UrlShortener in kinds(v), "$v")
        assertTrue(v.riskyDomains.isEmpty())
    }

    private val UrlShortener = SignalKind.UrlShortener

    @Test
    fun riskyDomainsExcludeDecoys() {
        val v = scanner("listed-phish.xyz\n").scan(
            input(
                "free nitro https://listed-phish.xyz/a see https://twitter.com/x and " +
                    "https://github.com/y https://bit.ly/z",
                1, 1,
            ),
            NO_LISTS, now,
        )
        assertEquals(listOf("listed-phish.xyz", "twitter.com", "github.com", "bit.ly"), v.domains)
        assertEquals(listOf("listed-phish.xyz", "bit.ly"), v.riskyDomains)
    }

    @Test
    fun evaluateIsADryRun() {
        val s = scanner("listed-phish.xyz\n")
        val texts = listOf(
            "anyone up for ranked tonight?",
            "free nitro https://listed-phish.xyz/a and https://bit.ly/z",
            "steam gift for you https://steamcommunlty.com/gift",
        )
        for ((i, text) in texts.withIndex()) {
            val dry = s.evaluate(input(text, 1, 10L + i), NO_LISTS, now)
            assertEquals(0, s.trackedUsers(), "evaluate fed the tracker: $text")
            assertNull(s.behaviorSnapshot(1, 42, now))
            assertNull(dry.hacked)
            // A fresh scanner, so `scan` sees no earlier messages: no behaviour signal.
            val live = scanner("listed-phish.xyz\n").scan(input(text, 1, 10L + i), NO_LISTS, now)
            assertEquals(live.score, dry.score, text)
            assertEquals(kinds(live), kinds(dry), text)
            assertEquals(live.domains, dry.domains)
            assertEquals(live.riskyDomains, dry.riskyDomains)
        }

        // Even a would-be burst stays invisible to the tracker and raises no signal.
        val text = "bro check this out https://example.com/clip"
        for (ch in listOf(10L, 11, 12)) {
            val v = s.evaluate(input(text, ch, 100 + ch), NO_LISTS, now)
            assertNull(v.hacked)
            assertFalse(SignalKind.HackedAccountBurst in kinds(v))
        }
        assertEquals(0, s.trackedUsers())

        // `scan` does feed it, and the snapshot reflects that.
        s.scan(input(text, 10, 200), NO_LISTS, now)
        val snap = assertNotNull(s.behaviorSnapshot(1, 42, now))
        assertEquals(1, snap.recentMessages)
        s.evaluate(input(text, 11, 201), NO_LISTS, now)
        assertEquals(snap, s.behaviorSnapshot(1, 42, now))
    }

    @Test
    fun analyzeRatesAttachmentsWithoutSideEffects() {
        val s = scanner("")
        fun meta(filename: String) = AttachmentMeta(filename, null, 10)
        val text = "here you go"
        val plain = s.analyze(input(text, 1, 1), listOf(meta("cat.png")), NO_LISTS, now)
        assertEquals(plain.verdict.score, plain.rating)
        assertEquals(ContentAnalysis.Pending, plain.attachments[0].content)
        val bad = s.analyze(input(text, 1, 2), listOf(meta("cat.png.exe")), NO_LISTS, now)
        assertEquals(plain.verdict.score, bad.verdict.score)
        assertTrue(bad.rating >= 90, "rating ${bad.rating}")
        assertEquals(0, s.trackedUsers())
    }

    private fun adultScanner(adult: String) = Scanner(
        ScannerConfig(), SharedThreatIndex(ThreatIndex.empty()), SharedThreatIndex(ThreatIndex.fromText(adult)),
    )

    @Test
    fun adultLinkIsItsOwnCategoryNotScam() {
        val s = adultScanner("0.0.0.0 pornhub.com\n0.0.0.0 nsfw.reddit.com\n# github.com\n")
        val plain = s.evaluate(input("look at this", 1, 1), NO_LISTS, now)
        for ((i, text) in listOf(
            "look at this https://www.pornhub.com/view_video.php?x=1",
            "look at this https://nsfw.reddit.com/r/x",
        ).withIndex()) {
            val v = s.evaluate(input(text, 1, 2L + i), NO_LISTS, now)
            assertTrue(v.nsfwLink, text)
            assertContains(kinds(v), SignalKind.AdultDomain)
            // Not a scam signal: same score as without the link, and not a risky domain.
            val withoutAdult = scanner("").evaluate(input(text, 1, 2), NO_LISTS, now)
            assertEquals(withoutAdult.score, v.score, text)
            assertTrue(v.score <= maxOf(plain.score, withoutAdult.score))
            assertTrue(v.riskyDomains.isEmpty(), text)
        }
        // Common and official domains are not adult; parents of a listed subdomain are not either.
        for (text in listOf(
            "https://www.reddit.com/r/rust", "https://discord.com/channels/1/2", "https://github.com/x",
            "https://youtube.com/watch?v=1",
        )) {
            assertFalse(s.evaluate(input(text, 1, 9), NO_LISTS, now).nsfwLink, text)
        }
        // A guild that allowlists the domain is not flagged.
        val allow = lists(allow = setOf("pornhub.com"))
        assertFalse(s.evaluate(input("https://pornhub.com/x", 1, 10), allow, now).nsfwLink)
        // Official domains never enter the index, even if a list names them.
        val s2 = adultScanner("discord.com\nyoutube.com\n")
        assertFalse(s2.evaluate(input("https://discord.com/x", 1, 11), allow, now).nsfwLink)
    }

    @Test
    fun hackedBurstFloorAndSweep() {
        val s = scanner("")
        val text = "bro check this out https://example.com/clip"
        val a = s.scan(input(text, 10, 100), NO_LISTS, now)
        val b = s.scan(input(text, 11, 101), NO_LISTS, now + 5)
        assertTrue(a.hacked == null && b.hacked == null)
        val c = s.scan(input(text, 12, 102), NO_LISTS, now + 9)
        val burst = assertNotNull(c.hacked)
        assertEquals(listOf(10L to 100L, 11L to 101L, 12L to 102L), burst.messages)
        assertTrue(c.score >= 97, "score ${c.score}")

        assertEquals(1, s.trackedUsers())
        s.sweep(now + 10_000)
        assertEquals(0, s.trackedUsers())
    }

    @Test
    fun officialOrAllowlistedLinkIsNeverABurst() {
        val s = scanner("")
        val allow = setOf("example.com")
        for ((allowSet, text) in listOf(
            emptySet<String>() to "new video https://www.youtube.com/watch?v=abc123",
            allow to "bro check this out https://example.com/clip",
        )) {
            for ((i, ch) in listOf(20L, 21, 22).withIndex()) {
                val msgId = 200 + ch + 10 * allowSet.size
                val v = s.scan(input(text, ch, msgId), lists(allow = allowSet), now + 300L * allowSet.size + i)
                assertNull(v.hacked, text)
                assertTrue(v.score < 60, "$text: ${v.score}")
            }
        }
    }

    @Test
    fun scannerSharesThreatIndexSwaps() {
        val shared = SharedThreatIndex()
        val s = Scanner(ScannerConfig(), shared)
        assertFalse(SignalKind.ThreatListDomain in kinds(s.evaluate(input("https://listed-phish.xyz/a", 1, 1), NO_LISTS, now)))
        shared.store(ThreatIndex.fromText("listed-phish.xyz\n"))
        assertContains(kinds(s.evaluate(input("https://listed-phish.xyz/a", 1, 2), NO_LISTS, now)), SignalKind.ThreatListDomain)
    }
}
