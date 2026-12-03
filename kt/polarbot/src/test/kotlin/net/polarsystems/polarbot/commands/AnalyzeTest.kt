package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.scanner.GuildScanConfig
import net.polarsystems.polarbot.scanner.ScanAction
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.SignalKind
import net.polarsystems.scan.ThreatIndex
import net.polarsystems.scan.explainKey
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the `#[test]`s of `commands/scanner/analyze.rs`, plus the request builders. */
class AnalyzeTest {
    private val tr = CommandDefs.translator
    private val loc = Locale.EN
    private val now = 1_800_000_000L
    private val guild = 10L

    @TempDir
    lateinit var tmp: Path

    private fun request(text: String, attachments: List<Pair<String, String?>> = emptyList()) = AnalyzeRequest(
        sources = listOf(Source.Text),
        text = text,
        attachments = attachments.map { (n, ct) -> AnalyzeAttachment(n, ct, 2048) },
        author = AuthorContext.NEUTRAL,
        channelId = 5,
        messageId = 6,
        mentionCount = 0,
        roleMentionCount = 0,
    )

    private fun service(list: String, db: Db = openTempDb(tmp), adult: String? = null) = ScannerService(
        db,
        SharedThreatIndex(ThreatIndex.fromTexts(listOf(list))),
        adult?.let { SharedThreatIndex(ThreatIndex.fromTexts(listOf(it))) } ?: SharedThreatIndex(ThreatIndex.empty()),
    )

    private fun len(s: String?) = s?.codePointCount(0, s.length) ?: 0

    private fun embedLength(e: MessageEmbed): Int =
        len(e.title) + len(e.description) + len(e.footer?.text) + e.fields.sumOf { len(it.name) + len(it.value) }

    private fun cfg(svc: ScannerService) = runBlocking { svc.guildConfig(guild) }

    private fun analyze(svc: ScannerService, req: AnalyzeRequest) = analyzeWith(svc, cfg(svc), guild, req, now)

    @Test
    fun dryRunLeavesNoTrace() {
        val db = openTempDb(tmp)
        val svc = service("listed-phish.xyz\n", db)
        val changes = { db.tx { c -> c.createStatement().use { st -> st.executeQuery("SELECT total_changes()").use { rs -> rs.next(); rs.getLong(1) } } } }
        cfg(svc)
        val before = changes()
        val req = request("free nitro https://listed-phish.xyz/claim", listOf("nitro.png.exe" to "image/png", "cat.png" to null))
        repeat(3) {
            val a = analyze(svc, req)
            assertTrue(a.verdict.score >= 90)
            assertTrue(a.rating >= a.verdict.score)
            assertEquals(2, a.attachments.size)
        }
        assertEquals(0, svc.trackedUsers(), "the behaviour tracker was fed")
        assertEquals(before, changes(), "the dry run wrote to the DB")
    }

    @Test
    fun wouldDoRespectsSettings() {
        var s = ScanSettings.defaults(1)
        assertEquals(WouldDo.Nothing, wouldDo(10, s))
        assertEquals(WouldDo.Act(ScanAction.LOG), wouldDo(60, s))
        assertEquals(WouldDo.Act(ScanAction.DELETE), wouldDo(90, s))
        assertEquals(WouldDo.Act(ScanAction.TIMEOUT), wouldDo(97, s))
        s = s.copy(actionsEnabled = false)
        assertEquals(WouldDo.Nothing, wouldDo(10, s))
        assertEquals(WouldDo.LogOnly(ScanAction.LOG), wouldDo(60, s))
        assertEquals(WouldDo.LogOnly(ScanAction.TIMEOUT), wouldDo(99, s))
        s = s.copy(enabled = false)
        assertEquals(WouldDo.Disabled, wouldDo(99, s))
        // Every outcome has text.
        s = ScanSettings.defaults(1)
        val all = listOf(WouldDo.Disabled, WouldDo.Nothing) + ScanAction.entries.map { WouldDo.Act(it) } + ScanAction.entries.map { WouldDo.LogOnly(it) }
        for (w in all) assertFalse("scanner-analyze" in wouldText(tr, loc, w, s), "$w")
    }

    @Test
    fun bands() {
        assertEquals("scanner-analyze-band-low", ratingBand(0).first)
        assertEquals("scanner-analyze-band-low", ratingBand(39).first)
        assertEquals("scanner-analyze-band-elevated", ratingBand(40).first)
        assertEquals("scanner-analyze-band-high", ratingBand(60).first)
        assertEquals("scanner-analyze-band-severe", ratingBand(90).first)
        assertEquals("scanner-analyze-band-severe", ratingBand(100).first)
    }

