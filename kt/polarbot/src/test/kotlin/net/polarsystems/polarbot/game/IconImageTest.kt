package net.polarsystems.polarbot.game

import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.commands.RELEASE_CHANNELS
import net.polarsystems.polarbot.commands.pendingAction
import net.polarsystems.polarbot.commands.serverRequiredLevel
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal fun testImage(w: Int, h: Int, format: String, noise: Boolean = false): ByteArray {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val r = Random(1)
    for (x in 0 until w) for (y in 0 until h) img.setRGB(x, y, if (noise) r.nextInt() and 0xFFFFFF else if (x < w / 2) 0xFF0000 else 0x0000FF)
    return ByteArrayOutputStream().also { ImageIO.write(img, format, it) }.toByteArray()
}

class IconImageTest {
    private fun key(f: () -> Unit) = assertFailsWith<ModException> { f() }.key

    @Test
    fun pngAndJpegBecomeASmallSquare64PngCenterCropped() {
        for (fmt in listOf("png", "jpg")) {
            val out = IconImage.process(testImage(300, 100, fmt))
            val img = ImageIO.read(ByteArrayInputStream(out))
            assertEquals(64, img.width); assertEquals(64, img.height)
            assertTrue(out.size < IconImage.MAX_PNG)
            assertEquals(0x89, out[0].toInt() and 0xFF)
            // the centre of 300x100 is x 100..200: left half red, right half blue
            assertTrue((img.getRGB(5, 32) shr 16 and 0xFF) > 200 && (img.getRGB(58, 32) and 0xFF) > 200)
        }
    }

