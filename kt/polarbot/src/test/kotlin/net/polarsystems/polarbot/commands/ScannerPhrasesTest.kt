package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.CUSTOM_PHRASES_MAX
import net.polarsystems.polarbot.db.CustomPhrasesRepo
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.scan.CRITICAL_WEIGHT
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.SignalKind
import net.polarsystems.scan.ThreatIndex
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `/scanner phrase add|remove|list` (D6) against a database, and the scanner picking the phrases up. */
class ScannerPhrasesTest {
    private val tr = CommandDefs.translator
    private val loc = Locale.EN
    private val g = 10L
    private val now = 1_800_000_000L

    @TempDir
    lateinit var tmp: Path

    private class Gateway : ScannerCommandGateway {
        override suspend fun channelGuildId(channelId: Long): Long? = null
        override suspend fun roleInGuild(guildId: Long, roleId: Long) = false
        override suspend fun presserCanRead(channelId: Long) = false
        override suspend fun fetchMessage(channelId: Long, messageId: Long): AnalyzeMessage? = null
    }

    private class Opts(val values: Map<String, Any?>) : ScannerOptions {
        override fun string(name: String) = values[name] as String?
        override fun long(name: String) = (values[name] as Number?)?.toLong()
        override fun boolean(name: String) = values[name] as Boolean?
    }

    private class Env(val db: Db, val service: ScannerService, val deps: ScannerDeps)

    private fun env(): Env {
        val db = openTempDb(tmp)
        val service = ScannerService(db, SharedThreatIndex(ThreatIndex.empty()))
        return Env(db, service, ScannerDeps(ScanRepo(db), ScanStatsRepo(db), service, tr, Gateway(), CustomPhrasesRepo(db)))
    }

    private fun Env.reply(sub: String, guild: Long = g, vararg o: Pair<String, Any?>): ScannerReply =
        runBlocking { runScannerSub(deps, guild, 1, loc, sub, Opts(o.toMap()), now) }

    private fun Env.run(sub: String, vararg o: Pair<String, Any?>): String = when (val r = reply(sub, g, *o)) {
        is ScannerReply.Text -> r.text
        is ScannerReply.Embed -> r.embed.description ?: ""
    }

    private fun Env.add(text: String, weight: Long = 3) = run("phrase add", "text" to text, "weight" to weight)

    private fun Env.fails(sub: String, vararg o: Pair<String, Any?>): String = assertFailsWith<ModException> { run(sub, *o) }.key

    private fun Env.stored() = CustomPhrasesRepo(db).list(g)

    private fun Env.cfg(guild: Long = g) = runBlocking { service.guildConfig(guild) }

    @Test
    fun addNormalisesStoresAndInvalidatesTheCache() {
        val e = env()
        assertTrue(e.cfg().customPhrases.isEmpty()) // warm the cache
        val text = e.add("  Free-Coins!!  ", 4)
        assertTrue("free coins" in text, text)
        val row = e.stored().single()
        assertEquals("Free-Coins!!", row.text) // what the admin typed, trimmed
        assertEquals("free coins", row.normalized)
        assertEquals(4, row.weight)
        // The scanner config sees it at once.
        assertEquals(listOf(net.polarsystems.scan.CustomPhrase("free coins", 4)), e.cfg().customPhrases)
        assertEquals(e.cfg().customPhrases, e.cfg().lists().customPhrases)
    }

    @Test
    fun scannerAndAnalyzeUseThePhrases() {
        val e = env()
        val req = AnalyzeRequest(
            sources = listOf(Source.Text), text = "hey get your frobnicate zebra here", attachments = emptyList(),
            author = AuthorContext.NEUTRAL, channelId = 5, messageId = 6, mentionCount = 0, roleMentionCount = 0,
        )
        val before = analyzeWith(e.service, e.cfg(), g, req, now)
        assertTrue(before.verdict.signals.none { it.kind == SignalKind.CustomPhrase })
        e.add("Frobnicate ZEBRA", 5)
        val after = analyzeWith(e.service, e.cfg(), g, req, now)
        val s = after.verdict.signals.single { it.kind == SignalKind.CustomPhrase }
        assertEquals(CRITICAL_WEIGHT, s.weight)
        assertTrue(after.verdict.score > before.verdict.score)
        // The live pipeline scans with the same lists.
        val live = e.service.scan(
            net.polarsystems.scan.MessageInput(g, 5, 7, 8, req.text, emptyList(), 0, null, 0, 0, false, 0),
            e.cfg().lists(), now,
        )
        assertTrue(live.signals.any { it.kind == SignalKind.CustomPhrase })
        // Another guild is untouched.
        assertTrue(e.cfg(11).customPhrases.isEmpty())
        // Removing it takes effect at once too.
        e.run("phrase remove", "id" to e.stored().single().id)
        assertTrue(e.cfg().customPhrases.isEmpty())
        assertTrue(analyzeWith(e.service, e.cfg(), g, req, now).verdict.signals.none { it.kind == SignalKind.CustomPhrase })
    }

