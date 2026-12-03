package net.polarsystems.polarbot.imaging

import java.awt.AlphaComposite
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.metadata.IIOMetadataNode
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// `/gif`: turns an image (PNG, JPEG, WebP, GIF, animated or not) into a GIF, optionally with a caption in a white bar
// above it (the classic "caption" meme layout).
//
// Pure and synchronous: the command runs [makeGif] on a blocking thread. Untrusted input is bounded everywhere: the
// size of every image is read from its header and checked before anything is decoded, every frame is scaled down as
// soon as it is decoded, only the first MAX_FRAMES frames are used, and an output above the upload cap is encoded
// again at a smaller size.

/** Largest accepted source width or height. */
const val MAX_INPUT_DIM = 4096

/** Most memory one decoded source frame may take (4 bytes per pixel). */
private const val MAX_DECODE_ALLOC = 128L * 1024 * 1024

/** Frames used from an animation; the rest are dropped. */
const val MAX_FRAMES = 150

/** Largest GIF we send (Discord's upload limit is 10 MiB; leave room for the request). */
const val MAX_OUTPUT_BYTES = 9 * 1024 * 1024

/** Longest side of the output picture (without the caption bar), tried in this order until the GIF fits. */
private val SIZES = intArrayOf(512, 384, 256, 160)

/** Most characters in a caption. */
const val MAX_CAPTION_CHARS = 200

/** Most caption lines; longer captions are cut with an ellipsis. */
const val MAX_CAPTION_LINES = 6

/** Source pixels decoded in total (all frames, all size attempts); an animation stops at the frame that would pass it. */
private const val MAX_TOTAL_PIXELS = 120_000_000L

/** Delays below this are shown much slower by most viewers; GIF timing is in 10 ms steps. */
private const val MIN_DELAY_MS = 20

sealed class ImagingException(val i18nKey: String, message: String) : Exception(message) {
    class Unsupported : ImagingException("gif-err-unsupported", "not an image format we read")
    class TooLarge : ImagingException("gif-err-too-large", "image too large")
    class Decode : ImagingException("gif-err-decode", "could not read the image")
    class Encode : ImagingException("gif-err-encode", "could not encode the GIF")
    class OutputTooLarge : ImagingException("gif-err-encode", "the GIF stays above the upload limit")
    class TimedOut : ImagingException("gif-err-encode", "took too long")
}

/** A finished GIF. */
class Gif(val bytes: ByteArray, val width: Int, val height: Int, val frames: Int)

internal enum class ImageFormat { GIF, PNG, JPEG, WEBP }

/** Work state: the deadline (a [System.nanoTime] value) and the pixel budget left. */
internal class Budget(private val deadline: Long, var pixels: Long) {
    fun checkTime() {
        if (System.nanoTime() - deadline >= 0) throw ImagingException.TimedOut()
    }

    /** Takes `w * h` pixels from the budget; `false` (nothing taken) when they do not fit. */
    fun take(w: Int, h: Int): Boolean = take(w.toLong() * h.toLong())

    fun take(n: Long): Boolean {
        if (n > pixels) return false
        pixels -= n
        return true
    }
}

internal class DecodedFrame(val image: BufferedImage, val delayMs: Int)

internal fun sniff(b: ByteArray): ImageFormat? {
    fun at(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it] == s[it].code.toByte() }
    return when {
        at(0, "GIF87a") || at(0, "GIF89a") -> ImageFormat.GIF
        b.size >= 8 && b[0] == 0x89.toByte() && at(1, "PNG\r\n") && b[6] == 0x1a.toByte() && b[7] == '\n'.code.toByte() -> ImageFormat.PNG
        b.size >= 3 && b[0] == 0xff.toByte() && b[1] == 0xd8.toByte() && b[2] == 0xff.toByte() -> ImageFormat.JPEG
        at(0, "RIFF") && at(8, "WEBP") -> ImageFormat.WEBP
        else -> null
    }
}

/**
 * [input] as a looping GIF, with [caption] above it when given. Gives up with [ImagingException.TimedOut] once
 * [deadline] (a [System.nanoTime] value) passes, checked between frames.
 */
