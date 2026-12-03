package net.polarsystems.polarbot.ocr

import net.polarsystems.polarbot.config.BOT_TUNING
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.polarbot.commands.RefusalException
import net.polarsystems.polarbot.imaging.ImageFormat
import net.polarsystems.polarbot.imaging.readerFor
import net.polarsystems.polarbot.imaging.sniff
import org.slf4j.LoggerFactory
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO

// Reads the text in an image with the `tesseract` command (Debian package tesseract-ocr, English data). Used by `/check`
// and `/scanner analyze` only; the live scanner never reads images (CPU).
//
// Everything about an image is untrusted, so it is bounded before it costs anything: the file size is checked first, the
// dimensions are read from the header (never a full decode of something huge), the picture is re-encoded to a plain PNG in
// a private temp file (so tesseract never parses the original), the process has no shell, a hard timeout and a bounded
// output, and at most [CONCURRENCY] run at once. The recognised text is returned to the caller for the one analysis and is
// never logged or stored; the temp file is deleted in every case.

/** Largest image file read (the same cap as the downloader). */
const val OCR_MAX_BYTES: Long = 8L * 1024 * 1024

/** Largest width or height read. */
const val OCR_MAX_DIM: Int = 3000

/** Longest a tesseract run may take; it is killed (with anything it started) at this deadline. */
val OCR_TIMEOUT: Duration get() = Duration.ofSeconds(BOT_TUNING["ocr.timeout_secs"])

/** Most characters of text one image yields. */
const val OCR_MAX_CHARS: Int = 4000

/**
 * Images downloaded and read at once (the whole unit: download, decode, tesseract). Up to [OCR_MAX_WAITING] more wait, for
 * at most [OCR_QUEUE_WAIT]; everything beyond that is answered [OcrProblem.BUSY] at once.
 */
val OCR_CONCURRENCY: Int get() = BOT_TUNING["ocr.concurrency"].toInt()
val OCR_QUEUE_WAIT: Duration get() = Duration.ofSeconds(BOT_TUNING["ocr.queue_wait_secs"])
val OCR_MAX_WAITING: Int get() = BOT_TUNING["ocr.max_waiting"].toInt()

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.ocr")

/** Why an image gave no text. [id] is the suffix of the user-facing text key. */
enum class OcrProblem(val id: String) {
    /** The file is not a PNG, JPEG, WebP or GIF image. */
    NOT_AN_IMAGE("not-an-image"),

    /** More than [OCR_MAX_BYTES]. */
    FILE_TOO_LARGE("file-too-large"),

    /** Wider or taller than [OCR_MAX_DIM] pixels. */
    DIMENSIONS_TOO_LARGE("dimensions-too-large"),

    /** An image that does not decode. */
    UNREADABLE("unreadable"),

    /** Tesseract did not finish within [OCR_TIMEOUT]. */
    TIMED_OUT("timed-out"),

    /** Both tesseract slots stayed taken for [OCR_QUEUE_WAIT]. */
    BUSY("busy"),

    /** The image could not be downloaded. */
    DOWNLOAD("download"),

    /** Tesseract is not installed on this server. */
    UNAVAILABLE("unavailable"),

    /** Tesseract failed to run or exited with an error. */
    FAILED("failed"),
}

/** The outcome of reading one image. Never printed with its text: [toString] hides it. */
sealed interface OcrResult {
    /** [text] may be empty (an image without text). [truncated]: more than [OCR_MAX_CHARS] characters were found. */
    class Text(val text: String, val truncated: Boolean = false) : OcrResult {
        override fun toString(): String = "Text(${text.length} chars)"
    }

    data class Problem(val problem: OcrProblem) : OcrResult
}

/**
 * The tesseract wrapper. [binary] is the absolute path of the executable, or `null` when it is not installed (every read
 * then answers [OcrProblem.UNAVAILABLE] and callers skip image text). The other parameters exist for tests.
 */