    @Test
    fun clearErrorsAndNothingStoredOnRefusal() {
        val e = env()
        assertEquals("err-scanner-phrase-length", e.fails("phrase add", "text" to "ab", "weight" to 3L))
        assertEquals("err-scanner-phrase-length", e.fails("phrase add", "text" to "x".repeat(101), "weight" to 3L))
        assertEquals("err-scanner-phrase-length", e.fails("phrase add", "text" to "   ", "weight" to 3L))
        assertEquals("err-scanner-phrase-control", e.fails("phrase add", "text" to "free\ncoins", "weight" to 3L))
        assertEquals("err-scanner-phrase-weight", e.fails("phrase add", "text" to "free coins", "weight" to 6L))
        assertEquals("err-scanner-phrase-weight", e.fails("phrase add", "text" to "free coins", "weight" to 0L))
        // Long enough as typed, nothing left after normalisation.
        for (junk in listOf("!!!!!!", "🎉🎉🎉", "[[[[(]]]](((](", "https://example.com/free", "a . b", "(.*)")) {
            assertEquals("err-scanner-phrase-short", e.fails("phrase add", "text" to junk, "weight" to 3L), junk)
        }
        assertTrue(e.stored().isEmpty())
        // A ligature that expands past the stored limit is refused, not stored.
        assertEquals("err-scanner-phrase-length", e.fails("phrase add", "text" to "ﷺ".repeat(40), "weight" to 3L))
        assertTrue(e.stored().isEmpty())
    }

    @Test
    fun builtInAndTooCommonPhrasesAreRefused() {
        val e = env()
        for (t in listOf("free nitro", "FREE NITRO!!", "ｆｒｅｅ ｎｉｔｒｏ", "Free-Nitro")) {
            assertEquals("err-scanner-phrase-builtin", e.fails("phrase add", "text" to t, "weight" to 3L), t)
        }
        for (t in listOf("the", "you", "THE!!")) {
            assertEquals("err-scanner-phrase-single", e.fails("phrase add", "text" to t, "weight" to 3L), t)
        }
        assertTrue(e.stored().isEmpty())
        e.add("frobnicate") // one word of 4+ characters
        e.add("the zebra") // two words
        assertEquals(2, e.stored().size)
    }

    @Test
    fun duplicatesAreCaughtOnTheNormalisedForm() {
        val e = env()
        e.add("free coins")
        for (dup in listOf("Free Coins", "free   coins", "FREE-COINS!", "ｆｒｅｅ ｃｏｉｎｓ", "𝗳𝗿𝗲𝗲 𝗰𝗼𝗶𝗻𝘀", "fr33 c0ins", "free coins?!")) {
            assertEquals("err-scanner-phrase-duplicate", e.fails("phrase add", "text" to dup, "weight" to 5L), dup)
        }
        assertEquals(1, e.stored().size)
        // Another server may have the same phrase.
        runBlocking { runScannerSub(e.deps, 11, 1, loc, "phrase add", Opts(mapOf("text" to "free coins", "weight" to 2L)), now) }
        assertEquals(1, CustomPhrasesRepo(e.db).list(11).size)
    }

    @Test
    fun theCapIsFifty() {
        val e = env()
        fun word(i: Int) = "zzz" + ('a' + i / 26) + ('a' + i % 26)
        for (i in 0 until CUSTOM_PHRASES_MAX) e.add("${word(i)} phrase")
        val err = assertFailsWith<ModException> { e.add("one more phrase") }
        assertEquals("err-scanner-phrase-cap", err.key)
        assertEquals(mapOf("max" to "50"), err.args)
        assertEquals(CUSTOM_PHRASES_MAX, e.stored().size)
        assertEquals(CUSTOM_PHRASES_MAX, e.cfg().customPhrases.size)
        // Removing one makes room again.
        e.run("phrase remove", "id" to e.stored().first().id)
        e.add("one more phrase")
        assertEquals(CUSTOM_PHRASES_MAX, e.stored().size)
    }

