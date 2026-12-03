package net.polarsystems.web.auth

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QrSvgTest {
    private val text = "otpauth://totp/PolarSystems:ann@example.org?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=PolarSystems"

    @Test fun `only paths, no style, no script, no external reference`() {
        val svg = qrSvg(text)
        assertFalse("style=" in svg || "<script" in svg || "href" in svg || "http://" in svg.replace("http://www.w3.org/2000/svg", ""))
        assertEquals(2, Regex("<path ").findAll(svg).count())
        assertTrue(Regex("<(?!/?(svg|path)\\b)[a-z]+").findAll(svg).none())
    }

    @Test fun `decodes back with the ZXing reader`() {
        val svg = qrSvg(text)
        val view = Regex("""viewBox="0 0 (\d+) (\d+)"""").find(svg)!!.groupValues[1].toInt()
        val scale = 4
        val size = view * scale
        val pixels = IntArray(size * size) { 0xFFFFFF }
        val d = Regex("""fill="#000" d="([^"]*)"""").find(svg)!!.groupValues[1]
        for (m in Regex("""M(\d+) (\d+)h(\d+)v1h-\d+z""").findAll(d)) {
            val (x, y, len) = m.destructured.toList().map { it.toInt() }
            for (dy in 0 until scale) for (dx in 0 until len * scale) pixels[(y * scale + dy) * size + x * scale + dx] = 0x000000
        }
        val result = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels))))
        assertEquals(text, result.text)
    }
}
