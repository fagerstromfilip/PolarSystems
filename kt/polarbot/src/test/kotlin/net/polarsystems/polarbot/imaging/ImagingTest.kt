package net.polarsystems.polarbot.imaging

import net.polarsystems.i18n.Translator
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ImagingTest {
    private fun inMs(ms: Long) = System.nanoTime() + ms * 1_000_000

    private fun png(w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, (0xff shl 24) or ((x % 256) shl 16) or ((y % 256) shl 8) or 90)
        return write(img, "png")
    }

    private fun write(img: BufferedImage, format: String): ByteArray =
        ByteArrayOutputStream().also { check(ImageIO.write(img, format, it)) }.toByteArray()

    private fun solid(w: Int, h: Int, rgb: Int) = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { img ->
        for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, rgb)
    }

    private fun animatedGif(frames: Int, w: Int, h: Int): ByteArray =
        encodeGif(frames, { 50 }, { solid(w, h, (it * 40 % 256) shl 16) })

    private fun makeGifT(input: ByteArray, caption: String? = null) = makeGif(input, caption, inMs(60_000))

    private fun decoded(gif: Gif): List<BufferedImage> {
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        reader.setInput(ImageIO.createImageInputStream(ByteArrayInputStream(gif.bytes)))
        return List(reader.getNumImages(true)) { reader.read(it) }
    }

    private fun rgb(img: BufferedImage, x: Int, y: Int) = img.getRGB(x, y) and 0xffffff

    @Test
    fun stillImageBecomesAOneFrameGif() {
        val gif = makeGifT(png(300, 200))
        assertEquals("GIF89a", String(gif.bytes, 0, 6, Charsets.ISO_8859_1))
        assertEquals(Triple(300, 200, 1), Triple(gif.width, gif.height, gif.frames))
        assertEquals(1, decoded(gif).size)
    }

    @Test
    fun largeImagesAreScaledDownNeverUp() {
        val gif = makeGifT(png(2000, 1000))
        assertEquals(512 to 256, gif.width to gif.height)
        val small = makeGifT(png(40, 30))
        assertEquals(40 to 30, small.width to small.height)
    }

    @Test
    fun captionAddsAWhiteBarWithBlackTextOnTop() {
        val gif = makeGifT(png(400, 200), "when the code compiles first try")
        assertEquals(400, gif.width)
        assertTrue(gif.height > 200, "${gif.height}")
        val frame = decoded(gif)[0]
        val barH = gif.height - 200
        assertTrue(frame.getRGB(0, 0) and 0xf0f0f0 == 0xf0f0f0, "bar corner is white (palette rounding allowed)")
        var dark = 0
        for (y in 0 until barH) for (x in 0 until 400) if ((frame.getRGB(x, y) shr 16 and 0xff) < 80) dark++
        assertTrue(dark > 100, "$dark")
    }

    @Test
    fun animationsKeepTheirFramesAndGetTheCaptionOnEach() {
        val gif = makeGifT(animatedGif(5, 120, 80), "hi")
        assertEquals(5, gif.frames)
        val frames = decoded(gif)
        assertEquals(5, frames.size)
        for (f in frames) assertEquals(gif.width to gif.height, f.width to f.height)
        assertTrue(delays(gif.bytes).all { it >= 50 }, "${delays(gif.bytes)}")
        // Loops forever.
        assertTrue(String(gif.bytes, Charsets.ISO_8859_1).contains("NETSCAPE2.0"))
    }

    @Test
    fun longAnimationsAreCut() {
        val gif = makeGifT(animatedGif(MAX_FRAMES + 20, 16, 16))
        assertEquals(MAX_FRAMES, gif.frames)
    }

    @Test
    fun theDeadlineAndPixelBudgetStopTheWork() {
        val input = animatedGif(10, 64, 64)
        assertFailsWith<ImagingException.TimedOut> { makeGif(input, null, System.nanoTime()) }
        val budget = Budget(inMs(60_000), 64L * 64 * 3)
        val frames = decodeFrames(input, ImageFormat.GIF, 512, budget)
        assertEquals(3, frames.size)
        assertEquals(0L, budget.pixels)
    }

    @Test
    fun badInputIsRefused() {
        assertFailsWith<ImagingException.Unsupported> { makeGifT("hello".toByteArray()) }
        val broken = png(50, 50).copyOf(60)
        assertFailsWith<ImagingException> { makeGifT(broken) }
        assertFailsWith<ImagingException.TooLarge> { makeGifT(png(MAX_INPUT_DIM + 1, 2)) }
    }

    @Test
    fun anOutputAboveTheUploadCapIsEncodedAgainSmaller() {
        val rnd = java.util.Random(7)
        val input = encodeGif(MAX_FRAMES, { 40 }, {
            BufferedImage(400, 400, BufferedImage.TYPE_INT_RGB).also { img ->
                for (y in 0 until 400) for (x in 0 until 400) img.setRGB(x, y, rnd.nextInt(0x1000000))
            }
        })
        val gif = makeGifT(input)
        assertTrue(gif.bytes.size <= MAX_OUTPUT_BYTES, "${gif.bytes.size}")
        assertTrue(gif.width < 400, "${gif.width}")
        assertEquals(MAX_FRAMES, gif.frames)
    }

    @Test
    fun otherFormatsAreUnsupported() {
        assertFailsWith<ImagingException.Unsupported> { makeGifT(write(solid(10, 10, 0), "bmp")) }
    }

    @Test
    fun aHugeDeclaredSizeIsRefusedFromTheHeaderAlone() {
        // PNG signature plus an IHDR claiming 50000 x 50000; nothing else. Must not allocate.
        val ihdr = ByteBuffer.allocate(13).putInt(50000).putInt(50000).put(8).put(6).put(0).put(0).put(0).array()
        val type = "IHDR".toByteArray()
        val crc = CRC32().also { it.update(type); it.update(ihdr) }.value.toInt()
        val bytes = ByteBuffer.allocate(8 + 4 + 4 + 13 + 4)
            .put(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            .putInt(13).put(type).put(ihdr).putInt(crc).array()
        assertFailsWith<ImagingException.TooLarge> { makeGifT(bytes) }
    }

    @Test
    fun jpegIsRead() {
        val gif = makeGifT(write(solid(64, 48, 0x336699), "jpg"))
        assertEquals(64 to 48, gif.width to gif.height)
    }

    @Test
    fun webpStillAndAnimatedAreRead() {
        val still = makeGifT(resource("still.webp"))
        assertEquals(Triple(60, 40, 1), Triple(still.width, still.height, still.frames))
        val anim = makeGifT(resource("anim.webp"))
        assertEquals(3, anim.frames)
        assertEquals(listOf(100, 200, 300), delays(anim.bytes))
        val frames = decoded(anim)
        assertTrue((frames[0].getRGB(30, 20) shr 16 and 0xff) > 200)
        assertTrue((frames[1].getRGB(30, 20) shr 8 and 0xff) > 200)
        assertTrue((frames[2].getRGB(30, 20) and 0xff) > 200)
    }

    @Test
    fun gifSubFramesAreCompositedOnTheCanvas() {
        // 20x20 canvas: red; then a 4x4 blue patch at (5,5) kept; then a green 4x4 patch at (10,10) whose
        // predecessor (the blue patch) was restored to the background before it.
        val red = solid(20, 20, 0xff0000)
        val blue = solid(4, 4, 0x0000ff)
        val green = solid(4, 4, 0x00ff00)
        val input = rawGif(
            listOf(
                Part(red, 0, 0, "doNotDispose"),
                Part(blue, 5, 5, "restoreToBackgroundColor"),
                Part(green, 10, 10, "doNotDispose"),
            ),
        )
        val frames = decodeFrames(input, ImageFormat.GIF, 512, Budget(inMs(60_000), Long.MAX_VALUE))
        assertEquals(3, frames.size)
        assertEquals(0xff0000, rgb(frames[1].image, 0, 0))
        assertEquals(0x0000ff, rgb(frames[1].image, 6, 6))
        // After "restore to background" the blue patch is transparent again, the green one sits on the red rest.
        assertEquals(0x00ff00, rgb(frames[2].image, 11, 11))
        assertEquals(0xffffff, rgb(frames[2].image, 6, 6)) // transparent, flattened onto white
        assertEquals(0xff0000, rgb(frames[2].image, 0, 0))
    }

    private fun open(name: String) = decodeFrames(resource(name), if (name.endsWith("png")) ImageFormat.PNG else ImageFormat.WEBP, 512, Budget(inMs(60_000), Long.MAX_VALUE))

    @Test
    fun webpSubRectangleFramesAreCompositedOnTheCanvas() {
        val frames = open("patch.webp")
        assertEquals(3, frames.size)
        for (f in frames) assertEquals(60 to 40, f.image.width to f.image.height)
        assertEquals(0xff0000, rgb(frames[0].image, 0, 0))
        assertEquals(0x0000ff, rgb(frames[1].image, 22, 12))
        assertEquals(0xff0000, rgb(frames[1].image, 0, 0), "unchanged area persists")
        assertEquals(0xff0000, rgb(frames[1].image, 41, 21))
        assertEquals(0x0000ff, rgb(frames[2].image, 22, 12))
        assertEquals(0x00ff00, rgb(frames[2].image, 42, 22))
        assertEquals(0xff0000, rgb(frames[2].image, 59, 39))
        assertEquals(listOf(100, 200, 300), frames.map { it.delayMs })
        val gif = makeGifT(resource("patch.webp"))
        assertEquals(Triple(60, 40, 3), Triple(gif.width, gif.height, gif.frames))
    }

    @Test
    fun aBigWebpStillIsDecodedSubsampledAndScaled() {
        val gif = makeGifT(resource("big.webp"))
        assertEquals(512 to 341, gif.width to gif.height)
        val big = makeGifT(png(4000, 2500))
        assertEquals(512 to 320, big.width to big.height)
    }

    @Test
    fun apngIsAnimatedWithItsSubFramesComposited() {
        val frames = open("anim.png")
        assertEquals(3, frames.size)
        for (f in frames) assertEquals(30 to 20, f.image.width to f.image.height)
        assertEquals(listOf(100, 200, 300), frames.map { it.delayMs })
        assertEquals(0xff0000, rgb(frames[0].image, 7, 7))
        assertEquals(0x0000ff, rgb(frames[1].image, 7, 7))
        assertEquals(0xff0000, rgb(frames[1].image, 0, 0))
        assertEquals(0x0000ff, rgb(frames[2].image, 7, 7))
        assertEquals(0x00ff00, rgb(frames[2].image, 17, 12))
        val gif = makeGifT(resource("anim.png"))
        assertEquals(Triple(30, 20, 3), Triple(gif.width, gif.height, gif.frames))
        assertEquals(listOf(100, 200, 300), delays(gif.bytes))
    }

    @Test
    fun aTruncatedApngIsRefused() {
        val bytes = resource("anim.png")
        assertFailsWith<ImagingException> { makeGifT(bytes.copyOf(bytes.size - 60)) }
    }

    @Test
    fun aTinyGifScreenDoesNotHideBigSubFrames() {
        val raw = rawGif(List(3) { Part(solid(100, 100, 0xff0000), 0, 0, "none") })
        // Logical screen 1 x 1 (little-endian words at offset 6 and 8).
        raw[6] = 1; raw[7] = 0; raw[8] = 1; raw[9] = 0
        val budget = Budget(inMs(60_000), 100L * 100 * 2)
        val frames = decodeFrames(raw, ImageFormat.GIF, 512, budget)
        assertEquals(2, frames.size)
        assertEquals(0L, budget.pixels)
    }

    @Test
    fun aShortAnmfChunkRefusesTheWebp() {
        val riff = ByteArrayOutputStream()
        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray())
        body.write("ANMF".toByteArray()); body.write(byteArrayOf(4, 0, 0, 0)); body.write(ByteArray(4))
        riff.write("RIFF".toByteArray()); riff.write(ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(body.size()).array()); riff.write(body.toByteArray())
        assertFailsWith<ImagingException.Decode> { webpInfo(riff.toByteArray()) }
        assertFailsWith<ImagingException.Decode> { makeGifT(riff.toByteArray()) }
    }

    @Test
    fun wrappingFitsTheWidthAndCapsLines() {
        val lines = wrap("one two three four five six seven", 150f, 30f)
        assertTrue(lines.size > 1)
        for (l in lines) assertTrue(textWidth(l, 30f) <= 150f, l)
        val long = wrap("word ".repeat(100), 150f, 30f)
        assertEquals(MAX_CAPTION_LINES, long.size)
        assertTrue(long.last().endsWith("…"))
        val unbroken = wrap("x".repeat(80), 150f, 30f)
        assertTrue(unbroken.size > 1)
        // Emoji the font lacks are dropped instead of drawn as boxes.
        assertEquals(listOf("ok"), wrap("ok 🙂", 500f, 30f))
    }

    @Test
    fun captionsAreCleaned() {
        assertEquals("a b", cleanCaption("  a\n\tb  "))
        assertEquals("hi :pog: :x_y:", cleanCaption("hi <:pog:123> <a:x_y:9>"))
        assertEquals("<not emoji> <@123>", cleanCaption("<not emoji> <@123>"))
        assertEquals(MAX_CAPTION_CHARS, cleanCaption("x".repeat(500)).length)
        assertEquals("ab", cleanCaption("a\u0007b"))
    }

    @Test
    fun everyErrorHasAMessage() {
        val tr = Translator()
        for (e in listOf(ImagingException.Unsupported(), ImagingException.TooLarge(), ImagingException.Decode(), ImagingException.Encode(), ImagingException.OutputTooLarge(), ImagingException.TimedOut())) {
            assertTrue(tr.has(e.i18nKey), e.i18nKey)
        }
        assertEquals("gif-err-encode", ImagingException.TimedOut().i18nKey)
        assertEquals("gif-err-unsupported", ImagingException.Unsupported().i18nKey)
    }

    @Test
    fun sampleGifForComparison() {
        val out = System.getProperty("polar.sample.out") ?: System.getenv("POLAR_SAMPLE_OUT") ?: return
        val src = File("/usr/share/pixmaps/fedora-logo.png").takeIf { it.exists() } ?: return
        val gif = makeGifT(src.readBytes(), "when PolarBot finally makes GIFs and you have nothing to caption")
        File(out).writeBytes(gif.bytes)
    }

    // ---- helpers ----

    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/imaging/$name")).use { it.readBytes() }

    private fun delays(bytes: ByteArray): List<Int> {
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        reader.setInput(ImageIO.createImageInputStream(ByteArrayInputStream(bytes)))
        return List(reader.getNumImages(true)) { i ->
            val root = reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0")
            val gce = (root as IIOMetadataNode).getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode
            gce.getAttribute("delayTime").toInt() * 10
        }
    }

    private class Part(val image: BufferedImage, val left: Int, val top: Int, val disposal: String)

    /** A GIF of raw sub-frames, exactly as given (no compositing), on a canvas the size of the first part. */
    private fun rawGif(parts: List<Part>): ByteArray {
        val bytes = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        MemoryCacheImageOutputStream(bytes).use { out ->
            writer.output = out
            writer.prepareWriteSequence(null)
            for (p in parts) {
                val indexed = BufferedImage(p.image.width, p.image.height, BufferedImage.TYPE_BYTE_INDEXED).also {
                    it.createGraphics().apply { drawImage(p.image, 0, 0, null); dispose() }
                }
                val meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(indexed), null)
                val tree = meta.getAsTree("javax_imageio_gif_image_1.0") as IIOMetadataNode
                (tree.getElementsByTagName("ImageDescriptor").item(0) as IIOMetadataNode).apply {
                    setAttribute("imageLeftPosition", p.left.toString())
                    setAttribute("imageTopPosition", p.top.toString())
                }
                (tree.getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode).apply {
                    setAttribute("disposalMethod", p.disposal)
                    setAttribute("delayTime", "5")
                }
                meta.setFromTree("javax_imageio_gif_image_1.0", tree)
                writer.writeToSequence(IIOImage(indexed, null, meta), null)
            }
            writer.endWriteSequence()
        }
        writer.dispose()
        // The logical screen defaults to the first image's size, which is the canvas here.
        return bytes.toByteArray()
    }
}