fun makeGif(input: ByteArray, caption: String?, deadline: Long): Gif {
    val format = sniff(input) ?: throw ImagingException.Unsupported()
    val cleaned = caption?.let(::cleanCaption)?.takeIf { it.isNotEmpty() }
    val budget = Budget(deadline, MAX_TOTAL_PIXELS)
    ImageIO.setUseCache(false)
    try {
        for (size in SIZES) {
            val frames = decodeFrames(input, format, size, budget)
            val gif = encode(frames, cleaned, budget)
            if (gif.bytes.size <= MAX_OUTPUT_BYTES) return gif
        }
    } catch (e: OutOfMemoryError) {
        throw ImagingException.TooLarge()
    }
    throw ImagingException.OutputTooLarge()
}

internal fun readerFor(format: ImageFormat, input: ByteArray, ignoreMetadata: Boolean = format == ImageFormat.PNG): ImageReader {
    val name = when (format) {
        ImageFormat.GIF -> "gif"
        ImageFormat.PNG -> "png"
        ImageFormat.JPEG -> "jpeg"
        ImageFormat.WEBP -> "webp"
    }
    val reader = ImageIO.getImageReadersByFormatName(name).asSequence().firstOrNull() ?: throw ImagingException.Unsupported()
    reader.setInput(ImageIO.createImageInputStream(ByteArrayInputStream(input)), false, ignoreMetadata)
    return reader
}

private fun checkDims(w: Int, h: Int) {
    if (w <= 0 || h <= 0) throw ImagingException.Decode()
    if (w > MAX_INPUT_DIM || h > MAX_INPUT_DIM || w.toLong() * h * 4 > MAX_DECODE_ALLOC) throw ImagingException.TooLarge()
}

/** The frames of [input], each scaled to fit [size] x [size] and flattened onto white. */
internal fun decodeFrames(input: ByteArray, format: ImageFormat, size: Int, budget: Budget): List<DecodedFrame> {
    val apng = if (format == ImageFormat.PNG) apngFrames(input) else null
    val reader = if (apng != null) null else readerFor(format, input)
    try {
        val out = when {
            apng != null -> decodeApng(input, apng, size, budget)
            format == ImageFormat.GIF -> decodeGif(reader!!, size, budget)
            format == ImageFormat.WEBP -> decodeWebp(input, reader!!, size, budget)
            else -> decodeStill(reader!!, size, budget)
        }
        if (out.isEmpty()) throw ImagingException.Decode()
        return out
    } catch (e: ImagingException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw ImagingException.TooLarge()
    } catch (e: Exception) {
        throw ImagingException.Decode()
    } finally {
        reader?.dispose()
        (reader?.input as? AutoCloseable)?.close()
    }
}

/** Bytes per pixel the decoder of [reader] keeps for image 0 (wide samples take more); 4 when unknown. */
private fun rawBytesPerPixel(reader: ImageReader): Int = try {
    val sm = reader.getRawImageType(0).sampleModel
    max(1, sm.numBands * (java.awt.image.DataBuffer.getDataTypeSize(sm.dataType) / 8))
} catch (e: Exception) {
    4
}

private fun checkAlloc(bytes: Long) {
    if (bytes > MAX_DECODE_ALLOC) throw ImagingException.TooLarge()
}

private fun decodeStill(reader: ImageReader, size: Int, budget: Budget): List<DecodedFrame> {
    val w = reader.getWidth(0)
    val h = reader.getHeight(0)
    checkDims(w, h)
    budget.checkTime()
    if (!budget.take(w.toLong() * h)) throw ImagingException.TooLarge()
    // A picture far larger than the target is decoded subsampled (at least twice the target size is kept for the
    // smooth final scaling), so a 4096 x 4096 source never needs its full-size pixels in memory.
    val k = max(1, max(w, h) / (size * 2))
    val param = reader.defaultReadParam
    if (k > 1) param.setSourceSubsampling(k, k, 0, 0)
    checkAlloc(((w + k - 1) / k).toLong() * ((h + k - 1) / k) * (rawBytesPerPixel(reader) + 4))
    return listOf(DecodedFrame(finish(reader.read(0, param), size), 0))
}

