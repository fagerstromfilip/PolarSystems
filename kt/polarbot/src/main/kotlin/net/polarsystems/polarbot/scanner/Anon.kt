package net.polarsystems.polarbot.scanner

import net.polarsystems.polarbot.moderation.isRustWhitespace
import net.polarsystems.polarbot.moderation.rustTrim
import java.util.Locale

/**
 * Text that went through [Anon.anonymize]. Only [Anon.anonymize] constructs it, so storage that takes this type can
 * never be handed raw message text by mistake (ruling R3-7).
 */
@JvmInline
value class AnonymizedText private constructor(val value: String) {
    companion object {
        /** Wraps text that is anonymised already. Opt-in only: [Anon.anonymize] and tests that need a stored value. */
        @AnonOnly
        internal fun wrap(value: String) = AnonymizedText(value)
    }
}

/** Marks the one way to build an [AnonymizedText] directly; using it needs an explicit `@OptIn`. */
@RequiresOptIn("Only Anon.anonymize may build AnonymizedText", level = RequiresOptIn.Level.ERROR)
annotation class AnonOnly

/**
 * Anonymization of training texts (port of `scanner/anon.rs`).
 *
 * A single left-to-right pass over Unicode scalar values: at each position the first matching rule wins and its output
 * is never scanned again, so a placeholder like `[user]` can't be re-matched by a later rule (e.g. a member literally
 * named "user").
 */
@OptIn(AnonOnly::class)
object Anon {
    /** Hosts whose whole path is an invite code. */
    private val INVITE_HOSTS = setOf("discord.gg", "dsc.gg", "discord.io", "discord.me")

    /** Hosts whose `/invite/<code>` path is an invite. */
    private val INVITE_PATH_HOSTS = setOf("discord.com", "discordapp.com")

    /**
     * Known names shorter than this (in scalar values, after trimming) are ignored: a one-letter nickname would
     * otherwise erase every "a" or "I" in the text.
     */
    private const val MIN_NAME_CHARS = 2

    /**
     * Replaces `<@…>` -> `[user]`, `<@&…>` -> `[role]`, `<#…>` -> `[channel]`, 17-20 digit ids -> `[id]`,
     * [knownNames] (usernames, nicknames) -> `[name]`, invite codes -> `[invite]`, URL paths -> `[path]` (domain kept)
     * and email addresses -> `[email]`. Pure.
     */
    fun anonymize(text: String, knownNames: List<String>): AnonymizedText {
        val chars = text.codePoints().toArray()
        val names = prepareNames(knownNames)
        val out = StringBuilder(text.length)
        var i = 0
        while (i < chars.size) {
            val atWordStart = i == 0 || !isWordGlue(chars[i - 1])
            val mention = mention(chars, i)
            if (mention != null) {
                out.append(mention.second)
                i += mention.first
                continue
            }
            val email = if (atWordStart) email(chars, i) else null
            if (email != null) {
                out.append("[email]")
                i += email
                continue
            }
            val url = if (atWordStart) url(chars, i, names, out) else null
            if (url != null) {
                i += url
                continue
            }
            val name = nameAt(chars, i, names)
            if (name != null) {
                out.append("[name]")
                i += name
            } else if (isAsciiDigit(chars[i])) {
                var len = 0
                while (i + len < chars.size && isAsciiDigit(chars[i + len])) len++
                if (len in 17..20) out.append("[id]") else for (k in 0 until len) out.appendCodePoint(chars[i + k])
                i += len
            } else {
                out.appendCodePoint(chars[i])
                i++
            }
        }
        return AnonymizedText.wrap(out.toString())
    }

    /** Lowercased names, longest first, without blanks and too-short names. */
    private fun prepareNames(knownNames: List<String>): List<IntArray> {
        val names = knownNames
            .map { rustTrim(it) }
            .filter { it.codePointCount(0, it.length) >= MIN_NAME_CHARS }
            .map { n -> n.codePoints().map(::fold).toArray() }
            .sortedByDescending { it.size } // stable, like Rust's sort_by_key(Reverse(len))
        // Vec::dedup: consecutive duplicates only.
        val out = ArrayList<IntArray>()
        for (n in names) if (out.isEmpty() || !out.last().contentEquals(n)) out.add(n)
        return out
    }

    /** Simple per-char case fold (keeps the char count, so positions stay aligned): Rust `to_lowercase` if it is one char. */
    private fun fold(c: Int): Int {
        val lower = String(Character.toChars(c)).lowercase(Locale.ROOT)
        return if (lower.codePointCount(0, lower.length) == 1) lower.codePointAt(0) else c
    }

    private fun isAsciiDigit(c: Int) = c in '0'.code..'9'.code

