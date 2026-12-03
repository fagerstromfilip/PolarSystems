package net.polarsystems.polarbot.commands

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.ocr.ImageTextReader
import net.polarsystems.polarbot.ocr.Ocr
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.polarbot.visibility.alwaysVisible
import net.polarsystems.polarbot.visibility.prepareCommands
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.ThreatIndex
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `/check` and "Check with PolarBot": the engine, the reply, the rate limiter and the definitions. */
@EnabledOnOs(OS.LINUX, OS.MAC) // the stand-ins for tesseract are shell scripts
class CheckTest {
    private val tr = CommandDefs.translator
    private val loc = Locale.EN
    private val now = 1_800_000_000L
    private val cdn = "https://cdn.discordapp.com/attachments/1/2/shot.png?ex=1"

    @TempDir
    lateinit var tmp: Path

    private var scripts = 0

    private fun script(body: String): String {
        val f = tmp.resolve("tesseract-${scripts++}.sh")
        Files.writeString(f, "#!/bin/sh\n$body\n")
        f.toFile().setExecutable(true)
        return f.toString()
    }

    private fun png(): ByteArray {
        val out = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out)
        return out.toByteArray()
    }

    private fun service(db: Db = openTempDb(tmp)) =
        ScannerService(db, SharedThreatIndex(ThreatIndex.fromTexts(listOf("listed-phish.xyz\n"))), SharedThreatIndex(ThreatIndex.empty()))

    private val downloads = mutableListOf<String>()

    private fun reader(binary: String?, bytes: ByteArray = png()) =
        ImageTextReader(Ocr(binary, Duration.ofSeconds(5), 2, Duration.ofSeconds(5), tmp)) { url -> downloads += url; bytes }

    private fun deps(images: ImageTextReader?, svc: ScannerService = service()) = CheckDeps(svc, images, tr)

    private fun check(d: CheckDeps, input: CheckInput) = runBlocking { runCheck(d, loc, 42, input, now) }

    private fun shot(name: String = "shot.png", size: Long = 1000, url: String? = cdn, type: String? = "image/png") =
        AnalyzeAttachment(name, type, size, url)

    private fun embed(r: CheckReply) = (r as CheckReply.Embed).embed

    private fun field(e: MessageEmbed, key: String) = e.fields.first { it.name == tr.t(loc, key) }.value!!

    private fun everything(e: MessageEmbed) =
        listOfNotNull(e.title, e.description, e.footer?.text) .joinToString("\n") + "\n" + e.fields.joinToString("\n") { "${it.name}\n${it.value}" }

    // ---- the result ----

    @Test
    fun aScamTextGetsAPlainVerdictWithReasonsAdviceAndANoteThatNothingWasStored() {
        val e = embed(check(deps(null), CheckInput("free nitro https://listed-phish.xyz/claim", emptyList())))
        assertEquals(tr.t(loc, "check-band-severe"), field(e, "check-field-likelihood"))
        assertTrue("listed-phish.xyz" in field(e, "check-field-why"), field(e, "check-field-why"))
        assertEquals(tr.t(loc, "check-what-to-do-risky"), field(e, "check-field-what-to-do"))
        assertTrue("Nothing you sent was stored" in e.footer!!.text!!)
        assertNull(e.description, "no image, no notes")
        // Written for a member: no moderation wording, no scanner internals.
        val all = everything(e)
        for (word in listOf("moderator", "mods", "dry run", "threshold", "scanner would", "punish", "timeout", "log it", "scanner-", "scan-")) {
            assertFalse(word in all, "'$word' in:\n$all")
        }
    }

    @Test
    fun aHarmlessTextIsLowAndSaysSoInWords() {
        val e = embed(check(deps(null), CheckInput("see you at the game tonight, bring snacks", emptyList())))
        assertEquals(tr.t(loc, "check-band-low"), field(e, "check-field-likelihood"))
        assertEquals(tr.t(loc, "check-what-to-do-low"), field(e, "check-field-what-to-do"))
        assertEquals(tr.t(loc, "scan-explain-nothing"), field(e, "check-field-why"))
    }

    @Test
    fun everyBandHasWordsAndAColour() {
        for (id in listOf("low", "elevated", "high", "severe")) assertTrue(tr.has("check-band-$id"), id)
        assertEquals("low", bandId(0))
        assertEquals("elevated", bandId(40))
        assertEquals("high", bandId(60))
        assertEquals("severe", bandId(90))
    }

    @Test
    fun noServerListsApplyAndTheAuthorIsNeutral() {
        // The same text rates the same wherever it is checked: lists live in the guild config, which /check never reads.
        val a = embed(check(deps(null), CheckInput("free nitro https://dlscord.com/gift", emptyList())))
        val b = embed(check(deps(null), CheckInput("free nitro https://dlscord.com/gift", emptyList())))
        assertEquals(everything(a), everything(b))
        assertTrue("the real address is discord.com" in field(a, "check-field-why"))
    }

    @Test
    fun theTextInAnImageIsAddedToTheAnalysisAndNoted() {
        val ocrText = "free nitro https://listed-phish.xyz/claim"
        val withImage = embed(check(deps(reader(script("echo '$ocrText'"))), CheckInput("", listOf(shot()))))
        assertEquals(tr.t(loc, "check-band-severe"), field(withImage, "check-field-likelihood"))
        assertTrue(tr.t(loc, "check-note-image-text") in withImage.description!!)
        assertTrue("Text from image" in withImage.description!!)
        // The same words typed as text rate the same; an image without text adds nothing.
        val typed = embed(check(deps(null), CheckInput(ocrText, emptyList())))
        assertEquals(field(typed, "check-field-why"), field(withImage, "check-field-why"))
        // The image text joins the typed text.
        val joined = embed(check(deps(reader(script("echo 'https://listed-phish.xyz/claim'"))), CheckInput("free nitro", listOf(shot()))))
        assertEquals(tr.t(loc, "check-band-severe"), field(joined, "check-field-likelihood"))
        assertEquals(listOf(cdn), downloads.distinct())
    }

    @Test
    fun withoutOcrTheTextStillWorksAndTheImageIsSaidToBeSkipped() {
        for (images in listOf(null, reader(null))) {
            val e = embed(check(deps(images), CheckInput("hello friends", listOf(shot()))))
            assertTrue(tr.t(loc, "check-image-problem-unavailable") in e.description!!)
            assertEquals(tr.t(loc, "check-band-low"), field(e, "check-field-likelihood"))
        }
        // Only an image and no OCR: a plain answer, not a "Low" for something nobody read.
        for (images in listOf(null, reader(null))) {
            val r = check(deps(images), CheckInput("", listOf(shot())))
            assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-unavailable")), r)
        }
        assertTrue(downloads.isEmpty(), "an image was downloaded without OCR: $downloads")
    }

    @Test
    fun nothingToCheckAndImagesThatCannotBeRead() {
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-nothing")), check(deps(null), CheckInput("  ", emptyList())))
        val o = reader(script("echo ''"))
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-no-text")), check(deps(o), CheckInput("", listOf(shot()))))
        // A file that is not an image (it has an image type, but is not one).
        val fake = reader(script("echo x"), "just text".toByteArray())
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-not-an-image")), check(deps(fake), CheckInput("", listOf(shot()))))
        val note = embed(check(deps(fake), CheckInput("hello", listOf(shot()))))
        assertTrue(tr.t(loc, "check-image-problem-not-an-image") in note.description!!)
        // Too large to even download (announced size), or not on the CDN: said so, nothing downloaded.
        downloads.clear()
        val big = reader(script("echo x"))
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-file-too-large")), check(deps(big), CheckInput("", listOf(shot(size = 9L * 1024 * 1024)))))
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-download")), check(deps(big), CheckInput("", listOf(shot(url = "https://evil.example/a.png")))))
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-download")), check(deps(big), CheckInput("", listOf(shot(url = null)))))
        assertTrue(downloads.isEmpty(), "downloaded $downloads")
    }

    @Test
    fun hostileImagesAreAnswerNotCrashes() {
        val huge = reader(script("echo x"), ByteArray((8 * 1024 * 1024) + 1))
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-file-too-large")), check(deps(huge), CheckInput("", listOf(shot()))))
        val quick = ImageTextReader(Ocr(script("sleep 30"), Duration.ofMillis(400), 2, Duration.ofSeconds(5), tmp)) { png() }
        assertEquals(CheckReply.Text(tr.t(loc, "check-err-image-timed-out")), check(deps(quick), CheckInput("", listOf(shot()))))
    }

    @Test
    fun filesThatAreNotImagesAreRatedByNameAndTypeEvenWithoutText() {
        val e = embed(check(deps(null), CheckInput("", listOf(AnalyzeAttachment("free-nitro.exe", "application/octet-stream", 2048)))))
        assertTrue(".exe" in field(e, "check-field-why"), field(e, "check-field-why"))
    }

    @Test
    fun atMostThreeImagesAreRead() {
        val o = reader(script("echo hi"))
        check(deps(o), CheckInput("", (1..6).map { shot("s$it.png", url = "https://cdn.discordapp.com/attachments/1/2/s$it.png") }))
        assertEquals(3, downloads.size)
    }

    @Test
    fun theReplyFitsDiscordsLimitsWhateverTheImageSaid() {
        val o = reader(script("head -c 3900 /dev/zero | tr '\\0' 'x'; echo ' https://bit.ly/x @everyone'"))
        val e = embed(check(deps(o), CheckInput("👍".repeat(900), listOf(shot()))))
        assertTrue(e.length <= 6000)
        assertTrue(e.fields.all { it.value!!.length <= 1024 })
        // The image text itself is not echoed back (it is only analysed).
        assertFalse("xxxxxxxx" in everything(e))
    }

    // ---- nothing stored, nothing logged ----

    @Test
    fun nothingIsStored() {
        val db = openTempDb(tmp)
        val svc = service(db)
        val changes = { db.tx { c -> c.createStatement().use { st -> st.executeQuery("SELECT total_changes()").use { rs -> rs.next(); rs.getLong(1) } } } }
        runBlocking { svc.guildConfig(1) }
        val before = changes()
        val o = reader(script("echo 'free nitro https://listed-phish.xyz/claim'"))
        repeat(3) {
            check(deps(o, svc), CheckInput("see https://listed-phish.xyz/a", listOf(shot())))
            check(deps(o, svc), CheckInput("", listOf(shot())))
        }
        assertEquals(0, svc.trackedUsers(), "the behaviour tracker was fed")
        assertEquals(before, changes(), "a check wrote to the DB")
        // No temp files are left behind by OCR either.
        assertTrue(Files.list(tmp).use { s -> s.noneMatch { it.fileName.toString().startsWith("polarbot-ocr-") } })
    }

    @Test
    fun onlyTheUserAndTheRatingAreLoggedNeverTheTextOrTheImageText() {
        val typed = "SECRET-TYPED-TEXT-9 https://listed-phish.xyz/typed"
        val seen = "SECRET-IMAGE-TEXT-7 https://listed-phish.xyz/image"
        val root = LoggerFactory.getLogger("net.polarsystems.polarbot") as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val levelBefore = root.level
        root.level = ch.qos.logback.classic.Level.TRACE
        root.addAppender(appender)
        try {
            val o = reader(script("echo '$seen'"))
            check(deps(o), CheckInput(typed, listOf(shot())))
            check(deps(o), CheckInput("", listOf(shot())))
            check(deps(null), CheckInput(typed, listOf(shot("SECRET-FILE-NAME.exe", url = null, type = null))))
        } finally {
            root.detachAppender(appender)
            root.level = levelBefore
        }
        val lines = appender.list.map { it.formattedMessage }
        assertTrue(lines.any { it.startsWith("check user=42 rating=") }, lines.toString())
        for (line in lines) {
            for (secret in listOf("SECRET", "listed-phish", "free nitro")) assertFalse(secret in line, line)
        }
    }

    // ---- /scanner analyze with OCR ----

    @Test
    fun scannerAnalyzeAddsTheImageTextAndShowsItCapped() {
        val svc = service()
        val seen = "free nitro https://listed-phish.xyz/claim"
        val long = "line one\n" + "w".repeat(2000)
        val deps = AnalyzeDeps(svc, net.polarsystems.polarbot.db.ScanRepo(openTempDb(tmp)), object : ScannerCommandGateway {
            override suspend fun channelGuildId(channelId: Long): Long? = null
            override suspend fun roleInGuild(guildId: Long, roleId: Long) = false
            override suspend fun presserCanRead(channelId: Long) = false
            override suspend fun fetchMessage(channelId: Long, messageId: Long): AnalyzeMessage? = null
        }, tr, reader(script("echo '$seen'; echo '$long'")))
        val req = AnalyzeRequest(listOf(Source.Text), "hello", listOf(shot()), AuthorContext.NEUTRAL, 5, 6, 0, 0)
        val e = runBlocking { analyzeReply(deps, loc, 10, 42, req, now) }
        val shown = field(e, "scanner-analyze-field-image-text")
        assertTrue(shown.startsWith("```\nfree nitro"), shown)
        assertTrue(shown.length <= 1024)
        assertTrue(e.length <= 6000)
        assertTrue(field(e, "scanner-analyze-field-rating").contains("/100"))
        assertTrue(e.fields.first { it.name == tr.t(loc, "scanner-analyze-field-rating") }.value!!.let { "Severe" in it || "High" in it }, "the image text was not analysed")
        // Without an image the embed is as before: no such field.
        val plain = runBlocking { analyzeReply(deps, loc, 10, 42, req.copy(attachments = emptyList()), now) }
        assertTrue(plain.fields.none { it.name == tr.t(loc, "scanner-analyze-field-image-text") })
        // When OCR did not run, the result says so (no OCR here; and a busy reader).
        val offDeps = AnalyzeDeps(svc, net.polarsystems.polarbot.db.ScanRepo(openTempDb(tmp)), deps.gateway, tr, null)
        val off = runBlocking { analyzeReply(offDeps, loc, 10, 42, req, now) }
        assertTrue(tr.t(loc, "check-image-problem-unavailable") in off.description!!, off.description)
        assertTrue(off.fields.none { it.name == tr.t(loc, "scanner-analyze-field-image-text") })
        // Backticks cannot end the block.
        assertFalse("`" in imageTextBlock("a ``` b").removePrefix("```\n").removeSuffix("\n```"))
    }

    // ---- the rate limit ----

    @Test
    fun fivePerMinutePerUser() {
        val limiter = RateLimiter(5, Duration.ofMinutes(1), 100)
        val s = 1_000_000_000L
        repeat(5) { assertNull(limiter.check(1, it * s)) }
        val wait = limiter.check(1, 5 * s)
        assertNotNull(wait)
        assertTrue(wait in 1..Duration.ofMinutes(1).toNanos(), "$wait")
        assertEquals(Duration.ofSeconds(55).toNanos(), wait)
        // Another user is unaffected; refusals are not counted as uses.
        assertNull(limiter.check(2, 5 * s))
        assertNotNull(limiter.check(1, 59 * s))
        // The first use ages out of the window: one more is allowed, then it is full again.
        assertNull(limiter.check(1, 60 * s))
        assertNotNull(limiter.check(1, 60 * s + 1))
        assertNull(limiter.check(1, 61 * s))
    }

    @Test
    fun theLimiterRemembersAtMostTheCapUsers() {
        val limiter = RateLimiter(5, Duration.ofMinutes(1), 10)
        for (u in 1L..50L) assertNull(limiter.check(u, u))
        assertTrue(limiter.size() <= 10, "${limiter.size()}")
    }

    // ---- definitions ----

    @Test
    fun checkIsOpenEverywhereAndAlwaysVisible() {
        assertEquals(listOf("check", CHECK_MENU_NAME), CheckCommands.data.map { it.name })
        assertEquals(Command.Type.SLASH, CheckCommands.data[0].type)
        assertEquals(Command.Type.MESSAGE, CheckCommands.data[1].type)
        val everywhere = setOf(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
        for (cmd in CheckCommands.data) {
            assertTrue(CheckCommands.handles(cmd.name))
            assertEquals(everywhere, cmd.contexts.toSet(), cmd.name)
            assertEquals(setOf(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL), cmd.integrationTypes.toSet(), cmd.name)
            assertTrue(Commands.isOpen(cmd.name))
            assertTrue(alwaysVisible(cmd.name))
        }
        assertTrue(Commands.open.any { it === CheckCommands })
        assertTrue(CHECK_MENU_NAME.length <= 32)
        // Always visible: no `default_member_permissions` is added.
        for (cmd in prepareCommands(CheckCommands.data)) assertNull(cmd.defaultPermissions.permissionsRaw, cmd.name)
        val slash = CheckCommands.data[0] as SlashCommandData
        assertEquals(listOf("text", "image"), slash.options.map { it.name })
        assertEquals(listOf(OptionType.STRING, OptionType.ATTACHMENT), slash.options.map { it.type })
        assertEquals(listOf(false, false), slash.options.map { it.isRequired })
        assertEquals(2000, slash.options[0].maxLength)
        assertTrue(slash.description.length in 1..100)
        assertTrue(slash.options.all { it.description.length in 1..100 })
        assertEquals(Level.USER, net.polarsystems.polarbot.commands.levelFor("check", null))
        assertNull(net.polarsystems.polarbot.visibility.requiredLevel("check"))
    }

    @Test
    fun everyCheckTextExists() {
        val keys = listOf(
            "cmd-check-desc", "cmd-check-opt-text-desc", "cmd-check-opt-image-desc", CHECK_MENU_DESC_KEY, "check-title",
            "check-field-likelihood", "check-field-why", "check-field-what-to-do", "check-footer", "check-note-image-text",
            "check-what-to-do-low", "check-what-to-do-risky", "check-err-rate-limit", "check-err-nothing", "check-err-image-no-text",
            "help-check-summary", "help-check-example", "help-check-details", "help-check-examples", "help-check-opt-text",
            "help-check-opt-image", "scanner-analyze-field-image-text",
        ) + net.polarsystems.polarbot.ocr.OcrProblem.entries.flatMap { listOf("check-image-problem-${it.id}", "check-err-image-${it.id}") }
        for (key in keys) assertTrue(tr.has(key), "missing $key")
    }
}
