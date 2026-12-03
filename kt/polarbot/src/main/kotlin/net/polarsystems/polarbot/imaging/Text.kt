package net.polarsystems.polarbot.imaging

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform

/** The font of generated pictures: Open Sans ExtraBold (Apache-2.0, shared with the Rust bot's assets). */
fun loadFont(): Font {
    val stream = checkNotNull(object {}.javaClass.getResourceAsStream("/fonts/OpenSans-ExtraBold.ttf")) {
        "missing resource fonts/OpenSans-ExtraBold.ttf"
    }
    return stream.use { Font.createFont(Font.TRUETYPE_FONT, it) }
}

private val font: Font by lazy { loadFont() }
internal val textContext = FontRenderContext(AffineTransform(), true, true)

/** Only characters the font has a glyph for (others would draw as boxes). */
internal fun drawable(text: String, font: Font): String {
    val sb = StringBuilder()
    text.codePoints().forEach { cp -> if (cp == ' '.code || font.canDisplay(cp)) sb.appendCodePoint(cp) }
    return sb.toString()
}

/**
 * Draws one line of [text] in [color], [size] px high (ascent plus descent, like the Rust bot's `PxScale`, not the em
 * size), centred on [cx] with the top of the line box at [top]. The graphics' transform is used as is.
 */
/** The font sized so that its line (ascent plus descent) is [size] px high, like the Rust bot's `PxScale`. */
internal fun fontForLineHeight(size: Float): Font {
    // The line height of the font at 1000 px em fixes the em size that gives `size` px of line height.
    val ref = font.deriveFont(1000f).getLineMetrics("Hg", textContext)
    return font.deriveFont(size * 1000f / (ref.ascent + ref.descent))
}

/**
 * Draws one line of [text] in [color], [size] px high (ascent plus descent, like the Rust bot's `PxScale`, not the em
 * size), centred on [cx] with the top of the line box at [top]. The graphics' transform is used as is.
 */
fun drawTextCentered(g: Graphics2D, text: String, size: Float, cx: Float, top: Float, color: Color) {
    val sized = fontForLineHeight(size)
    val line = drawable(text, sized)
    if (line.isEmpty()) return
    val metrics = sized.getLineMetrics(line, textContext)
    val vector = sized.createGlyphVector(textContext, line)
    val width = vector.logicalBounds.width.toFloat()
    val oldColor = g.color
    val oldFont = g.font
    g.color = color
    g.font = sized
    g.drawGlyphVector(vector, cx - width / 2f, top + metrics.ascent)
    g.color = oldColor
    g.font = oldFont
}
