package net.polarsystems.proto

// A small JSON reader and writer with serde_json's rules, so the Kotlin hub accepts and produces exactly what the Rust
// one does: RFC 8259 grammar only (no BOM, comments or single quotes), at most 128 levels of nesting, raw control
// characters and lone surrogates in strings are errors, duplicate keys keep the last value, numbers keep their text so
// integer and float are told apart as serde does. The writer escapes only `"`, `\` and control characters.

/** A parsed JSON value. Objects keep the first position of a key and its last value. */
sealed interface JValue {
    data class Obj(val fields: LinkedHashMap<String, JValue>) : JValue
    data class Arr(val items: List<JValue>) : JValue
    data class Str(val value: String) : JValue
    /** [raw] is the number as written. */
    data class Num(val raw: String) : JValue
    data class Bool(val value: Boolean) : JValue
    data object Null : JValue
}

class JsonSyntaxException(message: String) : Exception(message)

/** serde_json's default recursion limit. */
private const val MAX_DEPTH = 128

private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
private val INTEGER = Regex("-?(0|[1-9][0-9]*)")

/** The number as an exact integer, or `null` when serde would read it as a float (fraction, exponent, `-0`, or beyond the u64/i64 range). */
internal fun JValue.Num.integer(): java.math.BigInteger? {
    if (!INTEGER.matches(raw) || raw == "-0") return null
    val v = raw.toBigInteger()
    return if (v < I64_MIN || v > U64_MAX) null else v
}

private val U64_MAX = java.math.BigInteger("18446744073709551615")
private val I64_MIN = java.math.BigInteger.valueOf(Long.MIN_VALUE)

fun parseJson(text: String): JValue = Parser(text).run {
    val v = value(0)
    skipWs()
    if (pos != text.length) fail("trailing characters")
    v
}

private class Parser(val s: String) {
    var pos = 0

    fun fail(what: String): Nothing = throw JsonSyntaxException("$what at character $pos")

    fun skipWs() {
        while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) pos++
    }

    fun value(depth: Int): JValue {
        skipWs()
        if (pos >= s.length) fail("EOF while parsing a value")
        return when (val c = s[pos]) {
            '{' -> obj(depth + 1)
            '[' -> arr(depth + 1)
            '"' -> JValue.Str(string())
            't' -> literal("true", JValue.Bool(true))
            'f' -> literal("false", JValue.Bool(false))
            'n' -> literal("null", JValue.Null)
            else -> if (c == '-' || c in '0'..'9') number() else fail("expected value")
        }
    }

    fun literal(word: String, v: JValue): JValue {
        if (!s.startsWith(word, pos)) fail("expected value")
        pos += word.length
        return v
    }

    fun number(): JValue {
        val start = pos
        while (pos < s.length && (s[pos] in '0'..'9' || s[pos] in "+-.eE")) pos++
        val raw = s.substring(start, pos)
        if (!NUMBER.matches(raw)) fail("invalid number")
        return JValue.Num(raw)
    }

    fun obj(depth: Int): JValue {
        if (depth > MAX_DEPTH) fail("recursion limit exceeded")
        pos++
        val m = LinkedHashMap<String, JValue>()
        skipWs()
        if (pos < s.length && s[pos] == '}') { pos++; return JValue.Obj(m) }
        while (true) {
            skipWs()
            if (pos >= s.length || s[pos] != '"') fail("key must be a string")
            val k = string()
            skipWs()
            if (pos >= s.length || s[pos] != ':') fail("expected `:`")
            pos++
            m[k] = value(depth)
            skipWs()
            if (pos >= s.length) fail("EOF while parsing an object")
            when (s[pos++]) {
                ',' -> continue
                '}' -> return JValue.Obj(m)
                else -> fail("expected `,` or `}`")
            }
        }
    }

    fun arr(depth: Int): JValue {
        if (depth > MAX_DEPTH) fail("recursion limit exceeded")
        pos++
        val items = ArrayList<JValue>()
        skipWs()
        if (pos < s.length && s[pos] == ']') { pos++; return JValue.Arr(items) }
        while (true) {
            items += value(depth)
            skipWs()
            if (pos >= s.length) fail("EOF while parsing a list")
            when (s[pos++]) {
                ',' -> continue
                ']' -> return JValue.Arr(items)
                else -> fail("expected `,` or `]`")
            }
        }
    }

    fun hex4(): Int {
        if (pos + 4 > s.length) fail("EOF while parsing a string")
        var v = 0
        repeat(4) {
            val d = Character.digit(s[pos++], 16)
            if (d < 0) fail("invalid escape")
            v = v * 16 + d
        }
        return v
    }

    fun string(): String {
        pos++
        val b = StringBuilder()
        while (true) {
            if (pos >= s.length) fail("EOF while parsing a string")
            val c = s[pos++]
            when {
                c == '"' -> return b.toString()
                c == '\\' -> {
                    if (pos >= s.length) fail("EOF while parsing a string")
                    when (s[pos++]) {
                        '"' -> b.append('"')
                        '\\' -> b.append('\\')
                        '/' -> b.append('/')
                        'b' -> b.append('\b')
                        'f' -> b.append('\u000C')
                        'n' -> b.append('\n')
                        'r' -> b.append('\r')
                        't' -> b.append('\t')
                        'u' -> {
                            val u = hex4()
                            when {
                                u in 0xD800..0xDBFF -> {
                                    if (!s.startsWith("\\u", pos)) fail("lone leading surrogate in hex escape")
                                    pos += 2
                                    val lo = hex4()
                                    if (lo !in 0xDC00..0xDFFF) fail("lone leading surrogate in hex escape")
                                    b.append(u.toChar()).append(lo.toChar())
                                }
                                u in 0xDC00..0xDFFF -> fail("lone trailing surrogate in hex escape")
                                else -> b.append(u.toChar())
                            }
                        }
                        else -> fail("invalid escape")
                    }
                }
                c < ' ' -> fail("control character (\\u0000-\\u001F) found while parsing a string")
                Character.isSurrogate(c) -> {
                    // Raw surrogates only arrive as a valid pair from valid UTF-8 input.
                    if (Character.isHighSurrogate(c) && pos < s.length && Character.isLowSurrogate(s[pos])) {
                        b.append(c).append(s[pos++])
                    } else {
                        fail("invalid unicode")
                    }
                }
                else -> b.append(c)
            }
        }
    }
}

