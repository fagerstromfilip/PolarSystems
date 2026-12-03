package net.polarsystems.site

import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.aside
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.nav
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.summary
import kotlinx.html.UL
import kotlinx.html.ul
import kotlinx.html.unsafe
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.webui.CSS_PATH
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.renderPage
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

val SITES = setOf("www", "docs", "get")

internal val tr = Translator(Resources.NAMES + Resources.WEB_NAMES)
internal fun t(key: String) = tr.t(Locale.EN, key)

private class Page(val path: String, val title: String, val rendered: Rendered, val entry: NavEntry? = null)

private fun htmlPath(mdPath: String) = mdPath.removeSuffix(".md") + ".html"
private fun href(mdPath: String) = "/" + htmlPath(mdPath)

/**
 * Builds [site] from the Markdown in [src] into [out]. Returns the warnings; the caller fails on any.
 * With [baseUrl] and [accountUrl] the footer carries the theme links (they return to the page's own URL).
 * The docs site follows `SUMMARY.md`; the others render every `.md` file in [src].
 */
fun buildSite(site: String, src: Path, out: Path, baseUrl: String?, accountUrl: String? = null): List<String> {
    val warnings = mutableListOf<String>()
    Files.createDirectories(out)
    copyAssets(src, out)
    val pages = if (site == "docs") docsPages(src, warnings) else plainPages(src)
    val s = if (site == "get") Site.GET else if (site == "docs") Site.DOCS else Site.WWW

    val summary = if (site == "docs") parseSummary(src.resolve("SUMMARY.md").toFile().readText()) else emptyList()
    val sequence = pages.mapNotNull { it.entry }
    fun meta(title: String, path: String) = PageMeta(
        s, title, accountBase = accountUrl?.trimEnd('/'),
        pageUrl = baseUrl?.let { it.trimEnd('/') + "/" + path.removeSuffix("index.html") },
    )
    for (page in pages) {
        val html = renderPage(meta(page.title, page.path), tr) {
            if (site == "docs") docsBody(page, summary, sequence) else article { unsafe { +page.rendered.html } }
        }
        write(out, page.path, html)
    }
    // mdBook also serves the first chapter as the site root.
    val first = pages.firstOrNull()
    if (first != null && pages.none { it.path == "index.html" } && '/' !in first.path) {
        write(out, "index.html", Files.readString(out.resolve(first.path)))
    }
    write(out, "404.html", renderPage(meta(t("web-common-notfound-title"), ""), tr) {
        article {
            p { +t("web-common-notfound-text") }
            p { a(href = "/") { +t("web-common-notfound-home") } }
        }
    })
    val css = Page::class.java.getResourceAsStream(CSS_PATH)
        ?: error("polar-web-ui resource $CSS_PATH is missing")
    css.use { write(out, CSS_PATH.removePrefix("/"), it.readBytes().toString(Charsets.UTF_8)) }

    if (site == "docs") {
        write(out, "search-index.json", searchIndexJson(pages.map {
            SearchEntry(it.path, it.title, it.rendered.headings.map { h -> h.text }, it.rendered.text)
        }))
    }
    if (baseUrl != null) {
        val base = baseUrl.trimEnd('/')
        val urls = pages.joinToString("") { "<url><loc>${xml("$base/${it.path}")}</loc></url>\n" }
        write(out, "sitemap.xml", """<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
$urls</urlset>
""")
    }
    warnings += checkLinks(out)
    return warnings
}

