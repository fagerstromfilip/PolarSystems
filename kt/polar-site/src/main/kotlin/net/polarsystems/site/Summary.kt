package net.polarsystems.site

/**
 * One entry of an mdBook `SUMMARY.md`. A part heading ([isPart]) has no [path] and holds the list items under it.
 * A draft chapter (`[Title]()`) has a null [path] and gets no page.
 */
data class NavEntry(
    val title: String,
    val path: String?,
    val children: List<NavEntry> = emptyList(),
    val isPart: Boolean = false,
)

private val ITEM = Regex("""^(\s*)[-*]\s+\[(.*)]\((.*)\)\s*$""")
private val PREFIX = Regex("""^\[(.*)]\((.*)\)\s*$""")

private class Node(val title: String, val path: String?, val isPart: Boolean, val indent: Int) {
    val children = mutableListOf<Node>()
    fun freeze(): NavEntry = NavEntry(title, path, children.map { it.freeze() }, isPart)
}

/** Parses the mdBook `SUMMARY.md` format: part headings, nested lists and draft entries. */
fun parseSummary(md: String): List<NavEntry> {
    val top = mutableListOf<Node>()
    var part: Node? = null
    val stack = ArrayDeque<Node>() // open list items, shallowest first
    var sawTitle = false
    for (line in md.lines()) {
        when {
            line.startsWith("# ") -> {
                if (!sawTitle && line.removePrefix("# ").trim().equals("Summary", ignoreCase = true)) {
                    sawTitle = true
                    continue
                }
                sawTitle = true
                part = Node(line.removePrefix("# ").trim(), null, true, -1).also { top += it }
                stack.clear()
            }
            ITEM.matches(line) -> {
                val (indent, title, path) = ITEM.matchEntire(line)!!.destructured
                val node = Node(title, path.ifBlank { null }, false, indent.length)
                while (stack.isNotEmpty() && stack.last().indent >= node.indent) stack.removeLast()
                (stack.lastOrNull()?.children ?: part?.children ?: top).add(node)
                stack.addLast(node)
            }
            PREFIX.matches(line) -> {
                val (title, path) = PREFIX.matchEntire(line)!!.destructured
                top += Node(title, path.ifBlank { null }, false, 0)
            }
        }
    }
    return top.map { it.freeze() }
}

/** All chapters that have a page, in reading order. */
fun flatten(entries: List<NavEntry>): List<NavEntry> =
    entries.flatMap { (if (it.path != null) listOf(it) else emptyList()) + flatten(it.children) }
