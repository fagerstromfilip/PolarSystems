package net.polarsystems.polarbot.ocr

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.commands.Refusal
import net.polarsystems.polarbot.commands.RefusalException
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Review Focus 4: hostile images, tesseract missing or hanging, the concurrency cap, and no image text in the logs. */
@EnabledOnOs(OS.LINUX, OS.MAC) // the stand-ins for tesseract are shell scripts
class OcrTest {
    @TempDir
    lateinit var tmp: Path

    private fun png(w: Int = 8, h: Int = 8): ByteArray {
        val out = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", out)
        return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        val body = type.toByteArray(Charsets.US_ASCII) + data
        out.write(body)
        out.write(ByteBuffer.allocate(4).putInt(CRC32().also { it.update(body) }.value.toInt()).array())
    }

    /** A PNG that announces [w] x [h] pixels and has only the start of its pixel data: decoding it would be a bomb. */
    private fun bombHeader(w: Int, h: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        chunk(out, "IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(0).put(0).put(0).put(0).array())
        chunk(out, "IDAT", byteArrayOf(0x78, 0x9c.toByte(), 0x63, 0x00, 0x00, 0x00, 0x02, 0x00, 0x01))
        return out.toByteArray()
    }

    private var scripts = 0

    /** A stand-in for tesseract: a shell script. All scripts are written before anything runs (no "text file busy"). */
    private fun script(body: String): String {
        val f = tmp.resolve("tesseract-${scripts++}.sh")
        Files.writeString(f, "#!/bin/sh\n$body\n")
        f.toFile().setExecutable(true)
        return f.toString()
    }

    private fun ocr(binary: String?, timeout: Duration = Duration.ofSeconds(10), concurrency: Int = 1, queueWait: Duration = Duration.ofSeconds(30)) =
        Ocr(binary, timeout, concurrency, queueWait, tmpDir = tmp.resolve("work").also { Files.createDirectories(it) })

    private fun workFiles() = Files.list(tmp.resolve("work")).use { it.toList() }

    private fun read(ocr: Ocr, bytes: ByteArray) = runBlocking { ocr.read(bytes) }

    private fun text(r: OcrResult) = (r as OcrResult.Text).text

    @Test
    fun readsTheTextTesseractPrints() {
        val o = ocr(script("echo 'Free Nitro'; echo 'claim now'"))
        assertTrue(o.available)
        assertEquals("Free Nitro\nclaim now", text(read(o, png())))
    }

    @Test
    fun runsWithoutAShellOnARecodedPngWithTheDocumentedArguments() {
        val args = tmp.resolve("args.txt")
        val head = tmp.resolve("head.txt")
        val o = ocr(script("echo \"\$@\" > $args; head -c 8 \"\$1\" | od -An -tx1 > $head; echo ok"))
        assertEquals("ok", text(read(o, png())))
        val recorded = Files.readString(args).trim().split(' ')
        assertEquals(listOf("stdout", "-l", "eng", "--psm", "6"), recorded.drop(1))
        assertTrue(recorded[0].startsWith(tmp.resolve("work").toString()) && recorded[0].endsWith(".png"), recorded[0])
        assertEquals("89 50 4e 47 0d 0a 1a 0a", Files.readString(head).trim())
    }

    @Test
    fun theTempFileIsDeletedAfterwardsWhateverHappens() {
        val cases = mapOf(
            "ok" to "echo fine",
            "exit status" to "exit 3",
            "hang" to "sleep 30",
        )
        for ((what, body) in cases) {
            val o = ocr(script(body), timeout = Duration.ofMillis(600))
            read(o, png())
            assertTrue(workFiles().isEmpty(), "$what left ${workFiles()}")
            assertEquals(1, o.freeSlots(), "$what kept a slot")
        }
        // Also when the image is refused before tesseract: nothing is created.
        read(ocr(script("echo x")), "not an image".toByteArray())
        assertTrue(workFiles().isEmpty())
    }

    @Test
    fun aHugeAnnouncedSizeIsRefusedFromTheHeaderBeforeAnythingIsDecoded() {
        val ran = tmp.resolve("ran")
        val o = ocr(script("touch $ran; echo x"))
        // 100000 x 100000 would be 10 gigapixels; the pixel data is not even there, so a decode attempt could not succeed.
        assertEquals(OcrResult.Problem(OcrProblem.DIMENSIONS_TOO_LARGE), read(o, bombHeader(100_000, 100_000)))
        assertEquals(OcrResult.Problem(OcrProblem.DIMENSIONS_TOO_LARGE), read(o, bombHeader(OCR_MAX_DIM + 1, 10)))
        assertEquals(OcrResult.Problem(OcrProblem.DIMENSIONS_TOO_LARGE), read(o, bombHeader(10, OCR_MAX_DIM + 1)))
        assertFalse(Files.exists(ran), "tesseract was started for a refused image")
        assertTrue(workFiles().isEmpty())
    }

    @Test
    fun theLimitItselfIsAccepted() {
        val o = ocr(script("echo ok"))
        assertEquals("ok", text(read(o, png(OCR_MAX_DIM, 2))))
    }

    @Test
    fun filesThatAreNotImagesAreRefused() {
        val ran = tmp.resolve("ran")
        val o = ocr(script("touch $ran; echo x"))
        for (bytes in listOf(
            "hello".toByteArray(),
            ByteArray(0),
            "MZ\u0090\u0000 a windows program".toByteArray(),
            "<svg xmlns='http://www.w3.org/2000/svg'><text>hi</text></svg>".toByteArray(),
            "%PDF-1.7".toByteArray(),
        )) {
            assertEquals(OcrResult.Problem(OcrProblem.NOT_AN_IMAGE), read(o, bytes))
        }
        // The right start but no image behind it.
        assertEquals(OcrResult.Problem(OcrProblem.UNREADABLE), read(o, png().copyOf(30)))
        assertEquals(OcrResult.Problem(OcrProblem.UNREADABLE), read(o, byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)))
        assertFalse(Files.exists(ran))
    }