    @Test
    fun badInputIsRefused() {
        assertEquals("err-game-icon-bad", key { IconImage.process(ByteArray(0)) })
        assertEquals("err-game-icon-bad", key { IconImage.process("GIF89a not an image".toByteArray()) })
        assertEquals("err-game-icon-bad", key { IconImage.process(testImage(10, 10, "png").copyOf(40)) }, "truncated PNG")
        assertEquals("err-game-icon-bad", key { IconImage.process(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)) })
        assertEquals("err-game-icon-bad", key { IconImage.process(testImage(10, 10, "bmp")) })
        assertEquals("err-game-icon-big", key { IconImage.process(ByteArray(IconImage.MAX_DOWNLOAD + 1) { 0x89.toByte() }) })
    }

    @Test
    fun hugeDimensionsAreRefusedFromTheHeaderBeforeDecoding() {
        // 5000x5000 of one colour compresses to a few KB: small file, huge image
        assertEquals("err-game-icon-big", key { IconImage.process(testImage(5000, 5000, "png")) })
    }

    @Test
    fun morePixelsThanTheManagerAllowsAreRefusedEvenWithinTheSideLimit() {
        assertEquals("err-game-icon-big", key { IconImage.process(testImage(4000, 3000, "png")) }) // 12M px
    }

    @Test
    fun confirmTokensAreCappedPerGuildByEvictingTheOldestNeverEverything() {
        val a = pendingAction(900, 1, { _, _, _, _ -> "a" }, now = 1)
        repeat(30) { pendingAction(900, 1, { _, _, _, _ -> "x" }, now = 2 + it.toLong()) }
        val other = pendingAction(901, 2, { _, _, _, _ -> "o" }, now = 50)
        repeat(30) { pendingAction(900, 1, { _, _, _, _ -> "x" }, now = 100 + it.toLong()) }
        val field = Class.forName("net.polarsystems.polarbot.commands.ServerCommandKt").getDeclaredField("pending").apply { isAccessible = true }
        val m = field.get(null) as Map<*, *>
        assertFalse(m.containsKey(a.substringAfterLast(':')), "the oldest of the spamming guild is gone")
        assertTrue(m.containsKey(other.substringAfterLast(':')), "another guild's button survives")
        assertEquals(20, m.values.count { v -> v!!.javaClass.getDeclaredField("guild").apply { isAccessible = true }.get(v) == 900L })
    }

    @Test
    fun onlyDiscordsCdnOverHttpsIsFetched() {
        assertTrue(IconImage.allowedUrl("https://cdn.discordapp.com/attachments/1/2/a.png?ex=1"))
        assertTrue(IconImage.allowedUrl("https://media.discordapp.net/attachments/1/2/a.png"))
        for (u in listOf("http://cdn.discordapp.com/a.png", "https://evil.example/a.png", "https://cdn.discordapp.com.evil.example/a.png", "https://user@cdn.discordapp.com/a.png",
            "https://cdn.discordapp.com:8443/a.png", "file:///etc/passwd", "https://127.0.0.1/a.png", "not a url")) assertFalse(IconImage.allowedUrl(u), u)
        runBlocking {
            assertEquals("err-game-icon-bad", key { runBlocking { IconImage.download("https://evil.example/a.png", "image/png", 10) } })
            assertEquals("err-game-icon-bad", key { runBlocking { IconImage.download("https://cdn.discordapp.com/a.gif", "image/gif", 10) } }, "type checked before any request")
            assertEquals("err-game-icon-bad", key { runBlocking { IconImage.download("https://cdn.discordapp.com/a.png", null, 10) } })
            assertEquals("err-game-icon-big", key { runBlocking { IconImage.download("https://cdn.discordapp.com/a.png", "image/png", IconImage.MAX_DOWNLOAD + 1) } })
        }
    }

    @Test
    fun chartIsANonTrivialPngWithAndWithoutTps() {
        val now = 10_000_000L
        val s = (0 until 40).map { Sample(now - (40 - it) * 60_000L, (it % 7).toLong(), 15.0 + it % 6) }
        for (samples in listOf(s, s.map { Sample(it.t, it.players, null) }, emptyList(), listOf(s.first()))) {
            val png = StatusChart.png(samples, now)
            val img = ImageIO.read(ByteArrayInputStream(png))
            assertEquals(StatusChart.W * StatusChart.SCALE, img.width)
            assertEquals(StatusChart.height(2) * StatusChart.SCALE, img.height)
        }
        assertTrue(StatusChart.png(s, now).size in 3000..150_000, "non-trivial but small")
        assertEquals(StatusChart.height(1) * StatusChart.SCALE, ImageIO.read(ByteArrayInputStream(StatusChart.png(s, now, withTps = false))).height)
    }

    @Test
    fun panelsHaveTheirOwnSpaceAndNeverOverlap() {
        val a = StatusChart.panelBounds(0); val b = StatusChart.panelBounds(1)
        assertTrue(a.last + StatusChart.GAP <= b.first, "the Players axis labels end before the TPS title starts")
        assertTrue(a.first >= StatusChart.PAD && b.last < StatusChart.height(2) - StatusChart.PAD + 1)
        assertEquals(StatusChart.TITLE_H + StatusChart.PLOT_H + StatusChart.AXIS_H, a.count())
    }

    @Test
    fun sharedChannelPicking() {
        val names = mapOf(1L to "Minecraft mc1", 2L to "Minecraft mc2", 3L to "Minecraft")
        assertEquals(3L to false, pickShared(listOf(1, 2, 3), "Minecraft") { names[it] }, "an already merged category wins")
        assertEquals(1L to true, pickShared(listOf(1, 2), "Minecraft") { names[it] }, "the first old one becomes the shared one")
        assertEquals(2L to true, pickShared(listOf(9, 2), "Minecraft") { names[it] }, "a deleted one is skipped")
        assertEquals(null to false, pickShared(listOf(9), "Minecraft") { names[it] })
    }

    @Test
    fun confirmButtonsAndLevels() {
        for (s in listOf("version", "channel", "icon", "create", "address")) assertEquals(Level.ADMIN, serverRequiredLevel(s))
        assertEquals(listOf("stable", "staging", "nightly", "rawhide"), RELEASE_CHANNELS)
        val id = pendingAction(7, 42, { _, _, _, _ -> "x" })
        assertTrue(id.startsWith("srvact:42:") && id.length <= 100)
    }
}

class StatusChartTest {
    private fun hasGreen(png: ByteArray): Boolean {
        val img = ImageIO.read(java.io.ByteArrayInputStream(png))
        return (0 until img.width).any { x -> (0 until img.height).any { y -> img.getRGB(x, y).let { c -> (c shr 8 and 0xFF) > (c shr 16 and 0xFF) + 40 && (c shr 8 and 0xFF) > (c and 0xFF) + 40 } } }
    }

    @Test
    fun theChartIsDarkLikeDiscordDarkMode() {
        val c = java.awt.Color(ImageIO.read(java.io.ByteArrayInputStream(StatusChart.png(emptyList(), 1_000_000L))).getRGB(2, 2))
        assertTrue(c.red < 0x40 && c.green < 0x40 && c.blue < 0x40, "background $c")
    }

    @Test
    fun theTpsPanelIsDrawnWhenSamplesHaveTpsAndOnlyThen() {
        val now = 10_000_000L
        val withTps = (0..5).map { Sample(now - (5 - it) * 60_000L, 2, 19.0 + it / 10.0) }
        assertTrue(hasGreen(StatusChart.png(withTps, now)))
        assertFalse(hasGreen(StatusChart.png(withTps.map { Sample(it.t, it.players, null) }, now)), "TPS panel is there but empty")
    }
}
