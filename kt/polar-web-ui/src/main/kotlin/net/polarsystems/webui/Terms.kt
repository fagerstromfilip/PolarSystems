package net.polarsystems.webui

import java.io.File
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlin.system.exitProcess

/** One banned-term rule from docs/style/terms.md. */
data class TermRule(val pattern: Regex, val use: String)

data class TermViolation(val file: String, val line: Int, val found: String, val use: String)

/**
 * The terminology checker. Rules live in fenced blocks of docs/style/terms.md, one per line:
 * `banned: <regex> -> use: <term>`. Matching is case-insensitive. Code spans and URLs are ignored.
 */
object Terms {
    private const val SEP = " -> use: "
    private val codeSpan = Regex("`[^`\n]*`")
    private val url = Regex("""(?:https?|ftp)://\S+|\bwww\.\S+""")

    fun load(termsMd: String): List<TermRule> {
        val rules = mutableListOf<TermRule>()
        var inFence = false
        termsMd.lines().forEachIndexed { i, raw ->
            val line = raw.trim()
            if (line.startsWith("```")) {
                inFence = !inFence
                return@forEachIndexed
            }
            if (!inFence || line.isEmpty()) return@forEachIndexed
            val at = i + 1
            require(line.startsWith("banned:")) { "terms line $at: expected 'banned: <regex> -> use: <term>'" }
            val body = line.removePrefix("banned:").trim()
            val cut = body.lastIndexOf(SEP)
            require(cut > 0) { "terms line $at: missing '$SEP'" }
            val regex = body.substring(0, cut).trim()
            val use = body.substring(cut + SEP.length).trim()
            require(regex.isNotEmpty() && use.isNotEmpty()) { "terms line $at: empty regex or term" }
            val compiled = try {
                Regex(regex, setOf(RegexOption.IGNORE_CASE))
            } catch (e: PatternSyntaxException) {
                throw IllegalArgumentException("terms line $at: bad regex: ${e.description}", e)
            }
            rules += TermRule(compiled, use)
        }
        return rules
    }

    fun check(rules: List<TermRule>, file: String, text: String): List<TermViolation> {
        val out = mutableListOf<TermViolation>()
        text.lines().forEachIndexed { i, line ->
            val visible = blank(blank(line, codeSpan), url)
            for (rule in rules) {
                for (m in rule.pattern.findAll(visible)) {
                    out += TermViolation(file, i + 1, line.substring(m.range), rule.use)
                }
            }
        }
        return out
    }

    /** Replaces matches with spaces of the same length, so columns and word boundaries stay put. */
    private fun blank(s: String, re: Regex): String =
        re.replace(s) { " ".repeat(it.value.length) }

    // ---- command line, used by the :polar-web-ui:checkTerms Gradle task ----

    private val kotlinLiteral = Regex("\"((?:[^\"\\\\\n]|\\\\.)*)\"")
    private val ftlKey = Regex("""^\s*(?:\.[\w-]+|-?[\w-]+)\s*=\s?""")
    private val ftlPlaceable = Regex("""\{[^}]*}""")

    /** Text a Fluent file shows to people: values only, without comments, keys or placeables. */
    internal fun ftlText(text: String): String = text.lines().joinToString("\n") { l ->
        if (l.trimStart().startsWith("#")) "" else ftlPlaceable.replace(ftlKey.replace(l, ""), "")
    }

    /** Markdown prose without fenced code blocks (their lines are kept blank so line numbers hold). */
    internal fun markdownText(text: String): String {
        var inFence = false
        return text.lines().joinToString("\n") { l ->
            if (l.trimStart().startsWith("```") || l.trimStart().startsWith("~~~")) {
                inFence = !inFence
                ""
            } else if (inFence) "" else l
        }
    }

    /** The contents of every "..." literal, each on the line where it starts; everything else is blank. */
    internal fun kotlinLiterals(text: String): String {
        val lines = MutableList(text.count { it == '\n' } + 1) { "" }
        for (m in kotlinLiteral.findAll(text)) {
            val line = text.substring(0, m.range.first).count { it == '\n' }
            lines[line] += m.groupValues[1] + " "
        }
        return lines.joinToString("\n")
    }

    private fun scan(root: File, dir: String, glob: String, prep: (String) -> String, rules: List<TermRule>): List<TermViolation> {
        val base = File(root, dir)
        if (!base.isDirectory) return emptyList()
        val matcher = base.toPath().fileSystem.getPathMatcher("glob:$glob")
        return base.walkTopDown().filter { it.isFile && matcher.matches(base.toPath().relativize(it.toPath())) }
            .sortedBy { it.path }
            .flatMap { check(rules, it.relativeTo(root).path, prep(it.readText())) }
            .toList()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "usage: <terms.md> <repo root>" }
        val rules = load(File(args[0]).readText())
        val root = File(args[1])
        val found = scan(root, "kt/polar-i18n/locales/en", "web-*.ftl", ::ftlText, rules) +
            scan(root, "site/www", "**.md", ::markdownText, rules) +
            scan(root, "docs/site/src", "**.md", ::markdownText, rules) +
            scan(root, "kt/polarweb/src/main", "**.kt", ::kotlinLiterals, rules)
        if (found.isEmpty()) {
            println("checkTerms: ${rules.size} rules, no banned terms.")
            return
        }
        found.forEach { System.err.println("${it.file}:${it.line}: '${it.found}' is not allowed, use '${it.use}'") }
        exitProcess(1)
    }
}