class Ocr(
    private val binary: String?,
    private val timeout: Duration = OCR_TIMEOUT,
    concurrency: Int = OCR_CONCURRENCY,
    private val queueWait: Duration = OCR_QUEUE_WAIT,
    private val tmpDir: Path = Path.of(System.getProperty("java.io.tmpdir")),
    private val maxWaiting: Int = OCR_MAX_WAITING,
) {
    private val permits = Semaphore(concurrency)
    private val waiting = AtomicInteger()

    /** Whether tesseract was found at startup. */
    val available: Boolean get() = binary != null

    /** Slots not in use. */
    fun freeSlots(): Int = permits.availablePermits

    /**
     * Runs [block] holding the one slot (the caller downloads inside it, so a waiting request holds no image in memory).
     * Waits suspended (no thread blocked) behind at most [maxWaiting] others for at most [queueWait]; a full queue or a
     * timeout gives [busy] at once.
     */
    suspend fun <T> inSlot(busy: T, block: suspend () -> T): T {
        if (!permits.tryAcquire()) {
            if (waiting.incrementAndGet() > maxWaiting) {
                waiting.decrementAndGet()
                return busy
            }
            val got = try {
                withTimeoutOrNull(queueWait.toMillis()) { permits.acquire(); true } ?: false
            } finally {
                waiting.decrementAndGet()
            }
            if (!got) return busy
        }
        try {
            return block()
        } finally {
            permits.release()
        }
    }

    /** The text of the image [bytes] (see [readHeld]), once a slot is free. */
    suspend fun read(bytes: ByteArray): OcrResult = inSlot<OcrResult>(OcrResult.Problem(OcrProblem.BUSY)) { readHeld(bytes) }

    /**
     * The text of the image [bytes] (PNG, JPEG, WebP or GIF; first frame); the caller holds the slot ([inSlot]). Does the
     * blocking work on the IO pool.
     */
    internal suspend fun readHeld(bytes: ByteArray): OcrResult {
        if (binary == null) return OcrResult.Problem(OcrProblem.UNAVAILABLE)
        if (bytes.size > OCR_MAX_BYTES) return OcrResult.Problem(OcrProblem.FILE_TOO_LARGE)
        return try {
            runInterruptible(Dispatchers.IO) { readBlocking(binary, bytes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("ocr failed: {}", e.javaClass.simpleName)
            OcrResult.Problem(OcrProblem.FAILED)
        }
    }

    private fun readBlocking(bin: String, bytes: ByteArray): OcrResult {
        var png: Path? = null
        try {
            val prepared = try {
                prepare(bytes)
            } catch (p: ProblemException) {
                return OcrResult.Problem(p.problem)
            }
            png = Files.createTempFile(tmpDir, "polarbot-ocr-", ".png")
            Files.write(png, prepared)
            val started = System.nanoTime()
            val result = runTesseract(bin, png)
            log.info(
                "ocr done ms={} outcome={}", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                if (result is OcrResult.Problem) result.problem.id else "ok",
            )
            return result
        } finally {
            png?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun runTesseract(bin: String, png: Path): OcrResult {
        // No shell: the arguments are passed as they are. One OpenMP thread, so one run uses one core.
        val builder = ProcessBuilder(bin, png.toString(), "stdout", "-l", "eng", "--psm", "6")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
        // Only what tesseract needs: nothing of the bot's own environment (secrets, credentials directory) is handed on.
        val env = builder.environment()
        env.clear()
        env["PATH"] = System.getenv("PATH") ?: "/usr/bin:/bin"
        env["OMP_THREAD_LIMIT"] = "1"
        System.getenv("TESSDATA_PREFIX")?.let { env["TESSDATA_PREFIX"] = it }
        val process = try {
            builder.start()
        } catch (e: java.io.IOException) {
            net.polarsystems.db.SpawnGuard.check(e, "tesseract")
            log.warn("ocr: cannot start tesseract: {}", e.javaClass.simpleName)
            return OcrResult.Problem(OcrProblem.FAILED)
        }
        val timedOut = AtomicBoolean(false)
        val watchdog = watchdogs.schedule({
            timedOut.set(true)
            killTree(process)
        }, timeout.toMillis(), TimeUnit.MILLISECONDS)
        try {
            runCatching { process.outputStream.close() }
            val buf = CharArray(OCR_MAX_CHARS + 1)
            var n = 0
            try {
                InputStreamReader(process.inputStream, Charsets.UTF_8).use { reader ->
                    while (n < buf.size) {
                        val r = reader.read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                    }
                }
            } catch (e: java.io.IOException) {
                // The stream was closed under us: the watchdog killed the process.
            }
            val overCap = n > OCR_MAX_CHARS
            if (overCap || timedOut.get()) killTree(process)
            val exited = process.waitFor(2, TimeUnit.SECONDS)
            if (timedOut.get()) return OcrResult.Problem(OcrProblem.TIMED_OUT)
            if (!overCap && (!exited || process.exitValue() != 0)) {
                if (!exited) killTree(process)
                log.info("ocr: tesseract exited with status {}", if (exited) process.exitValue() else -1)
                return OcrResult.Problem(OcrProblem.FAILED)
            }
            return OcrResult.Text(clean(String(buf, 0, minOf(n, OCR_MAX_CHARS))), truncated = overCap)
        } finally {
            watchdog.cancel(false)
            killTree(process)
        }
    }

    companion object {
        private val watchdogs: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "polarbot-ocr-watchdog").apply { isDaemon = true }
        }

        /** Kills [process] and everything it started (a shell script's `sleep` keeps the output pipe open otherwise). */
        private fun killTree(process: Process) {
            val handle = process.toHandle()
            runCatching { handle.descendants().forEach { it.destroyForcibly() } }
            process.destroyForcibly()
        }

        /** The first executable `tesseract` on [path] (a `PATH` string), as an absolute path; `null` when there is none. */
        fun resolve(path: String?): String? = path.orEmpty().split(File.pathSeparatorChar)
            .filter { it.isNotEmpty() && File(it).isAbsolute }
            .map { File(it, "tesseract") }
            .firstOrNull { it.isFile && it.canExecute() }
            ?.absolutePath

        /** Looks tesseract up on the process's `PATH` once and logs what it found (one line). */
        fun detect(path: String? = System.getenv("PATH")): Ocr {
            val binary = resolve(path)
            if (binary == null) {
                log.info("ocr: tesseract not found on PATH; reading text in images is off (apt install tesseract-ocr)")
            } else {
                log.info("ocr: using {}", binary)
            }
            return Ocr(binary)
        }

        /** Text as the analysis wants it: no control characters (tesseract ends a page with a form feed), no blank edges. */
        internal fun clean(raw: String): String {
            val sb = StringBuilder(raw.length)
            for (c in raw) {
                when {
                    c == '\r' -> {}
                    c == '\n' || c == '\t' -> sb.append(c)
                    Character.isISOControl(c) -> {}
                    else -> sb.append(c)
                }
            }
            // A cut surrogate pair would be an invalid character.
            if (sb.isNotEmpty() && Character.isHighSurrogate(sb.last())) sb.setLength(sb.length - 1)
            return sb.toString().trim()
        }
    }
}

private class ProblemException(val problem: OcrProblem) : Exception(problem.id)

/**
 * [bytes] as a grey-scale PNG for tesseract. The format is sniffed from the content (never the file name or announced type),
 * the dimensions are read from the header and refused above [OCR_MAX_DIM] before any pixel is decoded, and only the first
 * frame of an animation is used. Transparency is flattened onto white.
 */
internal fun prepare(bytes: ByteArray): ByteArray = try {
    prepareChecked(bytes)
} catch (e: OutOfMemoryError) {
    throw ProblemException(OcrProblem.DIMENSIONS_TOO_LARGE)
}

private fun prepareChecked(bytes: ByteArray): ByteArray {
    if (bytes.size > OCR_MAX_BYTES) throw ProblemException(OcrProblem.FILE_TOO_LARGE)
    val format: ImageFormat = sniff(bytes) ?: throw ProblemException(OcrProblem.NOT_AN_IMAGE)
    ImageIO.setUseCache(false)
    val reader = try {
        readerFor(format, bytes, ignoreMetadata = true)
    } catch (e: Exception) {
        throw ProblemException(OcrProblem.UNREADABLE)
    }
    try {
        val (w, h) = try {
            reader.getWidth(0) to reader.getHeight(0)
        } catch (e: Exception) {
            throw ProblemException(OcrProblem.UNREADABLE)
        }
        if (w <= 0 || h <= 0) throw ProblemException(OcrProblem.UNREADABLE)
        if (w > OCR_MAX_DIM || h > OCR_MAX_DIM) throw ProblemException(OcrProblem.DIMENSIONS_TOO_LARGE)
        val source = try {
            reader.read(0)
        } catch (e: Exception) {
            throw ProblemException(OcrProblem.UNREADABLE)
        }
        val grey = BufferedImage(source.width, source.height, BufferedImage.TYPE_BYTE_GRAY)
        val g = grey.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, grey.width, grey.height)
            g.drawImage(source, 0, 0, null)
        } finally {
            g.dispose()
        }
        val out = java.io.ByteArrayOutputStream()
        if (!ImageIO.write(grey, "png", out)) throw ProblemException(OcrProblem.UNREADABLE)
        return out.toByteArray()
    } finally {
        reader.dispose()
        (reader.input as? AutoCloseable)?.close()
    }
}

