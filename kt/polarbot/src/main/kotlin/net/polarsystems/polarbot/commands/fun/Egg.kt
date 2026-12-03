package net.polarsystems.polarbot.commands.`fun`

import net.polarsystems.polarbot.imaging.drawTextCentered
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.ImageWriteParam
import javax.imageio.metadata.IIOMetadata
import javax.imageio.metadata.IIOMetadataNode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// The /ping easter egg (100 pings in 10 minutes): a gift box wiggles, opens, a hand rises out of it and gives you
// the finger, then a flashbang goes off. Drawn with a few primitives at twice the output size, scaled down, encoded
// once and cached.

/** Output size (square). */
private const val SIZE = 320

/** Drawing scale (supersampling). */
private const val SS = 2f

private val BG = Color(43, 45, 49)
private val BOX = Color(196, 140, 88)
private val BOX_TOP = Color(222, 172, 118)
private val BOX_SIDE = Color(150, 102, 60)
private val BOX_INSIDE = Color(70, 46, 26)
private val TAPE = Color(235, 211, 140)
private val SKIN = Color(241, 194, 156)
private val SKIN_DARK = Color(196, 140, 106)
private val NAIL = Color(250, 222, 205)
private val SLEEVE = Color(70, 110, 200)
private val GRENADE = Color(84, 98, 58)
private val GRENADE_DARK = Color(52, 62, 34)
private val METAL = Color(170, 170, 176)
private val WHITE = Color(255, 255, 255)
private val TEXT = Color(245, 245, 245)

private typealias Pt = Pair<Float, Float>

/** One 640x640 picture; all coordinates are logical (320x320) and scaled by [SS] when drawn. */
private class Canvas(bg: Color) {
    val img = BufferedImage((SIZE * SS).toInt(), (SIZE * SS).toInt(), BufferedImage.TYPE_INT_RGB)
    private val g: Graphics2D = img.createGraphics()

    init {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.color = bg
        g.fillRect(0, 0, img.width, img.height)
    }

    /** Fills the polygon [pts] (any simple polygon, even-odd rule). */
    fun poly(pts: List<Pt>, c: Color) {
        val path = Path2D.Float(Path2D.WIND_EVEN_ODD)
        pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * SS, y * SS) else path.lineTo(x * SS, y * SS) }
        path.closePath()
        g.color = c
        g.fill(path)
    }

    fun rect(x: Float, y: Float, w: Float, h: Float, c: Color) =
        poly(listOf(x to y, x + w to y, x + w to y + h, x to y + h), c)

    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, c: Color) = poly(
        (0 until 48).map { i ->
            val a = i / 48f * 2f * PI.toFloat()
            cx + rx * cos(a) to cy + ry * sin(a)
        },
        c,
    )

    fun circle(cx: Float, cy: Float, r: Float, c: Color) = ellipse(cx, cy, r, r, c)

    /** A rectangle with round ends (radius [r0]). */
    fun rrect(x: Float, y: Float, w: Float, h: Float, r0: Float, c: Color) {
        val r = minOf(r0, w / 2f, h / 2f)
        rect(x + r, y, w - 2f * r, h, c)
        rect(x, y + r, w, h - 2f * r, c)
        for ((cx, cy) in listOf(x + r to y + r, x + w - r to y + r, x + r to y + h - r, x + w - r to y + h - r)) {
            circle(cx, cy, r, c)
        }
    }

    /** A rectangle [w] x [h] centred on ([cx], [cy]), rotated by [angle] radians. */
    fun rotatedRect(cx: Float, cy: Float, w: Float, h: Float, angle: Float, c: Color) {
        val s = sin(angle)
        val co = cos(angle)
        poly(
            listOf(-w to -h, w to -h, w to h, -w to h).map { (dx0, dy0) ->
                val dx = dx0 / 2f
                val dy = dy0 / 2f
                cx + dx * co - dy * s to cy + dx * s + dy * co
            },
            c,
        )
    }

    fun text(t: String, size: Float, cx: Float, top: Float, c: Color) =
        drawTextCentered(g, t, size * SS, cx * SS, top * SS, c)

    /** Mixes the whole picture towards [c] by [amount] (0 = unchanged, 1 = all [c]). */
    fun wash(c: Color, amount: Float) {
        val a = amount.coerceIn(0f, 1f)
        val px = (img.raster.dataBuffer as DataBufferInt).data
        fun mix(v: Int, to: Int) = (v * (1f - a) + to * a).roundToInt()
        for (i in px.indices) {
            val p = px[i]
            px[i] = (mix((p shr 16) and 255, c.red) shl 16) or (mix((p shr 8) and 255, c.green) shl 8) or mix(p and 255, c.blue)
        }
    }

    /** The finished frame at output size, shown for [delayMs]. */
    fun frame(delayMs: Int): Frame {
        g.dispose()
        val small = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB)
        val sg = small.createGraphics()
        sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        sg.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        sg.drawImage(img, 0, 0, SIZE, SIZE, null)
        sg.dispose()
        return Frame(small, delayMs)
    }
}