private enum class Dispose { NONE, BACKGROUND, PREVIOUS }

/** The logical canvas animated pictures are composited on; raw sub-frames are drawn at their offsets. */
private class Compositor(w: Int, h: Int) {
    private val canvas = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    private val g = canvas.createGraphics()

    /** Draws [img] at ([left], [top]) (blended or replacing), returns the result scaled to [size] and flattened. */
    fun emit(img: BufferedImage, left: Int, top: Int, blend: Boolean, dispose: Dispose, delayMs: Int, size: Int): DecodedFrame {
        val before = if (dispose == Dispose.PREVIOUS) copy(canvas) else null
        g.composite = if (blend) AlphaComposite.SrcOver else AlphaComposite.Src
        g.drawImage(img, left, top, null)
        val frame = DecodedFrame(finish(canvas, size), delayMs)
        when (dispose) {
            Dispose.NONE -> {}
            Dispose.BACKGROUND -> {
                g.composite = AlphaComposite.Clear
                g.fillRect(left, top, img.width, img.height)
            }
            Dispose.PREVIOUS -> {
                g.composite = AlphaComposite.Src
                g.drawImage(before, 0, 0, null)
            }
        }
        return frame
    }

    fun close() = g.dispose()
}

internal class WebpFrame(val x: Int, val y: Int, val durationMs: Int, val blend: Boolean, val disposeToBackground: Boolean)

internal class WebpInfo(val canvasW: Int, val canvasH: Int, val frames: List<WebpFrame>)

private fun le(b: ByteArray, at: Int, n: Int): Int {
    var v = 0
    for (i in n - 1 downTo 0) v = (v shl 8) or (b[at + i].toInt() and 0xff)
    return v
}

/**
 * The canvas size and animation frames of a WebP, read from its `VP8X` and `ANMF` chunks (the ImageIO reader hands out
 * the raw sub-rectangles without positions, durations or blend flags). An `ANMF` chunk too short to hold its header
 * refuses the whole file.
 */
internal fun webpInfo(b: ByteArray): WebpInfo {
    var cw = 0
    var ch = 0
    val frames = ArrayList<WebpFrame>()
    var pos = 12
    while (pos + 8 <= b.size && frames.size < MAX_FRAMES) {
        val size = le(b, pos + 4, 4).toLong() and 0xffffffffL
        val type = String(b, pos, 4, Charsets.ISO_8859_1)
        val body = pos + 8
        if (body + size > b.size) break
        if (type == "VP8X" && size >= 10) {
            cw = le(b, body + 4, 3) + 1
            ch = le(b, body + 7, 3) + 1
        } else if (type == "ANMF") {
            if (size < 16) throw ImagingException.Decode()
            val flags = b[body + 15].toInt()
            frames += WebpFrame(le(b, body, 3) * 2, le(b, body + 3, 3) * 2, le(b, body + 12, 3), flags and 2 == 0, flags and 1 != 0)
        }
        pos = body + size.toInt() + (size.toInt() and 1)
    }
    return WebpInfo(cw, ch, frames)
}

private fun decodeWebp(input: ByteArray, reader: ImageReader, size: Int, budget: Budget): List<DecodedFrame> {
    val info = webpInfo(input)
    if (info.frames.isEmpty()) return decodeStill(reader, size, budget)
    // The TwelveMonkeys reader hands out the raw sub-rectangle of each frame: composite them on the canvas here.
    checkDims(info.canvasW, info.canvasH)
    val count = min(reader.getNumImages(true), info.frames.size)
    val comp = Compositor(info.canvasW, info.canvasH)
    val out = ArrayList<DecodedFrame>()
    try {
        for (i in 0 until count) {
            budget.checkTime()
            val f = info.frames[i]
            val fw = reader.getWidth(i)
            val fh = reader.getHeight(i)
            checkDims(fw, fh)
            checkAlloc(info.canvasW.toLong() * info.canvasH * 4 + fw.toLong() * fh * 8)
            if (!budget.take(max(info.canvasW.toLong() * info.canvasH, fw.toLong() * fh))) break
            out += comp.emit(
                reader.read(i), f.x, f.y, f.blend,
                if (f.disposeToBackground) Dispose.BACKGROUND else Dispose.NONE, f.durationMs, size,
            )
        }
    } finally {
        comp.close()
    }
    return out
}