/** Copies every non-Markdown file (images and the like) so pages can link to them. SUMMARY.md is not output. */
private fun copyAssets(src: Path, out: Path) {
    val root = src.toAbsolutePath().normalize()
    val outRoot = out.toAbsolutePath().normalize()
    // Collect first, and skip the output directory itself, which may live inside src.
    val files = Files.walk(root).use { s ->
        s.filter { it.isRegularFile() && it.extension != "md" && !it.startsWith(outRoot) }.toList()
    }
    for (f in files) {
        val target = outRoot.resolve(f.relativeTo(root).toString())
        Files.createDirectories(target.parent)
        Files.copy(f, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun write(out: Path, rel: String, text: String) {
    val target = out.resolve(rel)
    Files.createDirectories(target.parent)
    Files.writeString(target, text)
}

private fun titleOf(r: Rendered, fallback: String) = r.headings.firstOrNull { it.level == 1 }?.text ?: fallback

private fun docsPages(src: Path, warnings: MutableList<String>): List<Page> {
    val entries = flatten(parseSummary(src.resolve("SUMMARY.md").toFile().readText()))
    val root = src.toAbsolutePath().normalize()
    return entries.mapNotNull { e ->
        val file = root.resolve(e.path!!).normalize()
        if (!file.startsWith(root) || !file.isRegularFile()) {
            warnings += "SUMMARY.md: missing file ${e.path}"
            null
        } else {
            val r = renderDocument(file.toFile().readText())
            Page(htmlPath(e.path), titleOf(r, e.title), r, e)
        }
    }
}

private fun plainPages(src: Path): List<Page> {
    val root = src.toAbsolutePath().normalize()
    val files = Files.walk(root).use { s ->
        s.filter { it.isRegularFile() && it.extension == "md" && it.fileName.toString() != "SUMMARY.md" }.sorted().toList()
    }
    return files.map { f ->
        val rel = f.relativeTo(root).toString()
        val r = renderDocument(f.toFile().readText())
        Page(htmlPath(rel), titleOf(r, rel), r)
    }
}

private fun contains(e: NavEntry, path: String): Boolean = e.path == path || e.children.any { contains(it, path) }

private fun UL.navEntry(e: NavEntry, current: String) {
    li {
        val link = e.path
        if (e.children.isEmpty()) {
            if (link != null) a(href = href(link)) {
                if (link == current) attributes["aria-current"] = "page"
                +e.title
            } else span("draft") { +e.title }
        } else {
            details {
                if (contains(e, current)) attributes["open"] = ""
                summary { +e.title }
                ul {
                    // A link must not sit inside <summary> (nested interactive), so the section's own page is the first item.
                    if (link != null) li {
                        a(href = href(link)) {
                            if (link == current) attributes["aria-current"] = "page"
                            +e.title
                        }
                    }
                    e.children.forEach { navEntry(it, current) }
                }
            }
        }
    }
}

private fun FlowContent.docsBody(page: Page, summary: List<NavEntry>, sequence: List<NavEntry>) {
    val current = page.entry!!.path!!
    div("wide docs-layout") {
        aside("docs-side") {
            form(action = "/search", method = FormMethod.get, classes = "docs-search") {
                attributes["role"] = "search"
                label { attributes["for"] = "docs-q"; +t("web-common-docs-search-label") }
                input(type = InputType.search, name = "q") { id = "docs-q"; attributes["maxlength"] = "200" }
                input(type = InputType.submit) { value = t("web-common-docs-search-button") }
            }
            nav("docs-nav") {
                attributes["aria-label"] = t("web-common-docs-nav-label")
                val loose = summary.filter { !it.isPart }
                if (loose.isNotEmpty()) ul { loose.forEach { navEntry(it, current) } }
                summary.filter { it.isPart }.forEach { part ->
                    h2("docs-part") { +part.title }
                    ul { part.children.forEach { navEntry(it, current) } }
                }
            }
        }
        article("docs-content") {
            unsafe { +page.rendered.html }
            val toc = page.rendered.headings.filter { it.level in 2..3 }
            if (toc.isNotEmpty()) nav("docs-toc") {
                attributes["aria-label"] = t("web-common-docs-toc-label")
                p("docs-toc-title") { +t("web-common-docs-toc-label") }
                ul { toc.forEach { h -> li { a(href = "#${h.id}") { +h.text } } } }
            }
            val i = sequence.indexOfFirst { it.path == current }
            nav("docs-pager") {
                attributes["aria-label"] = t("web-common-docs-pager-label")
                sequence.getOrNull(i - 1)?.let { prev ->
                    a(href = href(prev.path!!), classes = "prev") { +"${t("web-common-docs-prev")}: ${prev.title}" }
                }
                sequence.getOrNull(i + 1)?.let { next ->
                    a(href = href(next.path!!), classes = "next") { +"${t("web-common-docs-next")}: ${next.title}" }
                }
            }
        }
    }
}
