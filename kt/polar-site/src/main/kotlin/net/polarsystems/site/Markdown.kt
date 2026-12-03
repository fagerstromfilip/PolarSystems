package net.polarsystems.site

import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Code
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.AttributeProvider
import org.commonmark.renderer.html.HtmlRenderer
import org.commonmark.renderer.text.TextContentRenderer
import java.util.IdentityHashMap

data class PageHeading(val level: Int, val id: String, val text: String)

/** A rendered Markdown page: the HTML, its headings (in order) and its plain text (for search). */
class Rendered(val html: String, val headings: List<PageHeading>, val text: String)

private val extensions = listOf(TablesExtension.create())
private val parser = Parser.builder().extensions(extensions).build()

private fun textOf(node: Node): String {
    val sb = StringBuilder()
    node.accept(object : AbstractVisitor() {
        override fun visit(text: Text) { sb.append(text.literal) }
        override fun visit(code: Code) { sb.append(code.literal) }
    })
    return sb.toString().trim()
}

/** Lowercase, letters, digits, `-` and `_` only, spaces become `-`. */
fun slug(s: String): String =
    s.lowercase().filter { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }
        .trim().replace(' ', '-').ifEmpty { "section" }

private fun isRelative(dest: String) =
    !dest.startsWith("//") && !Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""").containsMatchIn(dest)

/** Browsers drop tabs, newlines and leading control characters inside a URL, so check the same form. */
private fun allowedUrl(dest: String, schemes: Set<String>): Boolean {
    val d = dest.filter { !it.isWhitespace() && !it.isISOControl() }
    if (d.startsWith("//")) return false
    val scheme = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*):""").find(d)?.groupValues?.get(1)?.lowercase()
    return scheme == null || scheme in schemes
}

fun renderDocument(md: String): Rendered {
    val doc = parser.parse(md)
    val ids = IdentityHashMap<Node, String>()
    val headings = mutableListOf<PageHeading>()
    val used = HashMap<String, Int>()
    doc.accept(object : AbstractVisitor() {
        override fun visit(heading: org.commonmark.node.Heading) {
            val text = textOf(heading)
            val base = slug(text)
            val n = used.merge(base, 1, Int::plus)!!
            val id = if (n == 1) base else "$base-${n - 1}"
            ids[heading] = id
            headings += PageHeading(heading.level, id, text)
            visitChildren(heading)
        }
    })
    val attrs = AttributeProvider { node, _, map ->
        when (node) {
            is org.commonmark.node.Heading -> ids[node]?.let { map["id"] = it }
            is Image -> if (!allowedUrl(node.destination, setOf("http", "https"))) map["src"] = ""
            is Link -> {
                val dest = node.destination
                map.remove("rel")
                if (!allowedUrl(dest, setOf("http", "https", "mailto"))) {
                    map["href"] = ""
                } else if (dest.startsWith("http://") || dest.startsWith("https://")) {
                    map["rel"] = "noopener noreferrer"
                } else if (isRelative(dest)) {
                    val path = dest.substringBefore('#')
                    if (path.endsWith(".md")) {
                        map["href"] = path.removeSuffix(".md") + ".html" +
                            (if ('#' in dest) "#" + dest.substringAfter('#') else "")
                    }
                }
            }
        }
    }
    val html = HtmlRenderer.builder()
        .extensions(extensions)
        .escapeHtml(true)
        .sanitizeUrls(true)
        .attributeProviderFactory { attrs }
        .build().render(doc)
    val text = TextContentRenderer.builder().build().render(doc).replace(Regex("""\s+"""), " ").trim()
    return Rendered(html, headings, text)
}

/** Markdown to HTML. Raw HTML in the source is escaped, never passed through. */
fun renderMarkdown(md: String): String = renderDocument(md).html