private fun attr(node: IIOMetadataNode?, name: String, default: String): String =
    node?.getAttribute(name)?.takeIf { it.isNotEmpty() } ?: default

private fun child(root: IIOMetadataNode, name: String) = root.getElementsByTagName(name).item(0) as? IIOMetadataNode

/** Animated GIFs: ImageIO hands out raw sub-frames, so they are composited onto the logical screen here. */
private fun decodeGif(reader: ImageReader, size: Int, budget: Budget): List<DecodedFrame> {
    val screen = child(reader.streamMetadata.getAsTree("javax_imageio_gif_stream_1.0") as IIOMetadataNode, "LogicalScreenDescriptor")
    var sw = attr(screen, "logicalScreenWidth", "0").toInt()
    var sh = attr(screen, "logicalScreenHeight", "0").toInt()
    if (sw == 0 || sh == 0) {
        sw = reader.getWidth(0)
        sh = reader.getHeight(0)
    }
    checkDims(sw, sh)
    val comp = Compositor(sw, sh)
    val out = ArrayList<DecodedFrame>()
    try {
        for (i in 0 until MAX_FRAMES) {
            budget.checkTime()
            val fw: Int
            val fh: Int
            try {
                fw = reader.getWidth(i)
                fh = reader.getHeight(i)
            } catch (e: IndexOutOfBoundsException) {
                break
            }
            checkDims(fw, fh)
            checkAlloc(sw.toLong() * sh * 4 + fw.toLong() * fh)
            // The larger of the screen and the sub-frame: a 1x1 screen must not hide a 4096 x 4096 frame.
            if (!budget.take(max(sw.toLong() * sh, fw.toLong() * fh))) break
            val root = reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0") as IIOMetadataNode
            val descriptor = child(root, "ImageDescriptor")
            val control = child(root, "GraphicControlExtension")
            val dispose = when (attr(control, "disposalMethod", "none")) {
                "restoreToBackgroundColor" -> Dispose.BACKGROUND
                "restoreToPrevious" -> Dispose.PREVIOUS
                else -> Dispose.NONE
            }
            out += comp.emit(
                reader.read(i), attr(descriptor, "imageLeftPosition", "0").toInt(), attr(descriptor, "imageTopPosition", "0").toInt(),
                true, dispose, attr(control, "delayTime", "0").toInt() * 10, size,
            )
        }
    } finally {
        comp.close()
    }
    return out
}

private class ApngFrame(
    val w: Int, val h: Int, val x: Int, val y: Int, val delayMs: Int, val dispose: Int, val blend: Int, val fromIdat: Boolean,
) {
    /** (offset, length) of the compressed data pieces in the file. */
    val data = ArrayList<IntArray>()
}

private class Apng(val width: Int, val height: Int, val ihdr: IntArray, val shared: List<IntArray>, val frames: List<ApngFrame>)

private fun be(b: ByteArray, at: Int, n: Int): Long {
    var v = 0L
    for (i in 0 until n) v = (v shl 8) or (b[at + i].toLong() and 0xff)
    return v
}

