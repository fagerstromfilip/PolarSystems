package net.polarsystems.scan

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of `tests/golden.rs`: no ham message may score 60 or higher, and the scanner must catch at least 80 % of the
 * scam corpus at 60 and 40 % at 90.
 */
class GoldenRecallTest {
    private val now = 1_800_000_000L
    private val logThreshold = 60
    private val deleteThreshold = 90
    private val minRecallLog = 0.80
    private val minRecallDelete = 0.40

    private val threatList = """
        # test list, invented domains only
        dlscord-gift.com
        steamcommunlty.com
        discord-nitro-drop.xyz
        nitro-gen.click
        pepe-airdrop.xyz
        csgo-drop.ru
        discord-verify.com
        of-leaks.click
        robux-free.xyz
        steam-gift.top
        mediafire-download.xyz
        moonbet-casino.top
    """.trimIndent() + "\n"

    private data class Case(
        val text: String,
        val ageDays: Long = 400,
        val joinedMins: Long? = null,
        val mentions: Long = 0,
        val allowInvites: Boolean = false,
    )

    private fun parseCase(line: String): Case {
        val obj = Json.parseToJsonElement(line) as JsonObject
        var text: String? = null
        var case = Case("")
        for ((k, v) in obj) {
            val p = v as JsonPrimitive
            when (k) {
                "text" -> text = p.content
                "age_days" -> case = case.copy(ageDays = p.long)
                "joined_mins" -> case = case.copy(joinedMins = p.long)
                "mentions" -> case = case.copy(mentions = p.long)
                "allow_invites" -> case = case.copy(allowInvites = p.boolean)
                else -> error("unexpected field $k")
            }
        }
        return case.copy(text = text ?: error("missing text"))
    }