/** The text of the images of a message, for the analysis. Never printed with its text. */
class ImageTexts(
    /** The recognised text of all images, joined, at most [MAX_IMAGE_TEXT_CHARS] characters. */
    val text: String,
    /** How many images were read (or tried). */
    val tried: Int,
    /** What went wrong, once per kind. */
    val problems: Set<OcrProblem>,
) {
    override fun toString(): String = "ImageTexts(${text.length} chars, tried=$tried, problems=$problems)"

    companion object {
        val NONE = ImageTexts("", 0, emptySet())
    }
}

/** Most characters of image text one analysis takes in total (the scanner is not run on more than a long message). */
const val MAX_IMAGE_TEXT_CHARS: Int = 4000

/** Most images read per analysis. */
val MAX_OCR_IMAGES: Int get() = BOT_TUNING["ocr.max_images"].toInt()

/**
 * Downloads images with [download] (Discord's CDN only, size-capped, with a timeout: the `/gif` downloader) and reads them
 * with [ocr]. [download] throws [RefusalException] on a refusal.
 */
class ImageTextReader(private val ocr: Ocr, private val download: suspend (String) -> ByteArray) {
    val available: Boolean get() = ocr.available

    /** Reads at most [MAX_OCR_IMAGES] of [urls], one after the other. */
    suspend fun read(urls: List<String>): ImageTexts {
        if (urls.isEmpty()) return ImageTexts.NONE
        if (!ocr.available) return ImageTexts("", 0, setOf(OcrProblem.UNAVAILABLE))
        val text = StringBuilder()
        val problems = linkedSetOf<OcrProblem>()
        val chosen = urls.take(MAX_OCR_IMAGES)
        for (url in chosen) {
            // Download only while holding the slot: waiting requests keep nothing in memory and block no thread.
            val r = ocr.inSlot<OcrResult>(OcrResult.Problem(OcrProblem.BUSY)) {
                val bytes = try {
                    download(url)
                } catch (e: RefusalException) {
                    return@inSlot OcrResult.Problem(if (e.refusal.key == "gif-err-too-large") OcrProblem.FILE_TOO_LARGE else OcrProblem.DOWNLOAD)
                }
                ocr.readHeld(bytes)
            }
            when (r) {
                is OcrResult.Problem -> problems += r.problem
                is OcrResult.Text -> if (r.text.isNotEmpty()) {
                    if (text.isNotEmpty()) text.append('\n')
                    text.append(r.text)
                }
            }
        }
        val joined = text.toString().let {
            if (it.length <= MAX_IMAGE_TEXT_CHARS) it
            else it.take(MAX_IMAGE_TEXT_CHARS).dropLastWhile { c -> Character.isHighSurrogate(c) }.trimEnd()
        }
        return ImageTexts(joined, chosen.size, problems)
    }
}
