package net.polarsystems.polarbot.game

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** One reading of a server: when ([t], epoch ms), how many players, and (Minecraft) the 1-minute TPS. */
class Sample(val t: Long, val players: Long?, val tps: Double?)

/**
 * The last [WINDOW_MS] of samples as a small PNG: a Players panel and (when [png] is asked for it) a TPS panel, each with its own title,
 * y-axis labels and x ticks, drawn at [SCALE]x so it stays sharp at Discord's display size. java.awt only; colours are the Paper Classic palette.
 */
object StatusChart {
    const val WINDOW_MS = 60 * 60 * 1000L
    const val SCALE = 2

    // Layout in logical pixels (the image is [SCALE] times larger). Each panel owns [TITLE_H] + [PLOT_H] + [AXIS_H]; panels are [GAP] apart.
    const val W = 640
    const val PAD = 12
    const val TITLE_H = 18
    const val PLOT_H = 80
    const val AXIS_H = 18
    const val GAP = 14
    private const val LEFT = 44
    private const val RIGHT = 16

    /** The top and bottom (logical pixels) of panel [index], title to x labels; they never overlap. */
    fun panelBounds(index: Int): IntRange = (PAD + index * (TITLE_H + PLOT_H + AXIS_H + GAP)).let { it until it + TITLE_H + PLOT_H + AXIS_H }
    fun height(panels: Int): Int = panelBounds(panels - 1).last + 1 + PAD

    init { System.setProperty("java.awt.headless", "true") }

    private val BG = Color(0x2B, 0x2D, 0x31)
    private val GRID = Color(0x3F, 0x41, 0x47)
    private val TEXT = Color(0xB5, 0xBA, 0xC1)
    private val TITLE = Color(0xF2, 0xF3, 0xF5)
    private val ACCENT = Color(0x5D, 0xAD, 0xEC)
    private val OK = Color(0x57, 0xF2, 0x87)

    /** [playerMax] (the server's slot count, if known) sets the top of the Players axis when it is larger than any sample. */
    fun png(samples: List<Sample>, now: Long, withTps: Boolean = true, playerMax: Long? = null): ByteArray {
        val panels = if (withTps) 2 else 1
        val img = BufferedImage(W * SCALE, height(panels) * SCALE, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.scale(SCALE.toDouble(), SCALE.toDouble())
            g.color = BG
            g.fillRect(0, 0, W, height(panels))
            val from = now - WINDOW_MS
            val s = samples.filter { it.t >= from }
            val top = maxOf(1L, playerMax ?: 0, s.maxOfOrNull { it.players ?: 0 } ?: 0)
            panel(g, 0, "Players", from, now, top.toDouble(), top.toString(), ACCENT, s.filter { it.players != null }.map { it.t to it.players!!.toDouble() })
            if (withTps) panel(g, 1, "TPS", from, now, 20.0, "20", OK, s.filter { it.tps != null }.map { it.t to minOf(20.0, it.tps!!) })
        } finally { g.dispose() }
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private fun panel(g: Graphics2D, index: Int, title: String, from: Long, to: Long, hi: Double, hiLabel: String, color: Color, pts: List<Pair<Long, Double>>) {
        val top = panelBounds(index).first
        val x = LEFT; val w = W - LEFT - RIGHT
        val y = top + TITLE_H; val h = PLOT_H
        label(g, title, x, top + 12, TITLE, bold = true)
        // y axis: 0 at the bottom, the top value (the 20 TPS line is the faint top rule) above; x ticks every 15 minutes
        g.stroke = BasicStroke(1f)
        for (i in 0..4) {
            val tx = x + w * i / 4
            g.color = GRID
            g.drawLine(tx, y, tx, y + h)
            val text = if (i == 4) "now" else "-${60 - 15 * i} min"
            label(g, text, if (i == 4) tx - 16 else if (i == 0) tx - 2 else tx - 14, y + h + 13, TEXT)
        }
        g.color = GRID
        g.drawLine(x, y + h / 2, x + w, y + h / 2)
        g.color = Color(0x4E, 0x50, 0x58)
        g.drawLine(x, y, x + w, y)
        g.drawLine(x, y + h, x + w, y + h)
        label(g, hiLabel, x - 6 - hiLabel.length * 6, y + 10, TEXT)
        label(g, "0", x - 12, y + h, TEXT)
        fun px(t: Long) = x + ((t - from).toDouble() / (to - from) * w).coerceIn(0.0, w.toDouble())
        fun py(v: Double) = y + h - (v / hi * h).coerceIn(0.0, h.toDouble())
        if (pts.isEmpty()) { label(g, "no data yet", x + w / 2 - 30, y + h / 2 + 4, TEXT); return }
        if (pts.size == 1) { g.color = color; g.fillOval((px(pts[0].first) - 3).toInt(), (py(pts[0].second) - 3).toInt(), 6, 6); return }
        val area = Path2D.Double().apply {
            moveTo(px(pts.first().first), (y + h).toDouble())
            for ((t, v) in pts) lineTo(px(t), py(v))
            lineTo(px(pts.last().first), (y + h).toDouble())
            closePath()
        }
        g.color = Color(color.red, color.green, color.blue, 56)
        g.fill(area)
        g.color = color
        g.stroke = BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val line = Path2D.Double().apply { moveTo(px(pts[0].first), py(pts[0].second)); for ((t, v) in pts.drop(1)) lineTo(px(t), py(v)) }
        g.draw(line)
    }

    /** A machine without fonts must still get a chart: the labels are dropped, the lines stay. */
    private fun label(g: Graphics2D, text: String, x: Int, y: Int, color: Color, bold: Boolean = false) {
        try {
            g.color = color
            g.font = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, if (bold) 12 else 10)
            g.drawString(text, x, y)
        } catch (e: Throwable) { if (e is OutOfMemoryError) throw e }
    }
}
