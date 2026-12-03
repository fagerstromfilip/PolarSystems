package net.polarsystems.site

import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.h1
import kotlinx.html.p
import net.polarsystems.webui.CSS_PATH
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.renderPage
import java.nio.file.Files
import java.nio.file.Path

/** Statuses nginx answers itself; each gets `<code>.html` in the errors directory. */
val ERROR_CODES = listOf(403, 404, 429, 500, 502, 503, 504)

/** nginx serves the stylesheet of these pages from the same alias, so they still look right when polarweb is down. */
const val ERRORS_CSS = "/_errors/polar.css"

/** Writes the error pages and their stylesheet into [out]. The theme links return to [homeUrl]. */
fun buildErrors(out: Path, accountUrl: String?, homeUrl: String = "https://polarsystems.net/") {
    Files.createDirectories(out)
    for (code in ERROR_CODES) {
        val key = if (code in setOf(403, 404, 429)) "web-error-$code" else "web-error-edge-$code"
        val meta = PageMeta(Site.WWW, t("$key-title"), accountBase = accountUrl?.trimEnd('/'), pageUrl = homeUrl)
        val html = renderPage(meta, tr) {
            article {
                h1 { +t("$key-title") }
                p { +t("$key-text") }
                p { a(href = "/") { +t("web-error-home") } }
            }
        }
        Files.writeString(out.resolve("$code.html"), html.replace("href=\"$CSS_PATH\"", "href=\"$ERRORS_CSS\""))
    }
    val css = object {}::class.java.getResourceAsStream(CSS_PATH) ?: error("polar-web-ui resource $CSS_PATH is missing")
    css.use { Files.write(out.resolve("polar.css"), it.readBytes()) }
}
