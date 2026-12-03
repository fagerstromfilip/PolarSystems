package net.polarsystems.manager

import net.polarsystems.manager.games.CreateRefused
import net.polarsystems.manager.games.iconHash
import net.polarsystems.manager.games.normalizeIcon
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A [w]x[h] picture in [format] (png or jpg): blue edges, a red middle square of the shorter side. */
fun testPicture(w: Int, h: Int, format: String = "png"): ByteArray {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.color = Color.BLUE; g.fillRect(0, 0, w, h)
    g.color = Color.RED; val s = minOf(w, h); g.fillRect((w - s) / 2, (h - s) / 2, s, s)
    g.dispose()
    return ByteArrayOutputStream().also { ImageIO.write(img, format, it) }.toByteArray()
}

class IconTest {
    private fun refused(b: ByteArray) = assertFailsWith<CreateRefused> { normalizeIcon(b) }.message!!

    @Test
    fun anyPngOrJpegBecomesACentredSquare64x64Png() {
        for ((w, h, f) in listOf(Triple(200, 100, "png"), Triple(100, 300, "png"), Triple(64, 64, "png"), Triple(17, 5, "png"), Triple(300, 200, "jpg"))) {
            val out = normalizeIcon(testPicture(w, h, f))
            val img = ImageIO.read(ByteArrayInputStream(out))
            assertEquals(64 to 64, img.width to img.height, "$w x $h $f")
            assertEquals(listOf(137, 80, 78, 71), out.take(4).map { it.toInt() and 255 })
            assertTrue(out.size < 64 * 1024)
            // the centre crop keeps the red middle square: even the corners are red (a JPEG is only roughly red)
            for ((x, y) in listOf(2 to 2, 61 to 61, 32 to 32)) {
                val c = Color(img.getRGB(x, y))
                assertTrue(c.red > 200 && c.blue < 60, "$w x $h $f at $x,$y is $c")
            }
        }
    }

    @Test
    fun theHashIsAStableSixteenHexPrefix() {
        val a = normalizeIcon(testPicture(80, 80))
        assertEquals(iconHash(a), iconHash(normalizeIcon(testPicture(80, 80))))
        assertTrue(iconHash(a).matches(Regex("[0-9a-f]{16}")))
    }

    private fun pngHeader(w: Int, h: Int): ByteArray {
        val b = ByteBuffer.allocate(33)
        b.put(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)).putInt(13).put("IHDR".toByteArray()).putInt(w).putInt(h).put(byteArrayOf(8, 2, 0, 0, 0)).putInt(0)
        return b.array()
    }

    @Test
    fun hostilePicturesAreRefusedBeforeAnythingIsDecoded() {
        assertTrue("empty" in refused(ByteArray(0)))
        assertTrue("PNG or JPEG" in refused("GIF89a not a picture".toByteArray()))
        assertTrue("PNG or JPEG" in refused("<svg xmlns='http://www.w3.org/2000/svg'/>".toByteArray()))
        assertTrue("PNG or JPEG" in refused(ByteArray(100)))
        assertTrue("larger than 2 MB" in refused(testPicture(64, 64) + ByteArray(2 * 1024 * 1024)))
        // a tiny file whose header claims a gigantic picture (a decompression bomb): refused from the header alone
        assertTrue("too large" in refused(pngHeader(100_000, 100_000)))
        assertTrue("too large" in refused(pngHeader(4097, 10)))
        assertTrue("too large" in refused(pngHeader(4096, 4096)), "pixel count cap")
        assertTrue("too large" in refused(pngHeader(0, 10)))
        // a valid header but no image data / a cut-off file / garbage inside
        assertTrue("could not be read" in refused(pngHeader(10, 10)))
        val full = testPicture(100, 100)
        assertTrue("could not be read" in refused(full.copyOf(full.size / 2)))
        assertTrue("could not be read" in refused(full.copyOf().also { for (i in 40 until it.size - 20) it[i] = (it[i] + 1).toByte() }))
        val jpg = testPicture(100, 100, "jpg")
        assertTrue("could not be read" in refused(jpg.copyOf(jpg.size / 2)))
        // a JPEG header with a huge size
        val big = jpg.copyOf()
        var i = 2
        while (!(big[i] == 0xFF.toByte() && big[i + 1] == 0xC0.toByte())) i += 2 + (((big[i + 2].toInt() and 255) shl 8) or (big[i + 3].toInt() and 255))
        big[i + 5] = 0x7f; big[i + 6] = 0xff.toByte(); big[i + 7] = 0x7f; big[i + 8] = 0xff.toByte()
        assertTrue("too large" in refused(big))
        // a PNG whose first chunk is not IHDR
        assertTrue("PNG or JPEG" in refused(pngHeader(10, 10).also { it[12] = 'X'.code.toByte() }))
    }
}
