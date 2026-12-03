package net.polarsystems.polarbot.game

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.polarsystems.polarbot.moderation.ModException
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.imageio.ImageIO

/**
 * Server icons: what an Admin uploads is checked before it is decoded (Discord's CDN only, type, size, header dimensions), then
 * cropped to a square, scaled to 64x64 and re-encoded as PNG, so the manager only ever gets a small, clean PNG (the frame limit is 64 KiB).
 */
object IconImage {
    const val MAX_DOWNLOAD = 2 * 1024 * 1024
    const val MAX_SIDE = 4096
    const val MAX_PIXELS = 8_000_000L
    const val SIZE = 64
    const val MAX_PNG = 40_000
    private val decodes = kotlinx.coroutines.sync.Semaphore(2)
    private val HOSTS = setOf("cdn.discordapp.com", "media.discordapp.net")
    private val TYPES = setOf("image/png", "image/jpeg")

    init { System.setProperty("java.awt.headless", "true") }

    /** Only https URLs of Discord's attachment CDN, without credentials or a port. */
    fun allowedUrl(url: String): Boolean = try {
        val u = URI(url)
        u.scheme == "https" && u.host?.lowercase() in HOSTS && u.userInfo == null && u.port == -1
    } catch (e: Exception) { false }

    /** The type Discord reports (`image/png; charset=...` is cut at the `;`); `null` is refused like any other. */
    private fun typeOk(contentType: String?) = contentType?.substringBefore(';')?.trim()?.lowercase() in TYPES

    /** Downloads an attachment: checks URL, announced type and size first, never follows a redirect, and stops reading at the cap. */
    suspend fun download(url: String, contentType: String?, size: Int): ByteArray {
        if (!allowedUrl(url) || !typeOk(contentType)) throw ModException("err-game-icon-bad")
        if (size > MAX_DOWNLOAD) throw ModException("err-game-icon-big")
        return withContext(Dispatchers.IO) {
            val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(10)).build()
            val res = try {
                client.send(HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: java.io.IOException) { throw ModException("err-game-icon-fetch") }
            res.body().use { body ->
                if (res.statusCode() != 200 || !typeOk(res.headers().firstValue("content-type").orElse(null))) throw ModException("err-game-icon-bad")
                val bytes = body.readNBytes(MAX_DOWNLOAD + 1)
                if (bytes.size > MAX_DOWNLOAD) throw ModException("err-game-icon-big")
                bytes
            }
        }
    }

    /** [process] off the caller's thread, at most two at a time (a decoded image can take 100 MB+). */
    suspend fun decode(raw: ByteArray): ByteArray = decodes.withPermit { withContext(Dispatchers.Default) { process(raw) } }

    /** [raw] (PNG or JPEG, at most 4096x4096 and 8M pixels) as a 64x64 PNG of at most 40 KB. Anything else is refused with a [ModException]. */
    fun process(raw: ByteArray): ByteArray {
        if (raw.size > MAX_DOWNLOAD) throw ModException("err-game-icon-big")
        if (!isPng(raw) && !isJpeg(raw)) throw ModException("err-game-icon-bad")
        val src = try {
            ImageIO.createImageInputStream(ByteArrayInputStream(raw)).use { iis ->
                val reader = ImageIO.getImageReaders(iis).asSequence().firstOrNull { it.formatName.lowercase() in setOf("png", "jpeg") } ?: throw ModException("err-game-icon-bad")
                try {
                    reader.setInput(iis, true, true)
                    // The header says how big it is before anything is decoded: a small file can still be a huge image.
                    if (reader.getWidth(0) !in 1..MAX_SIDE || reader.getHeight(0) !in 1..MAX_SIDE) throw ModException("err-game-icon-big")
                    if (reader.getWidth(0).toLong() * reader.getHeight(0) > MAX_PIXELS) throw ModException("err-game-icon-big")
                    reader.read(0)
                } finally { reader.dispose() }
            }
        } catch (e: ModException) { throw e } catch (e: Exception) { throw ModException("err-game-icon-bad") }
        val side = minOf(src.width, src.height)
        val square = src.getSubimage((src.width - side) / 2, (src.height - side) / 2, side, side)
        val out = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB)
        out.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            drawImage(square.getScaledInstance(SIZE, SIZE, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null)
            dispose()
        }
        val png = ByteArrayOutputStream().also { ImageIO.write(out, "png", it) }.toByteArray()
        if (png.size > MAX_PNG) throw ModException("err-game-icon-big")
        return png
    }

    private fun isPng(b: ByteArray) = b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()
    private fun isJpeg(b: ByteArray) = b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()
}