/** The animation of an APNG (`acTL` before the first `IDAT`), or null for an ordinary PNG. */
private fun apngFrames(b: ByteArray): Apng? {
    var pos = 8
    var animated = false
    var width = 0
    var height = 0
    var ihdrAt = -1
    val shared = ArrayList<IntArray>()
    val frames = ArrayList<ApngFrame>()
    var seenIdat = false
    var cur: ApngFrame? = null
    var sawEnd = false
    while (pos + 12 <= b.size) {
        val len = be(b, pos, 4)
        if (len > b.size - pos - 12) break
        val type = String(b, pos + 4, 4, Charsets.ISO_8859_1)
        val body = pos + 8
        val n = len.toInt()
        when (type) {
            "IHDR" -> if (n == 13) {
                ihdrAt = body
                width = be(b, body, 4).toInt()
                height = be(b, body + 4, 4).toInt()
            }
            "acTL" -> if (!seenIdat) animated = true
            "fcTL" -> {
                if (!animated || n < 26) throw ImagingException.Decode()
                if (frames.size >= MAX_FRAMES) break
                val delayNum = be(b, body + 20, 2).toInt()
                val delayDen = be(b, body + 22, 2).toInt().let { if (it == 0) 100 else it }
                cur = ApngFrame(
                    be(b, body + 4, 4).toInt(), be(b, body + 8, 4).toInt(), be(b, body + 12, 4).toInt(), be(b, body + 16, 4).toInt(),
                    delayNum * 1000 / delayDen, b[body + 24].toInt(), b[body + 25].toInt(), !seenIdat,
                )
                frames += cur
            }
            "IDAT" -> {
                cur?.takeIf { it.fromIdat }?.data?.add(intArrayOf(body, n))
                seenIdat = true
            }
            "fdAT" -> if (n >= 4) cur?.data?.add(intArrayOf(body + 4, n - 4))
            "IEND" -> { sawEnd = true; break }
            else -> if (!seenIdat && type != "acTL") shared += intArrayOf(pos, n + 12)
        }
        pos = body + n + 4
    }
    if (!animated) return null
    // A cut-off file (or one past the frame cap, which stops early) must not silently lose its tail.
    if (!sawEnd && frames.size < MAX_FRAMES) throw ImagingException.Decode()
    if (ihdrAt < 0 || frames.isEmpty()) throw ImagingException.Decode()
    return Apng(width, height, IntArray(5) { b[ihdrAt + 8 + it].toInt() and 0xff }, shared, frames)
}

private fun chunk(out: java.io.ByteArrayOutputStream, type: String, parts: List<ByteArray>) {
    val crc = java.util.zip.CRC32()
    val t = type.toByteArray(Charsets.ISO_8859_1)
    crc.update(t)
    var len = 0
    for (p in parts) { crc.update(p); len += p.size }
    val d = java.io.DataOutputStream(out)
    d.writeInt(len)
    d.write(t)
    for (p in parts) d.write(p)
    d.writeInt(crc.value.toInt())
}

private fun decodeApng(input: ByteArray, apng: Apng, size: Int, budget: Budget): List<DecodedFrame> {
    checkDims(apng.width, apng.height)
    val bitDepth = apng.ihdr[0]
    val channels = when (apng.ihdr[1]) { 0 -> 1; 2 -> 3; 3 -> 1; 4 -> 2; 6 -> 4; else -> throw ImagingException.Decode() }
    val bpp = max(1, channels * bitDepth / 8)
    val comp = Compositor(apng.width, apng.height)
    val out = ArrayList<DecodedFrame>()
    try {
        for (f in apng.frames) {
            budget.checkTime()
            if (f.w <= 0 || f.h <= 0 || f.x < 0 || f.y < 0 || f.x.toLong() + f.w > apng.width || f.y.toLong() + f.h > apng.height || f.data.isEmpty()) {
                throw ImagingException.Decode()
            }
            checkAlloc(apng.width.toLong() * apng.height * 4 + f.w.toLong() * f.h * (bpp + 4))
            if (!budget.take(apng.width.toLong() * apng.height)) break
            val png = java.io.ByteArrayOutputStream()
            png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            val hdr = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(hdr).apply {
                writeInt(f.w); writeInt(f.h)
                for (v in apng.ihdr) writeByte(v)
            }
            chunk(png, "IHDR", listOf(hdr.toByteArray()))
            for (s in apng.shared) png.write(input, s[0], s[1])
            chunk(png, "IDAT", f.data.map { input.copyOfRange(it[0], it[0] + it[1]) })
            chunk(png, "IEND", emptyList())
            val img = ImageIO.read(ByteArrayInputStream(png.toByteArray())) ?: throw ImagingException.Decode()
            val dispose = when (f.dispose) { 1 -> Dispose.BACKGROUND; 2 -> Dispose.PREVIOUS; else -> Dispose.NONE }
            out += comp.emit(img, f.x, f.y, f.blend == 1, dispose, f.delayMs, size)
        }
    } finally {
        comp.close()
    }
    return out
}