    @Test
    fun messageLinks() {
        val ok = listOf(
            "https://discord.com/channels/1/2/3",
            "https://ptb.discord.com/channels/1/2/3",
            "https://canary.discord.com/channels/1/2/3/",
            " https://discordapp.com/channels/1/2/3?x=1 ",
            "HTTPS://Discord.COM/channels/1/2/3",
        )
        for (link in ok) assertEquals(Triple(1L, 2L, 3L), parseMessageLink(link), link)
        val bad = listOf(
            "https://discord.com/channels/@me/2/3", "https://discord.com/channels/1/2", "https://discord.com/channels/1/2/3/4",
            "https://discord.com/channels/0/2/3", "https://evil.com/channels/1/2/3", "https://discord.com.evil.com/channels/1/2/3",
            "https://xdiscord.com/channels/1/2/3", "ftp://discord.com/channels/1/2/3", "discord.com/channels/1/2/3",
            "https://discord.com/guilds/1/2/3", "https://discord.com/channels/1/2/99999999999999999999999", "",
        )
        for (link in bad) assertNull(parseMessageLink(link), link)
    }

    @Test
    fun mentionsCounted() {
        assertEquals(2L to 1L, countMentions("hi <@123> <@!45> <@&6> <@&> <@x> <@12"))
        assertEquals(0L to 0L, countMentions("nothing"))
        assertEquals(1L to 0L, countMentions("<@<@7>"))
    }

    @Test
    fun embedShowsEverythingWithinLimits() {
        val svc = service("listed-phish.xyz\n")
        val long = "free nitro https://listed-phish.xyz/claim https://bit.ly/x ${"@everyone ".repeat(150)}"
        val names = (0 until 10).map { "${"x".repeat(200)}$it.png.exe" to "image/png" }
        val req = request(long, names).copy(sources = listOf(Source.Message(guild, 2, 3), Source.Text, Source.Attachments(10)))
        var a = analyze(svc, req)
        var e = analysisEmbed(tr, loc, cfg(svc).settings, req.sources, a)
        assertTrue(e.fields.size <= 25)
        for (f in e.fields) {
            assertTrue(len(f.value) <= 1024, f.name)
            assertFalse("scanner-analyze-" in f.value!!, f.value)
            assertFalse("scan-reason-" in f.value!!, f.value)
        }
        assertTrue(embedLength(e) <= 6000, "${embedLength(e)}")
        val all = e.fields.joinToString("") { it.value!! }
        assertTrue("⚠ `listed-phish.xyz`" in all, all)
        assertTrue("`+" in all, all)
        assertTrue("discord.com/channels/10/2/3" in (e.description ?: ""))

        // Plain text: the image line appears only for images, and the scanner score line only when attachments changed the rating.
        val plain = request("hello there", listOf("cat.png" to "image/png"))
        a = analyze(svc, plain)
        assertEquals(a.verdict.score, a.rating)
        e = analysisEmbed(tr, loc, cfg(svc).settings, plain.sources, a)
        val text = e.fields.joinToString("") { "${it.value}\n" }
        assertTrue(tr.t(loc, "scanner-analyze-image-later") in text)
        assertFalse(tr.t(loc, "scanner-analyze-scanner-score", mapOf("score" to a.verdict.score.toLong())) in text)
    }

    @Test
    fun astralTextNeverMakesTheEmbedInvalid() {
        val svc = service("")
        val req = request("👍".repeat(900) + " https://bit.ly/x", (0 until 10).map { "${"😀".repeat(100)}$it.exe" to "image/png" })
        val a = analyze(svc, req)
        val e = analysisEmbed(tr, loc, cfg(svc).settings, req.sources, a)
        assertTrue(e.length <= 6000)
        assertTrue(e.fields.all { it.value!!.length <= 1024 })
    }

    @Test
    fun everySignalKindHasAnExplanation() {
        for (kind in SignalKind.ALL) assertTrue(tr.has(explainKey(kind)), "missing ${explainKey(kind)}")
        for (key in listOf(
            "scan-explain-phrase-no-link", "scan-explain-nothing", "scan-explain-what-to-do", "scanner-analyze-field-why",
            "scanner-analyze-field-what-to-do", "scanner-analyze-would-nsfw",
        )) assertTrue(tr.has(key), "missing $key")
    }

