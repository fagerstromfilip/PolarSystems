package net.polarsystems.site

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

private val HREF = Regex("""(?<![\w-])(?:href|src)="([^"]*)"""")
private val ID = Regex("""\bid="([^"]*)"""")
private val EXTERNAL = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*:|//)""")

private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")

/** Reports broken internal links and anchors in the built HTML files. Each message names the page. */
fun checkLinks(outDirArg: Path): List<String> {
    val outDir = outDirArg.toAbsolutePath().normalize()
    val pages = Files.walk(outDir).use { s -> s.filter { it.isRegularFile() && it.extension == "html" }.toList() }
    val idCache = HashMap<Path, Set<String>>()
    fun idsOf(p: Path) = idCache.getOrPut(p) { ID.findAll(p.readText()).map { unescape(it.groupValues[1]) }.toSet() }
    val problems = mutableListOf<String>()
    for (page in pages.sorted()) {
        val rel = page.relativeTo(outDir).toString()
        for (m in HREF.findAll(page.readText())) {
            val href = unescape(m.groupValues[1])
            if (EXTERNAL.containsMatchIn(href)) continue
            val path = href.substringBefore('#').substringBefore('?')
            val fragment = if ('#' in href) href.substringAfter('#') else null
            val target = when {
                path.isEmpty() -> page
                path.startsWith("/") -> outDir.resolve(path.removePrefix("/").ifEmpty { "index.html" })
                else -> page.parent.resolve(path)
            }.normalize().let { if (it.toString().endsWith("/") || Files.isDirectory(it)) it.resolve("index.html") else it }
            if (!target.startsWith(outDir) || !target.isRegularFile()) {
                problems += "$rel: broken link '$href'"
            } else if (!fragment.isNullOrEmpty() && target.extension == "html" && fragment !in idsOf(target)) {
                problems += "$rel: broken anchor '$href'"
            }
        }
    }
    return problems
}