    @Test
    fun removeByIdOrByTextAndOnlyInThisGuild() {
        val e = env()
        e.add("free coins")
        e.add("claim your reward", 5)
        val (a, b) = e.stored()
        runBlocking { runScannerSub(e.deps, 11, 1, loc, "phrase add", Opts(mapOf("text" to "other server phrase", "weight" to 1L)), now) }
        val foreign = CustomPhrasesRepo(e.db).list(11).single().id
        assertEquals("err-scanner-phrase-none", e.fails("phrase remove"))
        assertEquals("err-scanner-phrase-none", e.fails("phrase remove", "text" to "   "))
        assertEquals("err-scanner-phrase-not-found", e.fails("phrase remove", "id" to 9999L))
        assertEquals("err-scanner-phrase-not-found", e.fails("phrase remove", "id" to foreign))
        assertEquals("err-scanner-phrase-not-found", e.fails("phrase remove", "text" to "never added"))
        assertEquals("err-scanner-phrase-not-found", e.fails("phrase remove", "text" to "!!!"))
        assertEquals(1, CustomPhrasesRepo(e.db).list(11).size)
        assertTrue("`#${a.id}`" in e.run("phrase remove", "id" to a.id))
        // By text: any spelling that normalises the same.
        e.run("phrase remove", "text" to "CLAIM-your  Reward!")
        assertTrue(e.stored().isEmpty())
        assertEquals(b.id, b.id)
    }

    @Test
    fun listShowsIdsWeightsAndIsSafeText() {
        val e = env()
        assertEquals(tr.t(loc, "scanner-phrase-list-empty"), e.run("phrase list"))
        e.add("free coins", 2)
        e.add("@everyone `click` [here](https://evil.example) now", 5)
        e.add("x".repeat(100), 1)
        val r = e.reply("phrase list") as ScannerReply.Embed
        assertEquals(tr.t(loc, "scanner-phrase-list-title", mapOf("count" to 3L, "max" to 50L)), r.embed.title)
        val lines = r.embed.description!!.lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("weight 2") && lines[0].contains("`free coins`"), lines[0])
        // A mention or link in a phrase is shown inside a code span, and a backtick cannot end it.
        assertTrue(lines[1].contains("weight 5") && lines[1].contains("`@everyone '"), lines[1])
        assertTrue(lines[2].contains("…"), lines[2]) // long phrases are cut for the list
        assertTrue(r.embed.description!!.length <= 4096)
    }

    @Test
    fun fiftyLongPhrasesStillFitTheEmbed() {
        val e = env()
        fun word(i: Int) = "zzz" + ('a' + i / 26) + ('a' + i % 26)
        for (i in 0 until CUSTOM_PHRASES_MAX) e.add("${word(i)} " + "w".repeat(94), 5)
        val r = e.reply("phrase list") as ScannerReply.Embed
        assertTrue(r.embed.description!!.length <= 4096)
        assertEquals(50, r.embed.description!!.lines().size)
    }

    @Test
    fun everyPhraseTextExists() {
        val keys = listOf(
            "cmd-scanner-phrase-desc", "cmd-scanner-phrase-add-desc", "cmd-scanner-phrase-add-opt-text-desc",
            "cmd-scanner-phrase-add-opt-weight-desc", "cmd-scanner-phrase-remove-desc", "cmd-scanner-phrase-remove-opt-id-desc",
            "cmd-scanner-phrase-remove-opt-text-desc", "cmd-scanner-phrase-list-desc", "scanner-phrase-added", "scanner-phrase-removed",
            "scanner-phrase-list-title", "scanner-phrase-list-line", "scanner-phrase-list-empty", "err-scanner-phrase-length",
            "err-scanner-phrase-control", "err-scanner-phrase-short", "err-scanner-phrase-weight", "err-scanner-phrase-duplicate",
            "err-scanner-phrase-cap", "err-scanner-phrase-none", "err-scanner-phrase-not-found", "err-scanner-phrase-invalid",
            "scan-reason-custom-phrase", "scan-explain-custom-phrase", "help-scanner-sub-phrase-add", "help-scanner-sub-phrase-add-opt-text",
            "help-scanner-sub-phrase-add-opt-weight", "help-scanner-sub-phrase-remove", "help-scanner-sub-phrase-remove-opt-id",
            "help-scanner-sub-phrase-remove-opt-text", "help-scanner-sub-phrase-list",
        )
        for (k in keys) assertTrue(tr.has(k), "missing $k")
        assertFalse(tr.t(loc, "scan-explain-custom-phrase", mapOf("phrase" to "p")).contains("{"))
    }
}