private fun copy(img: BufferedImage): BufferedImage =
    BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_ARGB).also { c ->
        c.createGraphics().apply { composite = AlphaComposite.Src; drawImage(img, 0, 0, null); dispose() }
    }

/** [img] scaled to fit [size] and flattened onto white (what the caption canvas does anyway) in 3 bytes per pixel. */
private fun finish(img: BufferedImage, size: Int): BufferedImage {
    val scaled = fit(img, size)
    val out = BufferedImage(scaled.width, scaled.height, BufferedImage.TYPE_3BYTE_BGR)
    val g = out.createGraphics()
    g.color = Color.WHITE
    g.fillRect(0, 0, scaled.width, scaled.height)
    g.drawImage(scaled, 0, 0, null)
    g.dispose()
    return out
}

/** [img] scaled down (never up) to fit [size] x [size]; the same image when it already does. */
internal fun fit(img: BufferedImage, size: Int): BufferedImage {
    val w = img.width
    val h = img.height
    if (w <= size && h <= size) return img
    val scale = size.toDouble() / max(w, h)
    val nw = max(1, (w * scale).roundToInt())
    val nh = max(1, (h * scale).roundToInt())
    var cur = img
    // Halve while it stays above the target, so that bilinear sampling never skips pixels.
    while (cur.width / 2 >= nw && cur.height / 2 >= nh) cur = resize(cur, cur.width / 2, cur.height / 2)
    return resize(cur, nw, nh)
}

private fun resize(img: BufferedImage, w: Int, h: Int): BufferedImage {
    val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.composite = AlphaComposite.Src
    g.drawImage(img, 0, 0, w, h, null)
    g.dispose()
    return out
}

private fun encode(frames: List<DecodedFrame>, caption: String?, budget: Budget): Gif {
    val w = frames[0].image.width
    val h = frames[0].image.height
    val bar = caption?.let { captionBar(it, w) }
    val barH = bar?.height ?: 0
    val count = frames.size
    val bytes = encodeGif(
        count,
        { if (count == 1) frames[it].delayMs else max(frames[it].delayMs, MIN_DELAY_MS) },
        { i ->
            val frame = frames[i].image
            val canvas = BufferedImage(w, h + barH, BufferedImage.TYPE_INT_RGB)
            val g = canvas.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, w, h + barH)
            if (bar != null) g.drawImage(bar, 0, 0, null)
            // Frames of an animation share the first frame's size; centre any odd one.
            g.drawImage(frame, max(0, w - frame.width) / 2, barH + max(0, h - frame.height) / 2, null)
            g.dispose()
            canvas
        },
    ) { budget.checkTime() }
    return Gif(bytes, w, h + barH, count)
}

private fun isWhite(cp: Int) = cp in 9..13 || cp == 0x20 || cp == 0x85 || cp == 0xA0 || cp == 0x1680 || cp in 0x2000..0x200A ||
    cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000

/**
 * Collapses whitespace, turns Discord custom emoji (`<:name:id>`) into `:name:`, drops control characters and caps the
 * length.
 */
fun cleanCaption(raw: String): String {
    val text = StringBuilder()
    var rest = 0
    while (true) {
        val start = raw.indexOf('<', rest)
        if (start < 0) break
        text.append(raw, rest, start)
        val emoji = customEmojiName(raw, start)
        if (emoji != null) {
            text.append(':').append(emoji.first).append(':')
            rest = emoji.second
        } else {
            text.append('<')
            rest = start + 1
        }
    }
    text.append(raw, rest, raw.length)
    val joined = StringBuilder()
    var pendingSpace = false
    text.codePoints().forEach { cp ->
        if (isWhite(cp)) {
            pendingSpace = joined.isNotEmpty()
        } else {
            if (pendingSpace) joined.append(' ')
            pendingSpace = false
            joined.appendCodePoint(cp)
        }
    }
    val out = StringBuilder()
    var n = 0
    joined.codePoints().filter { Character.getType(it) != Character.CONTROL.toInt() }.forEach {
        if (n < MAX_CAPTION_CHARS) { out.appendCodePoint(it); n++ }
    }
    return out.toString()
}