private class Frame(val image: BufferedImage, val delayMs: Int)

// Box geometry (logical px).
private const val BX = 100f
private const val BW = 120f
private const val BY = 205f
private const val BH = 90f
private const val DEPTH = 22f

/** The opening of the box (the dark inside, seen from above). */
private fun boxInside(c: Canvas, dx: Float) {
    val x = BX + dx
    c.poly(listOf(x to BY, x + BW to BY, x + BW + DEPTH to BY - DEPTH, x + DEPTH to BY - DEPTH), BOX_INSIDE)
}

/** Front and right faces with the tape; drawn over whatever comes out of the box. */
private fun boxBody(c: Canvas, dx: Float) {
    val x = BX + dx
    c.poly(listOf(x + BW to BY, x + BW + DEPTH to BY - DEPTH, x + BW + DEPTH to BY + BH - DEPTH, x + BW to BY + BH), BOX_SIDE)
    c.rect(x, BY, BW, BH, BOX)
    c.rect(x + BW / 2f - 9f, BY, 18f, BH, TAPE)
    c.text("FOR YOU", 15f, x + BW / 2f, BY + 34f, Color(120, 70, 30))
}

/** The closed lid, lifted by [lift] and turned by [angle] around its left back corner. */
private fun lid(c: Canvas, dx: Float, lift: Float, angle: Float) {
    val x = BX + dx
    val pivotX = x + DEPTH
    val pivotY = BY - DEPTH - lift
    val s = sin(angle)
    val co = cos(angle)
    fun rot(p: Pt): Pt {
        val vx = p.first - pivotX
        val vy = p.second - pivotY
        return pivotX + vx * co - vy * s to pivotY + vx * s + vy * co
    }
    val top = listOf(
        x - 4f to BY - lift, x + BW + 4f to BY - lift,
        x + BW + DEPTH + 4f to BY - DEPTH - lift - 2f, x + DEPTH - 4f to BY - DEPTH - lift - 2f,
    ).map(::rot)
    val front = listOf(
        x - 4f to BY - lift, x + BW + 4f to BY - lift,
        x + BW + 4f to BY - lift + 14f, x - 4f to BY - lift + 14f,
    ).map(::rot)
    c.poly(front, BOX_SIDE)
    c.poly(top, BOX_TOP)
    // Tape across the lid.
    val mid = x + BW / 2f
    val tape = listOf(
        mid - 9f to BY - lift, mid + 9f to BY - lift,
        mid + 9f + DEPTH to BY - DEPTH - lift - 2f, mid - 9f + DEPTH to BY - DEPTH - lift - 2f,
    ).map(::rot)
    c.poly(tape, TAPE)
}

