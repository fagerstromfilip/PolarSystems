package net.polarsystems.web.docs

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.ButtonType
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.WebLog
import net.polarsystems.web.account.Pages
import net.polarsystems.web.account.limit
import net.polarsystems.web.account.rateIp
import net.polarsystems.web.account.respondLimited
import net.polarsystems.web.account.respondPage
import net.polarsystems.web.http.hostRoute
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.webui.NavItem
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.renderPage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

const val MAX_QUERY = 100
const val MAX_HITS = 20
private const val RECHECK_MS = 60_000L
private const val SNIPPET_CHARS = 160
private val WHITESPACE = Regex("\\s+")
private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
private val SAFE_PATH = Regex("[A-Za-z0-9._#-][A-Za-z0-9._/#-]{0,299}")

class Hit(val path: String, val title: String, val snippet: String)

private class Indexed(val path: String, val title: String, val text: String, val titleLc: String, val headingsLc: String, val textLc: String)

/**
 * Search over the docs build's `search-index.json` (a list of `path`, `title`, `headings`, `text`). The file is read at
 * start and again when its modification time changes, checked at most once a minute. A missing or broken file keeps the
 * index that was loaded before (empty at first), so a bad deploy never takes the pages down.
 */
class DocsSearch(private val indexPath: Path, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var docs: List<Indexed> = emptyList()
    @Volatile private var loadedMtime: FileTime? = null
    @Volatile private var checkedAt = clock()

    init {
        reload()
    }

    private val lock = Any()

    private fun reload() {
        try {
            val mtime = Files.getLastModifiedTime(indexPath)
            if (mtime == loadedMtime) return
            val parsed = Json.parseToJsonElement(Files.readString(indexPath)).jsonArray.mapNotNull { e ->
                val o = e.jsonObject
                val path = o["path"]?.jsonPrimitive?.content ?: return@mapNotNull null
                if (!SAFE_PATH.matches(path)) return@mapNotNull null
                val title = o["title"]?.jsonPrimitive?.content.orEmpty()
                val headings = (o["headings"] as? JsonArray)?.joinToString("\n") { it.jsonPrimitive.content }.orEmpty()
                val text = o["text"]?.jsonPrimitive?.content.orEmpty()
                Indexed(path, title, text, title.lowercase(), headings.lowercase(), text.lowercase())
            }
            docs = parsed
            loadedMtime = mtime
        } catch (_: Exception) {
            WebLog.error("docs-index-unreadable")
        }
    }

    private fun fresh(): List<Indexed> {
        val now = clock()
        if (now - checkedAt < RECHECK_MS) return docs
        return synchronized(lock) { // one caller checks and reloads; the others wait and see its result
            if (now - checkedAt >= RECHECK_MS) {
                checkedAt = now
                reload()
            }
            docs
        }
    }

    /** Every term must occur somewhere in a page; title hits count 5, heading hits 3, text hits 1. Best first, at most [limit]. */
    fun search(q: String, limit: Int = MAX_HITS): List<Hit> {
        val terms = q.take(MAX_QUERY).lowercase().split(SPLIT).filter { it.isNotEmpty() }.distinct()
        if (terms.isEmpty()) return emptyList()
        return fresh().mapNotNull { d ->
            var score = 0
            for (t in terms) {
                val s = (if (t in d.titleLc) 5 else 0) + (if (t in d.headingsLc) 3 else 0) + (if (t in d.textLc) 1 else 0)
                if (s == 0) return@mapNotNull null
                score += s
            }
            score to d
        }.sortedWith(compareByDescending<Pair<Int, Indexed>> { it.first }.thenBy { it.second.path })
            .take(limit).map { (_, d) -> Hit(d.path, d.title, snippet(d, terms)) }
    }

    /** A window of the page text around the first term found in it (else its start). Plain text: the page escapes it. */
    private fun snippet(d: Indexed, terms: List<String>): String {
        val at = terms.map { d.textLc.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
        // `lowercase()` can change the length (U+0130), so the offset is only a hint: clamp it into the original text.
        val from = (at - SNIPPET_CHARS / 4).coerceIn(0, d.text.length)
        val raw = d.text.substring(from, minOf(d.text.length, from + SNIPPET_CHARS))
        return raw.replace(WHITESPACE, " ").trim()
    }
}

private fun searchPage(tr: Translator, q: String, hits: List<Hit>?): String {
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-dash-search-$key", args)
    return renderPage(PageMeta(Site.DOCS, t("title"), nav = listOf(NavItem(tr.t(Locale.EN, "web-common-site-docs"), "/"))), tr) {
        article {
            h1 { +t("title") }
            form(action = "/search", method = FormMethod.get, classes = "formcard card") {
                div("field") {
                    label { attributes["for"] = "f-q"; +t("label") }
                    input(type = InputType.search, name = "q") {
                        id = "f-q"; value = q; attributes["maxlength"] = MAX_QUERY.toString(); attributes["autocomplete"] = "off"
                    }
                }
                button(type = ButtonType.submit, classes = "btn btn-primary") { +t("submit") }
            }
            when {
                hits == null -> p { +t("empty") }
                hits.isEmpty() -> p { +t("none", mapOf("query" to q)) }
                else -> {
                    p { +t("count", mapOf("count" to hits.size, "query" to q)) }
                    ul {
                        hits.forEach { h ->
                            li {
                                a(href = "/" + h.path) { +h.title }
                                p { +h.snippet }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** `GET /search?q=` on the docs host, when `[hosts] docs` and `[server] docs_index` are set; every other host gets 404. */
fun Route.searchRoutes(deps: Deps) {
    val search = deps.docsSearch ?: return
    hostRoute(Site.DOCS) {
        get("/search") {
            deps.limit(ActionClass.GENERAL, "search:ip:${deps.rateIp(call)}", Rules.generalIp)?.let {
                return@get call.respondLimited(Pages(deps.tr), it)
            }
            val q = call.request.queryParameters["q"].orEmpty().take(MAX_QUERY)
            val hits = if (q.isBlank()) null else search.search(q)
            call.respondPage(searchPage(deps.tr, q, hits), HttpStatusCode.OK)
        }
    }
}