    @Test
    fun anOversizedFileIsRefusedFirst() {
        val ran = tmp.resolve("ran")
        val o = ocr(script("touch $ran; echo x"))
        val big = png() + ByteArray((OCR_MAX_BYTES + 1).toInt())
        assertEquals(OcrResult.Problem(OcrProblem.FILE_TOO_LARGE), read(o, big))
        assertFalse(Files.exists(ran))
    }

    @Test
    fun withoutTesseractEverythingIsUnavailableAndNothingThrows() {
        val none = Ocr(null)
        assertFalse(none.available)
        assertEquals(OcrResult.Problem(OcrProblem.UNAVAILABLE), read(none, png()))
        // A configured path that does not exist cannot be started: a failure, not a crash.
        assertEquals(OcrResult.Problem(OcrProblem.FAILED), read(ocr("/nonexistent/dir/tesseract"), png()))
    }

    @Test
    fun tesseractIsLookedUpOnPathOnceAsAnAbsolutePath() {
        val bin = tmp.resolve("bin").also { Files.createDirectories(it) }
        assertNull(Ocr.resolve(null))
        assertNull(Ocr.resolve(""))
        assertNull(Ocr.resolve(bin.toString()))
        val plain = bin.resolve("tesseract")
        Files.writeString(plain, "#!/bin/sh\n")
        assertNull(Ocr.resolve(bin.toString()), "a file that is not executable is not tesseract")
        plain.toFile().setExecutable(true)
        assertEquals(plain.toString(), Ocr.resolve("/nonexistent:$bin"))
        assertNull(Ocr.resolve("bin"), "a relative PATH entry is ignored")
        assertFalse(Ocr.detect("").available)
        assertTrue(Ocr.detect(bin.toString()).available)
    }