/** `<:name:123>` or `<a:name:123>` at [start] of [s]: the name and the index after the tag. */
private fun customEmojiName(s: String, start: Int): Pair<String, Int>? {
    val end = s.indexOf('>', start)
    if (end < 0) return null
    var inner = s.substring(start + 1, end)
    inner = when {
        inner.startsWith("a:") -> inner.substring(2)
        inner.startsWith(":") -> inner.substring(1)
        else -> return null
    }
    val colon = inner.indexOf(':')
    if (colon < 0) return null
    val name = inner.substring(0, colon)
    val id = inner.substring(colon + 1)
    val ok = name.isNotEmpty() && name.length <= 32 && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' } &&
        id.isNotEmpty() && id.all { it in '0'..'9' }
    return if (ok) name to end + 1 else null
}

/** The font size for a picture [width] pixels wide. */
private fun fontSize(width: Int): Float = (width / 10f).coerceIn(12f, 52f)

/** A white bar [width] pixels wide with [text] centred in black, wrapped to fit. */
private fun captionBar(text: String, width: Int): BufferedImage {
    val size = fontSize(width)
    val font = fontForLineHeight(size)
    val pad = (size * 0.5f).roundToInt()
    val maxW = max(1, width - 2 * pad).toFloat()
    val lines = wrap(text, maxW, size)
    val lineH = ceil(size + font.getLineMetrics("Hg", textContext).leading)
    val height = ceil(lines.size * lineH).toInt() + 2 * pad
    val bar = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = bar.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    g.color = Color.WHITE
    g.fillRect(0, 0, width, height)
    for ((i, line) in lines.withIndex()) drawTextCentered(g, line, size, width / 2f, pad + i * lineH, Color.BLACK)
    g.dispose()
    return bar
}

/** The width of [text] on one line at line height [size]. */
internal fun textWidth(text: String, size: Float): Float = textWidth(text, fontForLineHeight(size))

private fun textWidth(text: String, font: java.awt.Font): Float =
    if (text.isEmpty()) 0f else font.createGlyphVector(textContext, text).logicalBounds.width.toFloat()

/**
 * Greedy word wrap to [maxW]; a word wider than a line is broken by characters. At most [MAX_CAPTION_LINES] lines, the
 * last one ending in an ellipsis when text was cut.
 */
internal fun wrap(raw: String, maxW: Float, size: Float): List<String> {
    val font = fontForLineHeight(size)
    val text = drawable(raw, font)
    val lines = ArrayList<String>()
    var line = ""
    for (word in text.split(' ', '\t', '\n', '\r', '\u000b', '\u000c').filter { it.isNotEmpty() }) {
        val candidate = if (line.isEmpty()) word else "$line $word"
        if (textWidth(candidate, font) <= maxW) {
            line = candidate
            continue
        }
        if (line.isNotEmpty()) {
            lines += line
            line = ""
        }
        // The word alone: break it if it is still too wide.
        word.codePoints().forEach { cp ->
            val next = line + String(Character.toChars(cp))
            if (line.isNotEmpty() && textWidth(next, font) > maxW) {
                lines += line
                line = String(Character.toChars(cp))
            } else {
                line = next
            }
        }
    }
    if (line.isNotEmpty()) lines += line
    if (lines.size > MAX_CAPTION_LINES) {
        while (lines.size > MAX_CAPTION_LINES) lines.removeLast()
        var last = lines.removeLast()
        while (last.isNotEmpty() && textWidth("$last…", font) > maxW) last = last.substring(0, last.offsetByCodePoints(last.length, -1))
        lines += "$last…"
    }
    if (lines.isEmpty()) lines += ""
    return lines
}