    private fun isAsciiAlnum(c: Int) = isAsciiDigit(c) || c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code

    /** Rust `char::is_alphanumeric`: Alphabetic or any Number (Nd, Nl, No). */
    private fun isAlphanumeric(c: Int): Boolean = Character.isAlphabetic(c) || isNumeric(c)

    private fun isNumeric(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
        else -> false
    }

    private fun lowerAscii(c: Int): Int = if (c in 'A'.code..'Z'.code) c + 32 else c

    /** Chars that continue a word, an email local part or a host: a URL or email only starts where the previous char is not one of these. */
    private fun isWordGlue(c: Int): Boolean =
        isAlphanumeric(c) || c == '.'.code || c == '-'.code || c == '_'.code || c == '@'.code ||
            c == '%'.code || c == '+'.code || c == '/'.code || c == ':'.code

    private fun isNameBoundary(c: Int?): Boolean = c == null || !(isAlphanumeric(c) || c == '_'.code)

    /** A known name at [i], on word boundaries (where the name itself starts/ends with a word char). */
    private fun nameAt(chars: IntArray, i: Int, names: List<IntArray>): Int? {
        for (name in names) {
            val end = i + name.size
            if (end > chars.size) continue
            var same = true
            for (k in name.indices) {
                if (fold(chars[i + k]) != name[k]) {
                    same = false
                    break
                }
            }
            if (!same) continue
            val firstIsWord = name.first().let { isAlphanumeric(it) || it == '_'.code }
            val lastIsWord = name.last().let { isAlphanumeric(it) || it == '_'.code }
            val beforeOk = !firstIsWord || i == 0 || isNameBoundary(chars[i - 1])
            val afterOk = !lastIsWord || isNameBoundary(chars.getOrNull(end))
            if (beforeOk && afterOk) return name.size
        }
        return null
    }

    /** `<@id>`, `<@!id>`, `<@&id>` or `<#id>`; (length in scalar values, placeholder). */
    private fun mention(s: IntArray, i: Int): Pair<Int, String>? {
        fun at(k: Int) = s.getOrElse(i + k) { -1 }
        val (prefix, placeholder) = when {
            at(0) == '<'.code && at(1) == '@'.code && at(2) == '&'.code -> 3 to "[role]"
            at(0) == '<'.code && at(1) == '@'.code && at(2) == '!'.code -> 3 to "[user]"
            at(0) == '<'.code && at(1) == '@'.code -> 2 to "[user]"
            at(0) == '<'.code && at(1) == '#'.code -> 2 to "[channel]"
            else -> return null
        }
        var digits = 0
        while (isAsciiDigit(at(prefix + digits))) digits++
        return if (digits > 0 && at(prefix + digits) == '>'.code) (prefix + digits + 1) to placeholder else null
    }

    /** `local@host.tld`; returns its length in chars. */
    private fun email(s: IntArray, i: Int): Int? {
        var local = 0
        while (i + local < s.size && s[i + local].let { isAsciiAlnum(it) || it == '.'.code || it == '_'.code || it == '%'.code || it == '+'.code || it == '-'.code }) local++
        if (local == 0 || s.getOrNull(i + local) != '@'.code) return null
        val hostStart = i + local + 1
        val host = hostLen(s, hostStart, s.size)
        if (host <= 0) return null
        return if (hasTld(String(s, hostStart, host))) local + 1 + host else null
    }

    /** Length of a host name (letters, digits, `-`, `.`) in `s[from, end)` without a trailing dot. */
    private fun hostLen(s: IntArray, from: Int, end: Int): Int {
        var len = 0
        while (from + len < end && s[from + len].let { isAlphanumeric(it) || it == '-'.code || it == '.'.code }) len++
        while (len > 0 && s[from + len - 1] == '.'.code) len--
        if (from < end && (s[from] == '-'.code || s[from] == '.'.code)) return 0
        return len
    }

    /** Has at least two labels and an alphabetic (or punycode) top-level label of at least 2 chars. */
    private fun hasTld(host: String): Boolean {
        val dot = host.lastIndexOf('.')
        if (dot < 0) return false
        val rest = host.substring(0, dot)
        val tld = host.substring(dot + 1)
        return rest.isNotEmpty() && !rest.endsWith('.') &&
            (tld.startsWith("xn--") || (tld.codePointCount(0, tld.length) >= 2 && tld.codePoints().allMatch { Character.isAlphabetic(it) }))
    }