    @Test
    fun aHangingTesseractIsKilledAtTheTimeoutWithEverythingItStarted() {
        val pidFile = tmp.resolve("child.pid")
        // The shell does not exec: `sleep` is a child that keeps the output pipe open.
        val o = ocr(script("sleep 60 & echo \$! > $pidFile; wait"), timeout = Duration.ofMillis(700))
        val started = System.nanoTime()
        assertEquals(OcrResult.Problem(OcrProblem.TIMED_OUT), read(o, png()))
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue(seconds < 8, "took $seconds s")
        val pid = Files.readString(pidFile).trim().toLong()
        val deadline = System.nanoTime() + 3_000_000_000L
        while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false) && System.nanoTime() < deadline) Thread.sleep(20)
        assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "the child of tesseract is still running")
        assertEquals(1, o.freeSlots())
    }

    @Test
    fun aFailingTesseractIsAFailure() {
        assertEquals(OcrResult.Problem(OcrProblem.FAILED), read(ocr(script("echo partial; exit 1")), png()))
    }

    @Test
    fun noMoreThanTheLimitRunAtOnce() {
        val log = tmp.resolve("events.log")
        val o = ocr(script("echo s >> $log; sleep 0.3; echo e >> $log; echo text"))
        // One running and the whole waiting queue: all are served, one at a time.
        val results = runBlocking { (1..1 + OCR_MAX_WAITING).map { async(Dispatchers.Default) { o.read(png()) } }.awaitAll() }
        assertTrue(results.all { it is OcrResult.Text && it.text == "text" }, results.toString())
        var running = 0
        var peak = 0
        for (line in Files.readAllLines(log)) {
            if (line == "s") running++ else running--
            peak = maxOf(peak, running)
        }
        assertEquals(2 * (1 + OCR_MAX_WAITING), Files.readAllLines(log).size)
        assertTrue(peak in 1..1, "peak $peak")
        assertEquals(1, o.freeSlots())
    }

    @Test
    fun manyRequestsRunOneAtATimeTheQueueIsBoundedTheRestAreBusyAndNoIoThreadIsBlocked() {
        val o = ocr(script("sleep 0.5; echo text"))
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val downloads = java.util.concurrent.atomic.AtomicInteger()
        val reader = ImageTextReader(o) {
            downloads.incrementAndGet()
            peak.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            try { png() } finally { inFlight.decrementAndGet() }
        }
        val results = runBlocking {
            val all = (1..40).map { async(Dispatchers.Default) { reader.read(listOf("u")) } }
            // While they wait, the IO pool (64 threads) is free: 80 short jobs on it finish at once.
            kotlinx.coroutines.withTimeout(3000) { (1..80).map { async(Dispatchers.IO) { Thread.sleep(20) } }.awaitAll() }
            all.awaitAll()
        }
        val served = results.count { it.text == "text" }
        val busy = results.count { OcrProblem.BUSY in it.problems }
        assertEquals(40, served + busy)
        assertEquals(1 + OCR_MAX_WAITING, served, "one running and a queue of $OCR_MAX_WAITING")
        assertEquals(40 - 1 - OCR_MAX_WAITING, busy)
        // Only the served ones downloaded anything, never in parallel, and an image waiting for its slot is not in memory yet.
        assertEquals(served, downloads.get())
        assertEquals(1, peak.get())
        assertEquals(1, o.freeSlots())
    }

    @Test
    fun aMetadataBombInASmallPngIsNotInflated() {
        // 8 x 8 pixels, but a zTXt chunk that inflates to 400 MB (it compresses to about 400 kB). (This JDK caps text chunks itself,
        // so the test passes with metadata parsing on too; it guards the regression on JDKs and plugins that do not.)
        val out = ByteArrayOutputStream()
        val real = png()
        out.write(real, 0, 8)
        // IHDR of the real image, then the bomb, then the rest.
        val ihdrEnd = 8 + 4 + 4 + 13 + 4
        out.write(real, 8, ihdrEnd - 8)
        val deflater = java.util.zip.Deflater(9)
        val packed = ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(packed, deflater).use { d ->
            val block = ByteArray(1 shl 20)
            repeat(400) { d.write(block) }
        }
        val ztxt = ByteArrayOutputStream()
        ztxt.write("Comment".toByteArray()); ztxt.write(0); ztxt.write(0); ztxt.write(packed.toByteArray())
        chunk(out, "zTXt", ztxt.toByteArray())
        out.write(real, ihdrEnd, real.size - ihdrEnd)
        val o = ocr(script("echo fine"))
        val heapBefore = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        val started = System.nanoTime()
        assertEquals("fine", text(read(o, out.toByteArray())))
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue(seconds < 5, "took $seconds s: the metadata was parsed")
        val grown = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } - heapBefore
        assertTrue(grown < 200L * 1024 * 1024, "heap grew by $grown")
    }

    @Test
    fun tesseractGetsOnlyAMinimalEnvironment() {
        val env = tmp.resolve("env.txt")
        val o = ocr(script("env > $env; echo ok"))
        assertEquals("ok", text(read(o, png())))
        val names = Files.readAllLines(env).map { it.substringBefore('=') }.filter { it != "PWD" && it != "SHLVL" && it != "_" && it != "OLDPWD" }.toSet()
        assertTrue(names.all { it in setOf("PATH", "OMP_THREAD_LIMIT", "TESSDATA_PREFIX") }, names.toString())
        assertTrue("OMP_THREAD_LIMIT" in names && "PATH" in names)
    }

    @Test
    fun whenBothSlotsStayTakenTheNextOneIsBusyNotQueuedForever() {
        val o = ocr(script("sleep 2; echo late"), concurrency = 1, queueWait = Duration.ofMillis(200))
        val results = runBlocking {
            val first = async(Dispatchers.Default) { o.read(png()) }
            Thread.sleep(300)
            val second = o.read(png())
            second to first.await()
        }
        assertEquals(OcrResult.Problem(OcrProblem.BUSY), results.first)
        assertEquals("late", text(results.second))
    }

    @Test
    fun outputIsCappedAndAnEndlessWriterIsStopped() {
        val started = System.nanoTime()
        val endless = read(ocr(script("exec yes aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")), png()) as OcrResult.Text
        assertTrue(endless.text.length in OCR_MAX_CHARS - 1..OCR_MAX_CHARS, "${endless.text.length}") // a cut-off trailing newline is trimmed
        assertTrue(endless.truncated)
        assertTrue((System.nanoTime() - started) / 1e9 < 8, "waited for an endless writer")
        val big = read(ocr(script("head -c 100000 /dev/zero | tr '\\0' 'b'")), png()) as OcrResult.Text
        assertEquals(OCR_MAX_CHARS, big.text.length)
        // Exactly the cap is not truncated.
        val exact = read(ocr(script("head -c $OCR_MAX_CHARS /dev/zero | tr '\\0' 'c'")), png()) as OcrResult.Text
        assertEquals(OCR_MAX_CHARS, exact.text.length)
        assertFalse(exact.truncated)
    }

    @Test
    fun theTextIsCleanedOfControlCharacters() {
        assertEquals("hello\nworld", text(read(ocr(script("printf 'hello\\r\\n\\007world\\n\\f'")), png())))
        assertEquals("", text(read(ocr(script("printf '\\f'")), png())))
        assertEquals("ünï 日本", text(read(ocr(script("printf 'ünï 日本\\n'")), png())))
    }

    @Test
    fun imageTextsKeepAtMostTheCapAcrossImagesAndSkipTheRest() {
        val o = ocr(script("head -c 3000 /dev/zero | tr '\\0' 'z'"))
        val reader = ImageTextReader(o) { png() }
        val r = runBlocking { reader.read(listOf("u1", "u2", "u3", "u4", "u5")) }
        assertEquals(MAX_OCR_IMAGES, r.tried)
        assertTrue(r.text.length <= MAX_IMAGE_TEXT_CHARS)
        assertTrue(r.problems.isEmpty())
    }

    @Test
    fun downloadFailuresAndMissingTesseractAreProblemsNotCrashes() {
        val o = ocr(script("echo hi"))
        val failing = ImageTextReader(o) { throw RefusalException(Refusal("gif-err-download")) }
        assertEquals(setOf(OcrProblem.DOWNLOAD), runBlocking { failing.read(listOf("u")) }.problems)
        val large = ImageTextReader(o) { throw RefusalException(Refusal("gif-err-too-large")) }
        assertEquals(setOf(OcrProblem.FILE_TOO_LARGE), runBlocking { large.read(listOf("u")) }.problems)
        val off = ImageTextReader(Ocr(null)) { error("must not download without tesseract") }
        assertFalse(off.available)
        assertEquals(setOf(OcrProblem.UNAVAILABLE), runBlocking { off.read(listOf("u")) }.problems)
        assertEquals(ImageTexts.NONE.tried, runBlocking { off.read(emptyList()) }.tried)
    }

    @Test
    fun theRecognisedTextNeverReachesTheLogs() {
        val secret = "SECRET-OCR-WORDS-4711"
        val root = LoggerFactory.getLogger("net.polarsystems.polarbot") as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val levelBefore = root.level
        root.level = ch.qos.logback.classic.Level.TRACE
        root.addAppender(appender)
        try {
            val o = ocr(script("echo $secret"))
            val r = read(o, png())
            assertEquals(secret, text(r))
            // Failures too (the process printed the text, then failed).
            read(ocr(script("echo $secret; exit 2")), png())
            read(ocr(script("echo $secret; sleep 30"), timeout = Duration.ofMillis(500)), png())
            val reader = ImageTextReader(o) { png() }
            val texts = runBlocking { reader.read(listOf("u")) }
            assertEquals(secret, texts.text)
            // Printing the results, as a careless log line would, does not show the text either.
            assertFalse(r.toString().contains(secret))
            assertFalse(texts.toString().contains(secret))
        } finally {
            root.detachAppender(appender)
            root.level = levelBefore
        }
        assertTrue(appender.list.isNotEmpty(), "the OCR code logged nothing at all, so this proves nothing")
        for (event in appender.list) {
            assertFalse(event.formattedMessage.contains(secret), event.formattedMessage)
            assertFalse((event.argumentArray ?: emptyArray()).any { it.toString().contains(secret) })
        }
    }
}
