package net.polarsystems.i18n

/** A Fluent subset: messages, comments, placeables, string literals, message references, selects. */

sealed interface Element
data class Text(val value: String) : Element
data class Placeable(val expr: Expr) : Element

typealias Pattern = List<Element>

sealed interface Expr
data class VarRef(val name: String) : Expr
data class StrLit(val value: String) : Expr
data class NumLit(val raw: String) : Expr
data class MsgRef(val id: String) : Expr
data class Variant(val key: String, val keyIsNumber: Boolean, val value: Pattern)
data class Select(val selector: Expr, val variants: List<Variant>, val default: Int) : Expr

class FluentResource private constructor(val messages: Map<String, Pattern>) {
    companion object {
        /** Throws [IllegalArgumentException] with the file name and line on a syntax error. */
        fun parse(file: String, source: String): FluentResource {
            try {
                return FluentResource(Parser(source.replace("\r\n", "\n")).parseAll())
            } catch (e: ParseError) {
                throw IllegalArgumentException("invalid $file: ${e.message}", e)
            }
        }
    }
}

internal class ParseError(msg: String) : RuntimeException(msg)

private class Parser(private val s: String) {
    private var i = 0

    private fun line(): Int = s.substring(0, minOf(i, s.length)).count { it == '\n' } + 1
    private fun fail(msg: String): Nothing = throw ParseError("line ${line()}: $msg")
    private fun peek(): Char? = s.getOrNull(i)

    private fun isIdStart(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
    private fun isIdChar(c: Char) = isIdStart(c) || c in '0'..'9' || c == '-' || c == '_'

    private fun skipInline() { while (peek() == ' ') i++ }
    private fun skipBlank() { while (peek() == ' ' || peek() == '\n') i++ }

    private fun identifier(): String {
        val c = peek()
        if (c == null || !isIdStart(c)) fail("expected identifier")
        val start = i
        while (peek()?.let(::isIdChar) == true) i++
        return s.substring(start, i)
    }

    fun parseAll(): Map<String, Pattern> {
        val out = LinkedHashMap<String, Pattern>()
        while (i < s.length) {
            when (val c = peek()) {
                '\n' -> i++
                '#' -> skipLine()
                ' ' -> fail("unexpected indentation")
                '-' -> fail("terms are not supported")
                else -> {
                    if (c == null || !isIdStart(c)) fail("unexpected character '$c'")
                    val id = identifier()
                    skipInline()
                    if (peek() != '=') fail("expected '=' after $id")
                    i++
                    val pattern = pattern()
                    if (pattern.isEmpty()) fail("message $id has no value")
                    if (peek() == ' ' ) fail("unexpected content after $id")
                    if (out.put(id, pattern) != null) fail("duplicate id $id")
                    // pattern() stops before the newline (or EOF).
                }
            }
        }
        return out
    }

    private fun skipLine() { while (i < s.length && s[i] != '\n') i++ }

    private class Raw(val text: String, val isIndent: Boolean, val placeable: Expr? = null)

    /** Reads a pattern starting right after `=` or `]`. Stops before the terminating newline. */
    private fun pattern(): Pattern {
        val raw = ArrayList<Raw>()
        skipInline()
        while (true) {
            val c = peek() ?: break
            if (c == '{') {
                i++
                raw += Raw("", false, placeable())
            } else if (c == '}') {
                fail("unbalanced '}' in text")
            } else if (c == '\n') {
                val save = i
                var newlines = 0
                var j = i
                var spaces = 0
                // consume blank lines, then count the indent of the next non-blank line
                while (true) {
                    if (s.getOrNull(j) != '\n') break
                    newlines++
                    j++
                    spaces = 0
                    while (s.getOrNull(j) == ' ') { j++; spaces++ }
                    if (s.getOrNull(j) == '\n') continue
                    break
                }
                val next = s.getOrNull(j)
                if (next != null && next != '\n' && spaces > 0 && next !in "}.[*") {
                    i = j
                    raw += Raw("\n".repeat(newlines) + " ".repeat(spaces), true)
                } else {
                    i = save
                    break
                }
            } else {
                val start = i
                while (i < s.length && s[i] != '\n' && s[i] != '{' && s[i] != '}') i++
                raw += Raw(s.substring(start, i), false)
            }
        }
        return dedent(raw)
    }

    private fun dedent(raw: List<Raw>): Pattern {
        val minIndent = raw.filter { it.isIndent }.minOfOrNull { it.text.length - it.text.lastIndexOf('\n') - 1 } ?: 0
        val out = ArrayList<Element>()
        val sb = StringBuilder()
        fun flush() { if (sb.isNotEmpty()) { out += Text(sb.toString()); sb.clear() } }
        for ((idx, r) in raw.withIndex()) {
            when {
                r.placeable != null -> { flush(); out += Placeable(r.placeable) }
                r.isIndent -> {
                    val nl = r.text.lastIndexOf('\n') + 1
                    val extra = r.text.length - nl - minIndent
                    // a leading indent (value starts on the next line) contributes no newline
                    if (idx != 0) sb.append(r.text, 0, nl)
                    sb.append(" ".repeat(extra))
                }
                else -> sb.append(r.text)
            }
        }
        flush()
        // trailing whitespace of the last text element is dropped
        val last = out.lastOrNull()
        if (last is Text) {
            val t = last.value.trimEnd(' ', '\n')
            out.removeAt(out.lastIndex)
            if (t.isNotEmpty()) out += Text(t)
        }
        return out
    }

    private fun placeable(): Expr {
        skipBlank()
        val expr = inlineExpr()
        skipBlank()
        if (peek() == '-' && s.startsWith("->", i)) {
            i += 2
            skipBlank()
            val variants = ArrayList<Variant>()
            var default = -1
            while (peek() != '}') {
                var star = false
                if (peek() == '*') { star = true; i++ }
                if (peek() != '[') fail("expected variant key")
                i++
                skipInline()
                val start = i
                while (peek()?.let { it != ']' && it != '\n' } == true) i++
                if (peek() != ']') fail("unterminated variant key")
                val key = s.substring(start, i).trim()
                i++
                if (key.isEmpty()) fail("empty variant key")
                val isNum = key.matches(Regex("-?[0-9]+(\\.[0-9]+)?"))
                if (!isNum && !(isIdStart(key[0]) && key.all(::isIdChar))) fail("bad variant key '$key'")
                val value = pattern()
                if (value.isEmpty()) fail("variant [$key] has no value")
                if (star) {
                    if (default >= 0) fail("more than one default variant")
                    default = variants.size
                }
                variants += Variant(key, isNum, value)
                skipBlank()
                if (peek() == null) fail("unterminated select")
            }
            if (default < 0) fail("select without default variant")
            if (variants.isEmpty()) fail("select without variants")
            i++
            return Select(expr, variants, default)
        }
        if (peek() != '}') fail("expected '}'")
        i++
        return expr
    }

    private fun inlineExpr(): Expr {
        val c = peek() ?: fail("unexpected end of input in placeable")
        return when {
            c == '$' -> { i++; VarRef(identifier()) }
            c == '"' -> StrLit(stringLiteral())
            c in '0'..'9' || c == '-' -> {
                if (c == '-' && peek().let { s.getOrNull(i + 1)?.let(::isIdStart) == true }) fail("terms are not supported")
                val m = Regex("-?[0-9]+(\\.[0-9]+)?").matchAt(s, i) ?: fail("bad number")
                i += m.value.length
                NumLit(m.value)
            }
            isIdStart(c) -> {
                val id = identifier()
                if (peek() == '(' || peek() == '.') fail("functions and attributes are not supported")
                MsgRef(id)
            }
            else -> fail("unexpected '$c' in placeable")
        }
    }

    private fun stringLiteral(): String {
        i++ // opening quote
        val sb = StringBuilder()
        while (true) {
            val c = peek() ?: fail("unterminated string literal")
            if (c == '\n') fail("newline in string literal")
            i++
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    val e = peek() ?: fail("unterminated escape")
                    i++
                    when (e) {
                        '"', '\\' -> sb.append(e)
                        'u', 'U' -> {
                            val n = if (e == 'u') 4 else 6
                            val hex = s.substring(i, minOf(i + n, s.length))
                            if (hex.length != n || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) fail("bad unicode escape")
                            i += n
                            sb.appendCodePoint(hex.toInt(16))
                        }
                        else -> fail("unknown escape \\$e")
                    }
                }
                else -> sb.append(c)
            }
        }
    }
}