/** The back of a right hand giving the finger; [base] is the wrist's y. */
private fun hand(c: Canvas, cx: Float, base: Float) {
    // Sleeve and arm, down into the box (never below its bottom).
    val sleeve = maxOf(BY + BH - 2f - base, 0f)
    c.rect(cx - 30f, base, 60f, sleeve, SLEEVE)
    c.rect(cx - 30f, base, 60f, 10f, Color(50, 85, 170))
    val palmTop = base - 70f
    // Outline first (slightly bigger, darker), then the fill.
    for ((g, col) in listOf(3f to SKIN_DARK, 0f to SKIN)) {
        // Middle finger, up.
        c.rrect(cx - 11f - g, palmTop - 78f - g, 22f + 2f * g, 100f, 11f + g, col)
        // Folded index, ring and little finger (knuckles).
        c.rrect(cx - 36f - g, palmTop - 16f - g, 22f + 2f * g, 40f, 11f + g, col)
        c.rrect(cx + 14f - g, palmTop - 14f - g, 21f + 2f * g, 38f, 10.5f + g, col)
        c.rrect(cx + 34f - g, palmTop - 6f - g, 18f + 2f * g, 30f, 9f + g, col)
        // Palm.
        c.rrect(cx - 40f - g, palmTop - g, 90f + 2f * g, 76f + 2f * g, 16f, col)
        // Thumb, folded across the front.
        c.rotatedRect(cx - 30f, palmTop + 40f, 46f + 2f * g, 20f + 2f * g, -0.5f, col)
    }
    // Knuckle lines and the nail.
    for (kx in listOf(cx - 25f, cx + 24.5f, cx + 43f)) c.rect(kx - 5f, palmTop + 2f, 10f, 2.5f, SKIN_DARK)
    c.rrect(cx - 7f, palmTop - 74f, 14f, 16f, 6f, NAIL)
}

private fun grenade(c: Canvas, cx: Float, cy: Float, r: Float, spin: Float) {
    c.ellipse(cx, cy, r * 0.82f, r, GRENADE_DARK)
    c.ellipse(cx - r * 0.06f, cy - r * 0.04f, r * 0.72f, r * 0.9f, GRENADE)
    // Ridges.
    for (i in -2..2) {
        val y = cy + i * r * 0.32f
        c.rect(cx - r * 0.7f, y - r * 0.03f, r * 1.4f, r * 0.06f, GRENADE_DARK)
    }
    c.ellipse(cx - r * 0.3f, cy - r * 0.45f, r * 0.15f, r * 0.25f, Color(130, 146, 96))
    // Fuse head, lever and pin.
    c.rect(cx - r * 0.25f, cy - r * 1.15f, r * 0.5f, r * 0.25f, METAL)
    c.rotatedRect(cx + r * 0.32f, cy - r * 0.55f, r * 0.14f, r * 1.0f, 0.35f + spin * 0.1f, METAL)
    c.circle(cx - r * 0.45f, cy - r * 1.1f, r * 0.22f, METAL)
    c.circle(cx - r * 0.45f, cy - r * 1.1f, r * 0.13f, BG)
}

private fun caption(c: Canvas, t: String) = c.text(t, 22f, SIZE / 2f, 22f, TEXT)