    @Test
    fun whyAndWhatToDo() {
        val svc = service("")
        val fields = { text: String ->
            val a = analyze(svc, request(text))
            a to analysisEmbed(tr, loc, cfg(svc).settings, listOf(Source.Text), a)
        }
        val named = { e: MessageEmbed, key: String -> e.fields.firstOrNull { it.name == tr.t(loc, key) }?.value }
        // Lookalike: names the real address; Elevated or above: what to do.
        var (a, e) = fields("free nitro https://dlscord.com/gift")
        assertTrue(a.rating >= WHAT_TO_DO_FROM)
        var why = named(e, "scanner-analyze-field-why")!!
        assertTrue("the real address is discord.com" in why, why)
        assertNotNull(named(e, "scanner-analyze-field-what-to-do"))
        // A scam phrase without a link: explains the low score and the link case.
        fields("free nitro for everyone").let { (a2, e2) ->
            assertTrue(a2.rating < WHAT_TO_DO_FROM, "${a2.rating}")
            why = named(e2, "scanner-analyze-field-why")!!
            assertTrue("with a suspicious link this text would score about" in why, why)
            assertNull(named(e2, "scanner-analyze-field-what-to-do"))
        }
        // The funnel: explains the move off Discord.
        fields("saw u online, add me on snap").let { (_, e3) ->
            assertTrue("off Discord" in named(e3, "scanner-analyze-field-why")!!)
        }
        // Plain chat.
        fields("anyone up for ranked tonight?").let { (_, e4) ->
            assertEquals(tr.t(loc, "scan-explain-nothing"), named(e4, "scanner-analyze-field-why"))
            for (f in e4.fields) assertFalse("scan-explain-" in f.value!!, f.value)
        }
    }

    @Test
    fun adultLinkShownAsItsOwnReason() {
        val svc = service("", adult = "0.0.0.0 pornhub.com\n")
        val req = request("lol https://www.pornhub.com/x")
        val a = analyze(svc, req)
        assertTrue(a.verdict.nsfwLink)
        assertTrue(a.rating < 40, "not a scam: ${a.rating}")
        val e = analysisEmbed(tr, loc, cfg(svc).settings, req.sources, a)
        val all = e.fields.joinToString("") { "${it.value}\n" }
        assertTrue("Adult site link: pornhub.com" in all, all)
        assertTrue("pornhub.com is an adult site" in all, all)
        assertTrue("Adult-site link:" in all, all)
    }

    @Test
    fun sizes() {
        assertEquals("512 B", formatSize(512))
        assertEquals("1.5 KB", formatSize(1536))
        assertEquals("2.0 MB", formatSize(2L * 1024 * 1024))
        // Rust formats exactly and rounds half to even: 1.25 KB is 1.2.
        assertEquals("1.2 KB", formatSize(1280))
    }

    @Test
    fun weightsPrintLikeRust() {
        assertEquals("+4.5", signedWeight(4.5f))
        assertEquals("+0.0", signedWeight(0f))
        assertEquals("-1.5", signedWeight(-1.5f))
        assertEquals("+0.2", signedWeight(0.25f))
        assertEquals("+0.8", signedWeight(0.75f))
        assertEquals("-0.0", signedWeight(-0.0f))
    }

    @Test
    fun menuCommandIsAGuildMessageCommand() {
        val cmd = ScannerCommands.data[1]
        assertEquals(net.dv8tion.jda.api.interactions.commands.Command.Type.MESSAGE, cmd.type)
        assertEquals(ANALYZE_MENU_NAME, cmd.name)
        assertTrue(cmd.name.length <= 32)
        assertEquals(setOf(net.dv8tion.jda.api.interactions.InteractionContextType.GUILD), cmd.contexts.toSet())
    }

    // ---- request builders ----

    private class FakeGateway : ScannerCommandGateway {
        val channels = mutableMapOf<Long, Long>()
        var canRead = true
        val messages = mutableMapOf<Pair<Long, Long>, AnalyzeMessage>()
        override suspend fun channelGuildId(channelId: Long): Long? = channels[channelId]
        override suspend fun roleInGuild(guildId: Long, roleId: Long) = false
        override suspend fun presserCanRead(channelId: Long) = canRead
        override suspend fun fetchMessage(channelId: Long, messageId: Long) = messages[channelId to messageId]
    }

    private fun deps(gw: FakeGateway, svc: ScannerService = service("")) = AnalyzeDeps(svc, ScanRepo(openTempDb(tmp)), gw, tr)

    private fun keyOf(block: suspend () -> Unit): String = assertFailsWith<ModException> { runBlocking { block() } }.key

