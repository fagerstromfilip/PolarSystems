package net.polarsystems.polarbot.moderation

const val AUDIT_REASON_MAX = 512
const val EMBED_FIELD_MAX = 1024

private const val ELLIPSIS = "…"

/** Rust `char::is_whitespace` (Unicode White_Space), which differs from Kotlin's `isWhitespace` (e.g. U+0085, U+001C..U+001F). */
fun isRustWhitespace(cp: Int): Boolean = when (cp) {
    in 0x09..0x0D, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
    else -> false
}

/** Rust `str::trim`. */
fun rustTrim(s: String): String {
    var start = 0
    while (start < s.length) {
        val cp = s.codePointAt(start)
        if (!isRustWhitespace(cp)) break
        start += Character.charCount(cp)
    }
    var end = s.length
    while (end > start) {
        val cp = s.codePointBefore(end)
        if (!isRustWhitespace(cp)) break
        end -= Character.charCount(cp)
    }
    return s.substring(start, end)
}

/**
 * Counts Unicode scalar values (Rust `char`); when cutting, the result (including the trailing `…`) is at most [max]
 * of them. Never splits a surrogate pair. `max == 0` gives "".
 *
 * Counts code points like Rust, but JDA validates UTF-16 length. For BMP text the two agree; astral text (emoji) can
 * exceed JDA's limit, so values handed to JDA also go through [fitUtf16].
 */
fun truncateChars(s: String, max: Int): String {
    if (s.codePointCount(0, s.length) <= max) return s
    if (max == 0) return ""
    val cut = s.offsetByCodePoints(0, max - 1)
    return s.substring(0, cut) + ELLIPSIS
}

/** `"{name}: {reason}"` or `"{name}"`, truncated to [AUDIT_REASON_MAX]. A blank reason counts as no reason. */
fun auditReason(moderatorName: String, reason: String?): String {
    val r = reason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }
    val full = if (r != null) "$moderatorName: $r" else moderatorName
    return truncateChars(full, AUDIT_REASON_MAX)
}

/** Cuts [s] to at most [max] UTF-16 units (JDA's length unit) with a trailing `…`, never splitting a surrogate pair. */
fun fitUtf16(s: String, max: Int): String {
    if (s.length <= max) return s
    var end = max - 1
    if (end > 0 && Character.isHighSurrogate(s[end - 1])) end--
    return s.substring(0, maxOf(end, 0)) + ELLIPSIS
}

/**
 * [s] as an inline code span of at most [max] UTF-16 units: markdown, links and mentions inside a code span are not
 * live. Line breaks become spaces and backticks become apostrophes (they would end the span).
 */
fun inlineCode(s: String, max: Int): String {
    val flat = s.replace(Regex("\\s+"), " ").replace('`', '\'').trim()
    return "`" + fitUtf16(flat, max - 2) + "`"
}