private fun render(): ByteArray {
    val frames = mutableListOf<Frame>()
    val mid = SIZE / 2f - 10f
    // 1. The box wiggles.
    for (i in 0 until 12) {
        val c = Canvas(BG)
        caption(c, "100 pings. Here's your prize.")
        val dx = sin(i * 1.7f) * if (i > 5) 5f else 2f
        boxInside(c, dx)
        boxBody(c, dx)
        lid(c, dx, 0f, 0f)
        frames += c.frame(80)
    }
    // 2. The lid flies off.
    for (i in 0 until 6) {
        val t = (i + 1) / 6f
        val c = Canvas(BG)
        caption(c, "100 pings. Here's your prize.")
        boxInside(c, 0f)
        boxBody(c, 0f)
        lid(c, 0f, t * 90f, -t * 1.9f)
        frames += c.frame(60)
    }
    // 3. The hand rises and holds.
    for (i in 0 until 18) {
        val t = minOf((i + 1) / 8f, 1f)
        val ease = 1f - (1f - t).pow(3)
        val base = BY + 60f - ease * 75f
        val c = Canvas(BG)
        caption(c, if (i < 8) "..." else "this one's for you")
        boxInside(c, 0f)
        hand(c, mid + 10f, base)
        boxBody(c, 0f)
        frames += c.frame(if (i < 8) 60 else 110)
    }
    // 4. Something else comes out of the box, towards you.
    for (i in 0 until 9) {
        val t = (i + 1) / 9f
        val c = Canvas(BG)
        caption(c, "oh, and catch")
        boxInside(c, 0f)
        hand(c, mid + 10f, BY - 15f)
        boxBody(c, 0f)
        val r = 10f + t * t * 150f
        val cy = BY - 40f - sin(t * PI.toFloat()) * 70f + t * t * 60f
        grenade(c, mid + 10f - t * 20f, cy, r, i.toFloat())
        frames += c.frame(70)
    }
    // 5. Flashbang.
    frames += Canvas(WHITE).frame(1400)
    for (i in 0 until 10) {
        val t = (i + 1) / 10f
        val c = Canvas(BG)
        boxInside(c, 0f)
        hand(c, mid + 10f, BY - 15f)
        boxBody(c, 0f)
        c.wash(WHITE, 1f - t * 0.55f)
        c.text("*${"e".repeat(4 + i * 2)}*", 26f, SIZE / 2f, 20f, Color(150, 150, 150))
        frames += c.frame(150)
    }
    val last = Canvas(BG)
    boxInside(last, 0f)
    hand(last, mid + 10f, BY - 15f)
    boxBody(last, 0f)
    last.wash(WHITE, 0.4f)
    last.text("stop pinging me.", 26f, SIZE / 2f, 20f, Color(40, 40, 40))
    frames += last.frame(3000)
    return encode(frames)
}

/** An endlessly looping GIF89a; delays are in hundredths of a second, like the format wants. */
private fun encode(frames: List<Frame>): ByteArray {
    val writer = ImageIO.getImageWritersByFormatName("gif").next()
    val out = ByteArrayOutputStream()
    ImageIO.createImageOutputStream(out).use { stream ->
        writer.output = stream
        val param: ImageWriteParam = writer.defaultWriteParam
        writer.prepareWriteSequence(null)
        frames.forEachIndexed { index, frame ->
            val meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(frame.image), param)
            configure(meta, frame.delayMs, loop = index == 0)
            writer.writeToSequence(IIOImage(frame.image, null, meta), param)
        }
        writer.endWriteSequence()
    }
    writer.dispose()
    return out.toByteArray()
}

private fun configure(meta: IIOMetadata, delayMs: Int, loop: Boolean) {
    val format = "javax_imageio_gif_image_1.0"
    val root = meta.getAsTree(format) as IIOMetadataNode
    fun child(name: String): IIOMetadataNode {
        for (i in 0 until root.length) if (root.item(i).nodeName == name) return root.item(i) as IIOMetadataNode
        return IIOMetadataNode(name).also { root.appendChild(it) }
    }
    child("GraphicControlExtension").apply {
        setAttribute("disposalMethod", "none")
        setAttribute("userInputFlag", "FALSE")
        setAttribute("transparentColorFlag", "FALSE")
        setAttribute("delayTime", (delayMs / 10).toString())
        setAttribute("transparentColorIndex", "0")
    }
    if (loop) {
        val extensions = child("ApplicationExtensions")
        extensions.appendChild(
            IIOMetadataNode("ApplicationExtension").apply {
                setAttribute("applicationID", "NETSCAPE")
                setAttribute("authenticationCode", "2.0")
                userObject = byteArrayOf(1, 0, 0) // loop forever
            },
        )
    }
    meta.setFromTree(format, root)
}

object Egg {
    init {
        System.setProperty("java.awt.headless", "true")
    }

    /** The cached GIF. */
    val gif: ByteArray by lazy { render() }
}
