package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Port of `tests/latency.rs`: `Scanner.scan` stays under 5 ms p99 for a 2000-character message, measured after JIT
 * warm-up. Every shape is scanned many times and the p99 taken per round; the gate uses the best of a few rounds so one
 * burst of noisy neighbours cannot fail the build while a real regression, which slows every round, still does.
 */
class LatencyTest {
    private val budgetNanos = 5_000_000L
    private val messageChars = 2000
    private val samplesPerRound = 200
    private val rounds = 5
    private val now = 1_800_000_000L

    /** Repeats [unit] until the message is exactly [messageChars] characters (code points). */
    private fun fill(unit: String): String {
        val cps = unit.codePoints().toArray()
        val sb = StringBuilder()
        for (i in 0 until messageChars) sb.appendCodePoint(cps[i % cps.size])
        return sb.toString()
    }

    private fun messages(): List<Pair<String, String>> = listOf(
        "chat" to fill("did anyone watch the match yesterday? the new season is actually good, gg wp. "),
        "scam links" to fill(
            "free nitro https://dlscord-gift.com/claim [discord.com/gift](https://dlscordapp.gift/x) " +
                "steamcommunlty.com/tradeoffer/new https://dіscord.com/a bit.ly/x1 http://192.168.0.1/ ",
        ),
        "ordinary links" to fill(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ https://github.com/rust-lang/rust " +
                "https://store.steampowered.com/app/620/ https://en.wikipedia.org/wiki/Discord ",
        ),
        "phrases" to fill(
            "i accidentally reported you, discord staff, your account will be disabled, " +
                "claim your free robux, crypto casino promo code, withdraw, check my bio, ",
        ),
        "emoji chat" to fill("gg 🎉🎉 that was insane 😂 привет всем, café à côté 👋 "),
        // Worst case for the normalizer: every character needs NFKC work.
        "confusables" to fill(
            "ｆｒｅｅ ｎｉｔｒｏ fr​ee n1tr0 дискорд " +
                "𝐟𝐫𝐞𝐞 🎁🎉 ştêåm ĝíft  ",
        ),
        "brackets" to fill("[[[[(]]]](((]("),
        "dots" to fill("a.b."),
        "markdown" to fill("[a](https://x.com/ "),
    )

    /** A server at the custom-phrase cap (50), some of which occur in the "phrases" and "chat" shapes. */
    private val customLists = GuildLists(
        emptySet(), emptySet(), false,
        (0 until 46).map { CustomPhrase("custom phrase number $it", 1 + it % 5) } +
            listOf("withdraw", "check my bio", "the new season", "dm me").map { CustomPhrase(it, 5) },
    )

    private fun scanner(): Scanner {
        // A realistically large index (the public lists hold tens of thousands of hosts).
        val list = (0 until 50_000).joinToString("") { "phish-$it.example.xyz\n" }
        return Scanner(ScannerConfig(), SharedThreatIndex(ThreatIndex.fromText(list)))
    }

    private fun p99(samples: LongArray): Long {
        samples.sort()
        val idx = ((samples.size * 99 + 99) / 100 - 1).coerceAtLeast(0)
        return samples[idx.coerceAtMost(samples.size - 1)]
    }

    @Test
    fun scan2000CharsUnderBudget() {
        val scanner = scanner()
        val report = ArrayList<String>()
        var worstBest = 0L

        for ((shape, text) in messages()) {
            assertEquals(messageChars, text.codePointCount(0, text.length), shape)
            var messageId = 0L
            fun scan(): Long {
                messageId++
                val input = MessageInput(
                    guildId = 1, channelId = messageId % 7, messageId = messageId,
                    // A handful of authors, so the behaviour tracker holds full rings.
                    authorId = messageId % 5, content = text, attachmentNames = emptyList(),
                    accountCreatedAt = now - 86_400, joinedAt = now - 600,
                    mentionCount = 0, roleMentionCount = 0, isEdit = false, priorPunishments = 1,
                )
                val start = System.nanoTime()
                val verdict = scanner.scan(input, customLists, now)
                val took = System.nanoTime() - start
                sink += verdict.score
                return took
            }

            // JIT warm-up: lazy tables, class loading and compilation of the hot paths.
            repeat(300) { scan() }
            val perRound = List(rounds) { p99(LongArray(samplesPerRound) { scan() }) }
            val best = perRound.min()
            worstBest = maxOf(worstBest, best)
            report += "${shape.padStart(14)}: p99 per round ${perRound.map { "%.2fms".format(it / 1e6) }}, best ${"%.2fms".format(best / 1e6)}"
        }

        val text = report.joinToString("\n")
        println(text)
        assertTrue(worstBest < budgetNanos, "scan p99 over budget (${worstBest / 1e6} ms >= 5 ms):\n$text")
    }

    @Volatile private var sink = 0
}