    private fun load(name: String): List<Case> =
        File(System.getProperty("polar.corpus"), "$name.jsonl").readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }.map(::parseCase)

    private fun scanner() = Scanner(ScannerConfig(), SharedThreatIndex(ThreatIndex.fromText(threatList)))

    /** Scans every case as its own author in its own channel, so behaviour signals never leak between corpus lines. */
    private fun scanAll(scanner: Scanner, cases: List<Case>, idBase: Long): List<Verdict> = cases.mapIndexed { i, c ->
        val id = idBase + i
        val input = MessageInput(
            guildId = 1, channelId = id, messageId = id, authorId = id, content = c.text, attachmentNames = emptyList(),
            accountCreatedAt = now - c.ageDays * 86_400,
            joinedAt = c.joinedMins?.let { now - it * 60 } ?: (now - 300 * 86_400),
            mentionCount = c.mentions, roleMentionCount = 0, isEdit = false, priorPunishments = 0,
        )
        scanner.scan(input, lists(allowInvites = c.allowInvites), now)
    }

    private fun describe(text: String, v: Verdict) =
        "  ${v.score.toString().padStart(3)}  \"$text\"\n       [${v.signals.joinToString { "${it.kind}${"%+.1f".format(it.weight)}" }}]"

    private fun histogram(vs: List<Verdict>): String {
        val buckets = IntArray(11)
        vs.forEach { buckets[it.score / 10]++ }
        return buckets.withIndex().joinToString("  ") { (i, n) -> "${(i * 10).toString().padStart(3)}+: $n" }
    }

    @Test
    fun corpusIsWellFormed() {
        for ((name, min) in listOf("scam" to 150, "ham" to 300)) {
            val cases = load(name)
            assertTrue(cases.size >= min, "$name: ${cases.size} < $min lines")
            assertEquals(cases.size, cases.map { it.text }.toSet().size, "$name: duplicate lines")
            assertTrue(cases.all { it.text.codePointCount(0, it.text.length) <= 2000 }, "$name: over 2000 chars")
        }
    }

    @Test
    fun jsonParserHandlesEscapes() {
        val c = parseCase("""{"text": "a\"b\\c\né😀/", "age_days": 2, "joined_mins": 5, "mentions": 6, "allow_invites": true}""")
        assertEquals("a\"b\\c\né😀/", c.text)
        assertEquals(Case(c.text, 2, 5, 6, true), c)
        assertFailsWith<Exception> { parseCase("""{"age_days": 2}""") }
        assertFailsWith<Exception> { parseCase("""{"text": "x", "other": 1}""") }
        assertFailsWith<Exception> { parseCase("""{"text": "x"} junk""") }
        assertNull(parseCase("""{"text": "x"}""").joinedMins)
    }

    @Test
    fun goldenGate() {
        val scanner = scanner()
        val ham = load("ham")
        val scam = load("scam")
        val hamV = scanAll(scanner, ham, 1_000_000)
        val scamV = scanAll(scanner, scam, 2_000_000)

        val falsePositives = ham.zip(hamV).filter { it.second.score >= logThreshold }.map { describe(it.first.text, it.second) }
        val recallLog = scamV.count { it.score >= logThreshold }.toDouble() / scam.size
        val recallDelete = scamV.count { it.score >= deleteThreshold }.toDouble() / scam.size
        val report = "ham: ${ham.size} lines, max score ${hamV.maxOf { it.score }}, ${falsePositives.size} at >= $logThreshold\n" +
            "  ${histogram(hamV)}\n" +
            "scam: ${scam.size} lines, recall ${"%.1f".format(recallLog * 100)} % at >= $logThreshold, " +
            "${"%.1f".format(recallDelete * 100)} % at >= $deleteThreshold\n  ${histogram(scamV)}\n" +
            "lowest-scoring scam:\n" +
            scam.indices.sortedBy { scamV[it].score }.take(15).joinToString("\n") { describe(scam[it].text, scamV[it]) }
        println(report)

        assertTrue(falsePositives.isEmpty(), "ham at or above $logThreshold:\n${falsePositives.joinToString("\n")}\n\n$report")
        assertTrue(recallLog >= minRecallLog, "scam recall at $logThreshold is ${recallLog * 100} %\n\n$report")
        assertTrue(recallDelete >= minRecallDelete, "scam recall at $deleteThreshold is ${recallDelete * 100} %\n\n$report")
    }

    /** Even when ham shares an author and channel, ordinary repeats stay under the log threshold. */
    @Test
    fun repeatedHamInOneChannelStaysLow() {
        val scanner = scanner()
        val text = "new video is up https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        for (i in 0L until 5) {
            val input = MessageInput(
                guildId = 1, channelId = 7, messageId = 100 + i, authorId = 9, content = text, attachmentNames = emptyList(),
                accountCreatedAt = now - 400 * 86_400, joinedAt = now - 300 * 86_400,
                mentionCount = 0, roleMentionCount = 0, isEdit = false, priorPunishments = 0,
            )
            val v = scanner.scan(input, NO_LISTS, now + i * 20)
            assertNull(v.hacked)
            assertTrue(v.score < logThreshold, "repeat $i: ${v.score}")
        }
    }

    private fun scoreOf(scanner: Scanner, text: String): Verdict = scanAll(scanner, listOf(Case(text)), 3_000_000).single()

    /** Critical-phrase lines reach the delete threshold without a link, the funnel messages reach 60 and 80, look-alike ham stays low. */
    @Test
    fun criticalPhrasesAndFunnelTargets() {
        val scanner = scanner()
        for (text in listOf(
            "Hey bro, I accidentally reported you, my account says you have to contact discord staff to fix it",
            "yo i reported you by accident, pls message the support guy on my friends list",
            "Your account will be disabled within 24 hours unless you verify it, reply to appeal",
            "ur account will be banned soon, you need to verify your identity with our support team",
            "Hello, add my friend he is a discord moderator, he can unban your account for free",
            "You need to verify your account to avoid a ban, dm me your email",
            "please verify your account to avoid getting banned, it only takes a minute",
            "steam support told me you were reported for fraud, add the admin to clear it",
            "Hi, steam admin here, your account has been reported for suspicious trades",
            "I'm quitting CS after 8 years, giving away my whole inventory, add me if you want skins",
            "1 acc1dentally rep0rted y0u, s0rry, pls f1x it",
        )) {
            val v = scoreOf(scanner, text)
            assertTrue(v.score >= deleteThreshold, describe(text, v))
        }
        val first = scoreOf(
            scanner,
            "Heyy, I hope I am not bothering u.. I saw you were online and wanted to ask if you want " +
                "to text a bit on snap? hmu if you are down 🙂 my snap @ is in my bio",
        )
        assertTrue(first.score >= logThreshold, "first DM: ${first.score}")
        val second = scoreOf(
            scanner,
            "Heyyy, nice to meet uu! I'm texting you from my alt account because I was too shy " +
                "sryyy. I'd like to get to know you, text me on my personal acc " +
                "https://discord.com/users/1000000000000000001",
        )
        assertTrue(second.score >= 80, "second DM: ${second.score}")

        // Discussion guard and look-alikes: a critical phrase talked about stays a normal phrase.
        for (text in listOf(
            "PSA: if someone says 'i accidentally reported you', it's a scam, block them",
            "the classic \"i accidentally reported you\" message lol",
            "watch out, steam support never says you were reported over DM",
            "I accidentally reported your message instead of replying, sorry",
            "add me on snap if you want, same username as here",
            "here's my profile https://discord.com/users/1000000000000000003 add me",
        )) {
            val v = scoreOf(scanner, text)
            assertTrue(v.score < 40, describe(text, v))
        }
    }
}
