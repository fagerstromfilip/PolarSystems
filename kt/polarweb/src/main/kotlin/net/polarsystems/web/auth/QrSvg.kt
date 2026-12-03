package net.polarsystems.web.auth

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

private const val QUIET = 4
private const val PIXELS = 200

/**
 * A QR code as an inline `<svg>` of two `<path>` elements (white ground, black modules, one run per row piece). No
 * style attribute, no script, no external reference. [text] is encoded with error correction M and a 4-module quiet zone.
 */
fun qrSvg(text: String, label: String = "QR code"): String {
    val m = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0),
    )
    val n = m.width
    val total = n + 2 * QUIET
    val d = StringBuilder()
    for (y in 0 until m.height) {
        var x = 0
        while (x < n) {
            if (!m[x, y]) { x++; continue }
            val start = x
            while (x < n && m[x, y]) x++
            d.append("M${start + QUIET} ${y + QUIET}h${x - start}v1h-${x - start}z")
        }
    }
    val esc = label.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $total $total\" width=\"$PIXELS\" height=\"$PIXELS\" " +
        "role=\"img\" aria-label=\"$esc\" shape-rendering=\"crispEdges\">" +
        "<path fill=\"#fff\" d=\"M0 0h${total}v${total}h-${total}z\"/><path fill=\"#000\" d=\"$d\"/></svg>"
}
