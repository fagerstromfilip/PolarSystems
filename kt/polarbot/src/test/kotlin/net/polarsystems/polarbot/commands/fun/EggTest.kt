package net.polarsystems.polarbot.commands.`fun`

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EggTest {
    @Test
    fun eggIsSmallAnimatedGif() {
        val bytes = Egg.gif
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertTrue(bytes.size < 4 * 1024 * 1024, "${bytes.size}")
        assertTrue(String(bytes, Charsets.ISO_8859_1).contains("NETSCAPE2.0"), "loops forever")
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            reader.setInput(input, false)
            val count = reader.getNumImages(true)
            assertTrue(count > 40, "$count frames")
            var white = false
            for (i in 0 until count) {
                val img = reader.read(i)
                assertEquals(320, img.width)
                assertEquals(320, img.height)
                if (!white) {
                    white = (0 until img.height).all { y ->
                        (0 until img.width).all { x ->
                            val p = img.getRGB(x, y)
                            ((p shr 16) and 255) > 240 && ((p shr 8) and 255) > 240 && (p and 255) > 240
                        }
                    }
                }
            }
            assertTrue(white, "the flashbang frame is all white")
        }
        System.getenv("POLAR_EGG_OUT")?.let { Files.write(Path.of(it), bytes) }
    }
}
