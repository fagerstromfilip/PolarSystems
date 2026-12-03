package net.polarsystems.manager

// `polarmanager help [topic]` and `polarmanager manual`: the role guides of the manual (docs/site/src/guide, copied into
// the jar at build time). The person at the shell runs the machine, so every topic is shown.

val HELP_TOPICS = listOf("player", "moderator", "admin", "owner")

private val LINK = Regex("""\[([^\]]*)]\([^)]*\)""")
private val RULE = Regex("""\s*\|[-| :]+\|\s*""")

/** Markdown to terminal text: no heading marks, links, backticks or emphasis; table rows become "a: b". */
fun plainText(md: String): String = md.lines().mapNotNull { raw ->
    val s = LINK.replace(raw, "$1").replace("`", "").replace("*", "")
    when {
        RULE.matches(s) -> null
        s.startsWith("|") -> s.trim().removePrefix("|").removeSuffix("|").split("|").joinToString(": ") { it.trim() }
        else -> s.replaceFirst(Regex("^#+\\s*"), "")
    }
}.filter { it.isNotBlank() }.joinToString("\n")

private fun guide(topic: String): String =
    plainText(object {}.javaClass.getResourceAsStream("/guide/$topic.md")?.use { String(it.readBytes()) } ?: "(guide missing)")

/** Text for `polarmanager help [topic]`, or null for an unknown topic. */
fun helpText(topic: String?): String? = when {
    topic == null -> "usage: polarmanager help <topic> | manual\n\ntopics: ${HELP_TOPICS.joinToString(", ")}\n\n$USAGE"
    topic in HELP_TOPICS -> guide(topic)
    else -> null
}

fun manualText(): String = HELP_TOPICS.joinToString("\n\n") { guide(it) }
