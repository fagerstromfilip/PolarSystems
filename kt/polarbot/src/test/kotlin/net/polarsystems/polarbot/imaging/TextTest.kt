package net.polarsystems.polarbot.imaging

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextTest {
    private fun canvas(): Pair<BufferedImage, java.awt.Graphics2D> {
        val img = BufferedImage(200, 60, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color.BLACK
        g.fillRect(0, 0, 200, 60)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        return img to g
    }

    private fun inked(img: BufferedImage): List<Pair<Int, Int>> =
        (0 until img.height).flatMap { y -> (0 until img.width).map { x -> x to y } }.filter { (x, y) -> img.getRGB(x, y) and 0xffffff != 0 }

    @Test
    fun textIsCenteredBelowTop() {
        val (img, g) = canvas()
        drawTextCentered(g, "HELLO", 24f, 100f, 10f, Color.WHITE)
        val ink = inked(img)
        assertTrue(ink.isNotEmpty())
        val minX = ink.minOf { it.first }
        val maxX = ink.maxOf { it.first }
        assertTrue(kotlin.math.abs((minX + maxX) / 2 - 100) <= 3, "centre ${(minX + maxX) / 2}")
        assertTrue(ink.minOf { it.second } >= 10, "starts at the top of the line box")
    }

    @Test
    fun missingCharactersAreDropped() {
        val font = loadFont().deriveFont(20f)
        assertEquals("AB", drawable("A\uE000B", font))
        assertEquals("a b", drawable("a 😀b", font).replace("  ", " "))
        assertEquals("", drawable("\uE000", font))
        // Drawn, the text with the missing character looks exactly like the one without it.
        val (a, ga) = canvas()
        val (b, gb) = canvas()
        drawTextCentered(ga, "AB", 24f, 100f, 10f, Color.WHITE)
        drawTextCentered(gb, "A\uE000\uD83D\uDE00B", 24f, 100f, 10f, Color.WHITE)
        assertTrue(inked(a).isNotEmpty())
        for (y in 0 until 60) for (x in 0 until 200) assertEquals(a.getRGB(x, y), b.getRGB(x, y), "pixel $x,$y")
    }
}
