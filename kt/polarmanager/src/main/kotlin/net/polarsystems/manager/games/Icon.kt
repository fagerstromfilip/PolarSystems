package net.polarsystems.manager.games

import java.awt.Image
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.imageio.ImageIO

// Server icons (0.8.0). The picture comes from a file on the CLI or from Discord (via the bot) and is hostile until proven
// otherwise: magic bytes, a size cap and the pixel size read from the HEADER come first, only then is it decoded (java.awt,
// headless), cut to a centred square, scaled to the 64x64 Minecraft wants and re-encoded as PNG. The root helper only ever
// receives that small PNG and checks it once more.

const val MAX_ICON_BYTES = 2 * 1024 * 1024
private const val MAX_SIDE = 4096
private const val MAX_PIXELS = 8_000_000L
const val ICON_SIDE = 64

private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a)

private fun be32(b: ByteArray, at: Int) = ((b[at].toLong() and 255) shl 24) or ((b[at + 1].toLong() and 255) shl 16) or ((b[at + 2].toLong() and 255) shl 8) or (b[at + 3].toLong() and 255)
private fun be16(b: ByteArray, at: Int) = ((b[at].toInt() and 255) shl 8) or (b[at + 1].toInt() and 255)

/** (width, height) from the file header without decoding anything, or null when it is neither a PNG nor a JPEG with a readable header. */
internal fun imageSize(b: ByteArray): Pair<Long, Long>? {
    if (b.size >= 24 && b.copyOfRange(0, 8).contentEquals(PNG_MAGIC)) {
        // The first chunk must be IHDR (length 13).
        if (be32(b, 8) != 13L || String(b, 12, 4, Charsets.ISO_8859_1) != "IHDR") return null
        return be32(b, 16) to be32(b, 20)
    }
    if (b.size >= 4 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()) {
        var i = 2
        while (i + 4 <= b.size) {
            if (b[i] != 0xFF.toByte()) return null
            val m = b[i + 1].toInt() and 255
            if (m == 0xFF) { i++; continue }   // fill byte
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { i += 2; continue }   // markers without a length
            val len = be16(b, i + 2)
            if (len < 2) return null
            // SOF0..SOF15 except DHT (C4), JPG (C8) and DAC (CC): height, width at +5, +7.
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                return if (i + 9 <= b.size) be16(b, i + 7).toLong() to be16(b, i + 5).toLong() else null
            }
            i += 2 + len
        }
    }
    return null
}

/** A valid PNG/JPEG of any size within the caps -> a 64x64 PNG; anything else -> [CreateRefused] with a message for the user. */
fun normalizeIcon(bytes: ByteArray): ByteArray {
    if (bytes.isEmpty()) throw CreateRefused("the icon is empty")
    if (bytes.size > MAX_ICON_BYTES) throw CreateRefused("the icon is larger than ${MAX_ICON_BYTES / 1024 / 1024} MB")
    val (w, h) = imageSize(bytes) ?: throw CreateRefused("the icon must be a PNG or JPEG picture")
    if (w < 1 || h < 1 || w > MAX_SIDE || h > MAX_SIDE || w * h > MAX_PIXELS) throw CreateRefused("the icon is too large in pixels (at most $MAX_SIDE x $MAX_SIDE)")
    System.setProperty("java.awt.headless", "true")
    val src = try {
        ImageIO.setUseCache(false)
        ImageIO.read(ByteArrayInputStream(bytes))
    } catch (_: Exception) {
        null
    } ?: throw CreateRefused("the icon could not be read (damaged or unsupported picture)")
    val side = minOf(src.width, src.height)
    val square = src.getSubimage((src.width - side) / 2, (src.height - side) / 2, side, side)
    val out = BufferedImage(ICON_SIDE, ICON_SIDE, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    try {
        g.drawImage(square.getScaledInstance(ICON_SIDE, ICON_SIDE, Image.SCALE_AREA_AVERAGING), 0, 0, null)
    } finally {
        g.dispose()
    }
    return ByteArrayOutputStream().also { ImageIO.write(out, "png", it) }.toByteArray()
}

/** The first 16 hex characters of the SHA-256 of the (already normalised) PNG: what `server_status.iconHash` carries. */
fun iconHash(png: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(png).joinToString("") { "%02x".format(it) }.take(16)
