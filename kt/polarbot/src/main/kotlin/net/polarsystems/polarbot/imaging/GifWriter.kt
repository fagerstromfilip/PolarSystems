package net.polarsystems.polarbot.imaging

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import javax.imageio.stream.MemoryCacheImageOutputStream

private const val GIF_METADATA = "javax_imageio_gif_image_1.0"

/**
 * [count] frames (all the same size, opaque; [frameAt] makes them one at a time, so they need not all be in memory) as
 * a GIF that loops forever. Frame `i` is shown for `delayMs(i)` ms (GIF timing is in 10 ms steps). The ImageIO writer reduces each RGB frame to its own 256-colour palette. [beforeFrame] runs before
 * each frame, so a caller can stop the work (it throws).
 */
internal fun encodeGif(count: Int, delayMs: (Int) -> Int, frameAt: (Int) -> BufferedImage, beforeFrame: () -> Unit = {}): ByteArray {
    require(count > 0)
    ImageIO.setUseCache(false)
    val writer = ImageIO.getImageWritersByFormatName("gif").asSequence().firstOrNull() ?: throw ImagingException.Encode()
    val bytes = ByteArrayOutputStream()
    try {
        MemoryCacheImageOutputStream(bytes).use { out ->
            writer.output = out
            writer.prepareWriteSequence(null)
            for (i in 0 until count) {
                beforeFrame()
                val frame = frameAt(i)
                val meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(frame), null)
                val root = meta.getAsTree(GIF_METADATA) as IIOMetadataNode
                graphicControl(root).apply {
                    setAttribute("disposalMethod", "none")
                    setAttribute("userInputFlag", "FALSE")
                    setAttribute("transparentColorFlag", "FALSE")
                    setAttribute("delayTime", ((delayMs(i) + 5) / 10).coerceIn(0, 65535).toString())
                    setAttribute("transparentColorIndex", "0")
                }
                if (i == 0) {
                    // NETSCAPE2.0: loop count 0 = forever.
                    val app = IIOMetadataNode("ApplicationExtension").apply {
                        setAttribute("applicationID", "NETSCAPE")
                        setAttribute("authenticationCode", "2.0")
                        userObject = byteArrayOf(1, 0, 0)
                    }
                    root.appendChild(IIOMetadataNode("ApplicationExtensions").apply { appendChild(app) })
                }
                meta.setFromTree(GIF_METADATA, root)
                writer.writeToSequence(IIOImage(frame, null, meta), null)
            }
            writer.endWriteSequence()
        }
    } catch (e: ImagingException) {
        throw e
    } catch (e: Exception) {
        throw ImagingException.Encode()
    } finally {
        writer.dispose()
    }
    return bytes.toByteArray()
}

private fun graphicControl(root: IIOMetadataNode): IIOMetadataNode {
    val existing = root.getElementsByTagName("GraphicControlExtension")
    if (existing.length > 0) return existing.item(0) as IIOMetadataNode
    return IIOMetadataNode("GraphicControlExtension").also { root.appendChild(it) }
}