/** Resolves patterns with Fluent semantics (no Unicode isolation marks). */
class Formatter(val messages: Map<String, Pattern>) {
    fun format(id: String, args: Map<String, Any>): String {
        val sb = StringBuilder()
        pattern(messages.getValue(id), args, sb, 0)
        return sb.toString()
    }

    private fun pattern(p: Pattern, args: Map<String, Any>, sb: StringBuilder, depth: Int) {
        for (e in p) when (e) {
            is Text -> sb.append(e.value)
            is Placeable -> expr(e.expr, args, sb, depth)
        }
    }

    private fun expr(e: Expr, args: Map<String, Any>, sb: StringBuilder, depth: Int) {
        when (e) {
            is StrLit -> sb.append(e.value)
            is NumLit -> sb.append(numberToString(e.raw.toDouble()))
            is VarRef -> {
                val v = args[e.name]
                if (v == null) sb.append("{\$${e.name}}") else sb.append(valueToString(v))
            }
            is MsgRef -> {
                val target = messages[e.id]
                if (target == null || depth >= MAX_DEPTH) sb.append("{${e.id}}")
                else pattern(target, args, sb, depth + 1)
            }
            is Select -> {
                val v = variant(e, args)
                pattern(e.variants[v].value, args, sb, depth)
            }
        }
    }

    private fun variant(sel: Select, args: Map<String, Any>): Int {
        val selector: Any? = when (val x = sel.selector) {
            is VarRef -> args[x.name]
            is StrLit -> x.value
            is NumLit -> x.raw.toDouble()
            else -> null
        }
        if (selector == null) return sel.default
        if (selector is Number) {
            val n = selector.toDouble()
            for ((idx, v) in sel.variants.withIndex()) {
                if (v.keyIsNumber && v.key.toDouble() == n) return idx
            }
            val category = if (n == 1.0) "one" else "other"
            for ((idx, v) in sel.variants.withIndex()) {
                if (!v.keyIsNumber && v.key == category) return idx
            }
            return sel.default
        }
        val str = selector.toString()
        for ((idx, v) in sel.variants.withIndex()) {
            if (!v.keyIsNumber && v.key == str) return idx
        }
        return sel.default
    }

    private fun valueToString(v: Any): String = if (v is Number) numberToString(v.toDouble(), v) else v.toString()

    /** Fluent's default number formatting: integers without decimals, at most 3 fraction digits. */
    private fun numberToString(d: Double, original: Number? = null): String {
        if (original is Int || original is Long || original is Short || original is Byte) return original.toLong().toString()
        if (d == Math.rint(d) && !d.isInfinite()) return d.toLong().toString()
        return java.math.BigDecimal(d).setScale(3, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
    }

    private companion object { const val MAX_DEPTH = 32 }
}