    @Test
    fun slashNeedsSomething() {
        val d = deps(FakeGateway())
        assertEquals("err-analyze-nothing", keyOf { requestFromOptions(d, guild, 5, 6, AnalyzeOptions("  ", " ", emptyList()), now) })
        val r = runBlocking { requestFromOptions(d, guild, 5, 6, AnalyzeOptions("hi <@1> <@&2>", null, listOf(AnalyzeAttachment("a.png", null, 1))), now) }
        assertEquals(listOf(Source.Text, Source.Attachments(1)), r.sources)
        assertEquals(1L, r.mentionCount)
        assertEquals(1L, r.roleMentionCount)
        assertEquals(AuthorContext.NEUTRAL, r.author)
        assertEquals(5L, r.channelId)
        assertEquals(6L, r.messageId)
    }

    @Test
    fun linkedMessageIsCheckedBeforeItIsFetched() {
        val gw = FakeGateway()
        val d = deps(gw)
        val opts = { link: String -> AnalyzeOptions(null, link, emptyList()) }
        val run = { link: String -> runBlocking { requestFromOptions(d, guild, 5, 6, opts(link), now) } }
        assertEquals("err-analyze-bad-link", keyOf { run("nope") })
        assertEquals("err-analyze-other-guild", keyOf { run("https://discord.com/channels/11/2/3") })
        // The channel must be this guild's.
        assertEquals("err-scanner-unknown-channel", keyOf { run("https://discord.com/channels/10/2/3") })
        gw.channels[2] = 11
        assertEquals("err-scanner-unknown-channel", keyOf { run("https://discord.com/channels/10/2/3") })
        gw.channels[2] = guild
        gw.canRead = false
        assertEquals("err-analyze-no-access", keyOf { run("https://discord.com/channels/10/2/3") })
        gw.canRead = true
        assertEquals("err-analyze-message-unavailable", keyOf { run("https://discord.com/channels/10/2/3") })
        gw.messages[2L to 3L] = AnalyzeMessage(
            id = 3, channelId = 2, authorId = 175_928_847_299_117_063, content = "hello <@1>", mentions = 1,
            attachments = listOf(AnalyzeAttachment("a.exe", null, 5)),
        )
        val r = run("https://discord.com/channels/10/2/3")
        assertEquals(listOf<Source>(Source.Message(guild, 2, 3)), r.sources)
        assertEquals("hello <@1>", r.text)
        assertEquals(175_928_847_299_117_063, r.author.authorId)
        assertTrue(r.author.accountCreatedAt > 0)
        assertEquals(1L, r.mentionCount)
        assertEquals(2L, r.channelId)
        assertEquals(3L, r.messageId)
        assertEquals(listOf("a.exe"), r.attachments.map { it.filename })
    }

    @Test
    fun forwardedMessagesAreAnalysedAndMentionsCountedFromText() {
        val m = AnalyzeMessage(
            id = 3, channelId = 2, authorId = 7, content = "  ",
            snapshots = listOf(AnalyzeSnapshot("free <@1> <@&2> <@&3>", listOf(AnalyzeAttachment("x.png", "image/png", 9)))),
            attachments = listOf(AnalyzeAttachment("own.txt", null, 1)),
            mentions = 5, roleMentions = 5,
        )
        val p = messageParts(m)
        assertEquals("free <@1> <@&2> <@&3>", p.text)
        assertEquals(listOf("own.txt", "x.png"), p.attachments.map { it.filename })
        assertEquals(1L, p.users)
        assertEquals(2L, p.roles)
        // With text of its own the reported counts are used.
        val q = messageParts(m.copy(content = "hi"))
        assertEquals("hi", q.text)
        assertEquals(5L, q.users)
    }

    @Test
    fun menuRequestTakesTheClickedMessage() {
        val d = deps(FakeGateway())
        val m = AnalyzeMessage(id = 3, channelId = 2, authorId = 175_928_847_299_117_063, content = "hi", joinedAt = 123)
        val r = runBlocking { requestFromMenu(d, guild, m, now) }
        assertEquals(listOf<Source>(Source.Message(guild, 2, 3)), r.sources)
        assertEquals(123L, r.author.joinedAt)
        assertEquals(0, r.author.priorPunishments)
        val many = m.copy(attachments = (0 until 12).map { AnalyzeAttachment("f$it.png", null, 1) })
        assertEquals(MAX_ATTACHMENTS, runBlocking { requestFromMenu(d, guild, many, now) }.attachments.size)
    }
}