/** serde_json's string escaping. */
fun StringBuilder.jsonString(s: String): StringBuilder {
    append('"')
    for (c in s) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            else -> if (c < ' ') append("\\u").append(String.format("%04x", c.code)) else append(c)
        }
    }
    return append('"')
}

/** Compact JSON (`serde_json::to_string`), fields in the order given. */
fun JValue.compact(): String = StringBuilder().also { it.writeCompact(this) }.toString()

private fun StringBuilder.writeCompact(v: JValue) {
    when (v) {
        is JValue.Obj -> {
            append('{')
            v.fields.entries.forEachIndexed { i, (k, x) ->
                if (i > 0) append(',')
                jsonString(k).append(':')
                writeCompact(x)
            }
            append('}')
        }
        is JValue.Arr -> {
            append('[')
            v.items.forEachIndexed { i, x -> if (i > 0) append(','); writeCompact(x) }
            append(']')
        }
        is JValue.Str -> jsonString(v.value)
        is JValue.Num -> append(v.raw)
        is JValue.Bool -> append(v.value)
        JValue.Null -> append("null")
    }
}

/** `serde_json::to_string_pretty` of a `Value` (object keys sorted, two-space indent). */
fun JValue.prettySorted(): String = StringBuilder().also { it.writePretty(this, 0) }.toString()

private fun StringBuilder.writePretty(v: JValue, indent: Int) {
    fun pad(n: Int) { repeat(n) { append("  ") } }
    when (v) {
        is JValue.Obj -> {
            if (v.fields.isEmpty()) { append("{}"); return }
            append("{\n")
            v.fields.entries.sortedBy { it.key }.forEachIndexed { i, (k, x) ->
                if (i > 0) append(",\n")
                pad(indent + 1)
                jsonString(k).append(": ")
                writePretty(x, indent + 1)
            }
            append('\n'); pad(indent); append('}')
        }
        is JValue.Arr -> {
            if (v.items.isEmpty()) { append("[]"); return }
            append("[\n")
            v.items.forEachIndexed { i, x ->
                if (i > 0) append(",\n")
                pad(indent + 1)
                writePretty(x, indent + 1)
            }
            append('\n'); pad(indent); append(']')
        }
        else -> writeCompact(v)
    }
}

/** Builders for writing. */
fun obj(vararg fields: Pair<String, JValue?>): JValue.Obj =
    JValue.Obj(LinkedHashMap<String, JValue>().also { m -> fields.forEach { (k, v) -> if (v != null) m[k] = v } })

fun str(s: String) = JValue.Str(s)
fun dbl(d: Double) = JValue.Num(d.toString())
fun num(n: Long) = JValue.Num(n.toString())
fun unum(n: ULong) = JValue.Num(n.toString())
fun bool(b: Boolean) = JValue.Bool(b)
fun arr(items: List<JValue>) = JValue.Arr(items)