    /** Chars that end a URL path (besides whitespace). */
    private fun endsUrl(c: Int): Boolean = isRustWhitespace(c) || when (c) {
        '<'.code, '>'.code, '"'.code, '\''.code, '`'.code, '('.code, ')'.code, '['.code, ']'.code, '{'.code, '}'.code, '|'.code, '\\'.code -> true
        else -> false
    }

    private fun isAuthorityEnd(c: Int) = c == '/'.code || c == '?'.code || c == '#'.code

    private fun appendRange(out: StringBuilder, s: IntArray, from: Int, to: Int) {
        for (k in from until to) out.appendCodePoint(s[k])
    }

    /**
     * A URL with an `http(s)://` scheme, or a schemeless `host.tld`, starting at [base]. Writes the anonymized URL
     * (scheme and host kept, host labels equal to a known name -> `[name]`, path/query/fragment -> `[path]` or
     * `[invite]`) to [out] and returns the consumed length.
     */
    private fun url(s: IntArray, base: Int, names: List<IntArray>, out: StringBuilder): Int? {
        val len = s.size - base
        fun c(k: Int) = s[base + k]
        val scheme = listOf("https://", "http://").firstNotNullOfOrNull { p ->
            if (len >= p.length && p.indices.all { lowerAscii(c(it)) == p[it].code }) p.length else null
        }
        val start = scheme ?: 0
        // Authority: everything up to the path; may hold userinfo (`name@`, replaced by `[name]@`) and a port.
        var authority = 0
        while (start + authority < len && !endsUrl(c(start + authority)) && !isAuthorityEnd(c(start + authority))) authority++

        val hostStart: Int
        val host: Int
        if (scheme != null) {
            val authStart = start
            val authEnd = start + authority
            var at = 0
            for (k in authEnd - 1 downTo authStart) {
                if (c(k) == '@'.code) {
                    at = k - authStart + 1
                    break
                }
            }
            val h = hostLen(s, base + authStart + at, base + authEnd)
            if (h == 0) return null
            hostStart = start + at
            host = h
        } else {
            val h = hostLen(s, base, base + authority)
            if (h == 0 || !hasTld(String(s, base, h))) return null
            hostStart = 0
            host = h
        }
        // Port (digits only) right after the host.
        var end = hostStart + host
        if (end < len && c(end) == ':'.code) {
            var port = 0
            while (end + 1 + port < len && isAsciiDigit(c(end + 1 + port))) port++
            if (port > 0) end += 1 + port
        }
        if (scheme == null && end != authority) {
            // `word.word:stuff` etc.; not a URL we understand.
            if (end < len && !endsUrl(c(end)) && !isAuthorityEnd(c(end))) return null
        }
        val hostLower = buildString { for (k in hostStart until hostStart + host) appendCodePoint(lowerAscii(c(k))) }

        // Path, query and fragment, without trailing sentence punctuation.
        var rest = 0
        while (end + rest < len && !endsUrl(c(end + rest))) rest++
        while (rest > 0 && c(end + rest - 1).let { it == '.'.code || it == ','.code || it == ';'.code || it == ':'.code || it == '!'.code || it == '?'.code }) rest--

        // Userinfo (`name@` before the host) may be a user name: `https://[name]@host`.
        appendRange(out, s, base, base + start)
        if (hostStart > start) out.append("[name]@")
        pushHost(out, s, base + hostStart, base + hostStart + host, names)
        appendRange(out, s, base + hostStart + host, base + end)
        if (rest > 1 || (rest > 0 && c(end) != '/'.code)) {
            val bare = hostLower.removePrefix("www.")
            val invitePath = "/invite/"
            if (bare in INVITE_HOSTS) {
                out.append("/[invite]")
            } else if (bare in INVITE_PATH_HOSTS && rest > invitePath.length &&
                invitePath.indices.all { lowerAscii(c(end + it)) == invitePath[it].code }
            ) {
                out.append("/invite/[invite]")
            } else {
                out.append("/[path]")
            }
        } else {
            appendRange(out, s, base + end, base + end + rest)
        }
        return end + rest
    }

    /** Writes a host, replacing labels that equal a known name (e.g. `alice.example.com`). */
    private fun pushHost(out: StringBuilder, s: IntArray, from: Int, to: Int, names: List<IntArray>) {
        var labelStart = from
        var n = 0
        while (true) {
            var labelEnd = labelStart
            while (labelEnd < to && s[labelEnd] != '.'.code) labelEnd++
            if (n > 0) out.append('.')
            val folded = IntArray(labelEnd - labelStart) { fold(s[labelStart + it]) }
            if (names.any { it.contentEquals(folded) }) out.append("[name]") else appendRange(out, s, labelStart, labelEnd)
            if (labelEnd >= to) break
            labelStart = labelEnd + 1
            n++
        }
    }
}
