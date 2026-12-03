package net.polarsystems.scan

/**
 * Port of the URL-finding part of the Rust `linkify` crate (0.10.0), the subset `polar-scan` uses:
 * `LinkFinder::new().kinds(&[LinkKind::Url]).url_must_have_scheme(false)`. The e-mail scanner is not
 * ported (the scanner never asks for e-mail links). Offsets are UTF-16 indices into the text where
 * Rust uses byte offsets; every comparison in the algorithm is relative, so the results match.
 */
object Linkify {
    /** A URL candidate: `text.substring(start, end)`. */
    data class Match(val start: Int, val end: Int)

    /**
     * Finds URLs in [text], left to right, without overlap. With [mustHaveScheme] false, schemeless
     * domains such as `example.org/path` are found too. [iri] allows non-ASCII characters (RFC 3987).
     */
    fun findUrls(text: String, mustHaveScheme: Boolean = false, iri: Boolean = true): List<Match> =
        findUrlSequence(text, mustHaveScheme, iri).toList()

    /** Like [findUrls], but lazy: scanning continues only as far as the consumer pulls. */
    fun findUrlSequence(text: String, mustHaveScheme: Boolean = false, iri: Boolean = true): Sequence<Match> = sequence {
        var rewind = 0
        while (true) {
            val found = nextLink(text, rewind, mustHaveScheme, iri) ?: break
            yield(Match(found.first, found.second))
            rewind = found.second
        }
    }

    /** Port of `Links::next` on the text from `base` on (the slice after the previous link); absolute range. */
    private fun nextLink(s: String, base: Int, mustHaveScheme: Boolean, iri: Boolean): Pair<Int, Int>? {
        var findFrom = base
        while (true) {
            val i = if (mustHaveScheme) {
                s.indexOf(':', findFrom)
            } else {
                val colon = s.indexOf(':', findFrom)
                val dot = s.indexOf('.', findFrom)
                if (colon < 0) dot else if (dot < 0) colon else minOf(colon, dot)
            }
            if (i < 0) return null
            val range = if (s[i] == ':') scanUrl(s, base, i, iri) else scanDomain(s, base, i, iri)
            if (range != null) return range
            // The scanner found nothing here, but there may be more trigger characters later.
            findFrom = i + 1
        }
    }

    private const val MIN_URL_LENGTH = 4

    private fun isQuote(c: Int) = c == '\''.code || c == '"'.code

    /** `UrlScanner::scan`: starts at a ':' that must be followed by `//`. [base] is where the scanned slice starts. */
    private fun scanUrl(s: String, base: Int, separator: Int, iri: Boolean): Pair<Int, Int>? {
        if (separator == base) return null
        if (!s.startsWith("://", separator)) return null
        val afterSeparator = separator + 3
        if (afterSeparator >= s.length) return null

        val (start, quote) = findSchemeStart(s, base, separator)
        if (start == null) return null
        val requireHost = schemeRequiresHost(s.substring(start, separator))

        val authority = findAuthorityEnd(s, afterSeparator, true, requireHost, true, iri)
        val afterAuthority = authority.first ?: return null
        val end = findUrlEnd(s, afterSeparator + afterAuthority, quote, iri)
        if (afterAuthority == 0 && end == 0) return null
        return start to (afterSeparator + afterAuthority + end)
    }

    /** `DomainScanner::scan`: starts at a '.', for schemeless domains. */
    private fun scanDomain(s: String, base: Int, separator: Int, iri: Boolean): Pair<Int, Int>? {
        if (separator == base || !utf8LengthAtLeast(s, base, MIN_URL_LENGTH)) return null
        val (start, quote) = findDomainStart(s, base, separator, iri)
        if (start == null) return null
        val authority = findAuthorityEnd(s, start, false, true, true, iri)
        val domainEnd = authority.first ?: return null
        if (authority.second == null) return null
        val end = findUrlEnd(s, start + domainEnd, quote, iri)
        return start to (start + domainEnd + end)
    }

    /** True if `s[from..]` is at least [n] UTF-8 bytes long. */
    private fun utf8LengthAtLeast(s: String, from: Int, n: Int): Boolean {
        if (s.length - from >= n) return true // every UTF-16 unit is at least one byte
        var bytes = 0
        var i = from
        while (i < s.length) {
            val cp = s.codePointAt(i)
            bytes += when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            i += Character.charCount(cp)
        }
        return bytes >= n
    }

    /** Find the start of a scheme, e.g. from `https://`: `s[..separator]` scanned backwards. */
    private fun findSchemeStart(s: String, base: Int, separator: Int): Pair<Int?, Int?> {
        var first: Int? = null
        var special: Int? = null
        var quote: Int? = null
        var i = separator
        while (i > base) {
            val c = s.codePointBefore(i)
            i -= Character.charCount(c)
            if ((c >= 'a'.code && c <= 'z'.code) || (c >= 'A'.code && c <= 'Z'.code)) {
                first = i
            } else if (c >= '0'.code && c <= '9'.code) {
                special = i
            } else if (c == '+'.code || c == '-'.code || c == '.'.code) {
                // allowed inside a scheme
            } else if (c == '@'.code) {
                return null to null
            } else if (isQuote(c)) {
                // A quote before the scheme: stop there (https://github.com/robinst/linkify/issues/20).
                quote = c
                break
            } else {
                break
            }
        }
        // We don't want to extract "abc://foo" out of "1abc://foo".
        if (first != null && special != null) {
            if (first > base && first - 1 == special) return null to quote
        }
        return first to quote
    }

    /** Whether a scheme requires an authority that looks like a host (domain or IP address). */
    private fun schemeRequiresHost(scheme: String) = scheme == "https" || scheme == "http" || scheme == "ftp" || scheme == "ssh"

    /** Find the start of a plain domain, scanning `s[..separator]` backwards (`blog.` starts at `b`). */
    private fun findDomainStart(s: String, base: Int, separator: Int, iri: Boolean): Pair<Int?, Int?> {
        var first: Int? = null
        var quote: Int? = null
        var i = separator
        while (i > base) {
            val c = s.codePointBefore(i)
            i -= Character.charCount(c)
            if ((c >= 'a'.code && c <= 'z'.code) || (c >= 'A'.code && c <= 'Z'.code) || (c >= '0'.code && c <= '9'.code)) {
                first = i
            } else if (c >= 0x80 && iri) {
                first = i
            } else if (c == '/'.code) {
                return null to null
            } else if (c == '@'.code) {
                return null to null
            } else if (c == '.'.code) {
                return null to null
            } else if (c == '-'.code) {
                if (first == null) return null to null // a label can't end with '-'
                first = i
            } else if (isQuote(c)) {
                quote = c
                break
            } else {
                break
            }
        }
        if (first != null && s.startsWith("-", first)) return null to null // a label can't start with '-'
        return first to quote
    }

    /**
     * Find the end of a URL after its authority. `s` starts at the `/` or `?` that follows; the result
     * is the length of the URL part (never absent in practice).
     */
    private fun findUrlEnd(s: String, from: Int, quote: Int?, iri: Boolean): Int {
        var round = 0
        var square = 0
        var curly = 0
        var singleQuote = false
        var previousCanBeLast = true
        var end = 0

        if (!s.startsWith("/", from) && !s.startsWith("?", from)) return 0

        var i = 0
        while (from + i < s.length) {
            val c = s.codePointAt(from + i)
            val len = Character.charCount(c)
            val canBeLast: Boolean
            when {
                c in 0x00..0x1F || c == ' '.code || c == '|'.code || c == '"'.code || c == '<'.code || c == '>'.code ||
                    c == '`'.code || c in 0x7F..0x9F -> break
                c == '?'.code || c == '!'.code || c == '.'.code || c == ','.code || c == ':'.code || c == ';'.code ||
                    c == '*'.code -> canBeLast = false
                c == '/'.code -> canBeLast = previousCanBeLast
                c == '('.code -> {
                    round += 1
                    canBeLast = false
                }
                c == ')'.code -> {
                    round -= 1
                    if (round < 0) break
                    canBeLast = true
                }
                c == '['.code -> {
                    square += 1
                    canBeLast = false
                }
                c == ']'.code -> {
                    square -= 1
                    if (square < 0) break
                    canBeLast = true
                }
                c == '{'.code -> {
                    curly += 1
                    canBeLast = false
                }
                c == '}'.code -> {
                    curly -= 1
                    if (curly < 0) break
                    canBeLast = true
                }
                quote != null && c == quote -> break
                c == '\''.code -> {
                    singleQuote = !singleQuote
                    canBeLast = !singleQuote // a single quote can only end a URL if there's an even number
                }
                c >= 0x80 && !iri -> canBeLast = false
                else -> canBeLast = true
            }
            if (canBeLast) end = i + len
            previousCanBeLast = canBeLast
            i += len
        }
        return end
    }

    /**
     * Port of `find_authority_end`: returns `(end, lastDot)` of the authority part of `s`
     * (`[userinfo@]host[:port]`), or `(null, null)` when `s` does not start with a valid one.
     */
    private fun findAuthorityEnd(
        s: String,
        from: Int,
        userinfoAllowedIn: Boolean,
        requireHost: Boolean,
        portAllowed: Boolean,
        iri: Boolean,
    ): Pair<Int?, Int?> {
        var userinfoAllowed = userinfoAllowedIn
        var end: Int? = 0
        var maybeLastDot: Int? = null
        var lastDot: Int? = null
        var numberDots = 0
        var dotAllowed = false
        var hyphenAllowed = false
        var allNumeric = true
        var maybeHost = true
        var hostEnded = false

        var i = 0
        loop@ while (from + i < s.length) {
            val c = s.codePointAt(from + i)
            val len = Character.charCount(c)
            val canBeLast: Boolean
            when {
                (c >= 'a'.code && c <= 'z'.code) || (c >= 'A'.code && c <= 'Z'.code) || c >= 0x80 -> {
                    if (!iri && c > 0x80) break@loop
                    // Can start or end a domain label, but not numeric.
                    dotAllowed = true
                    hyphenAllowed = true
                    lastDot = maybeLastDot
                    allNumeric = false
                    if (hostEnded) maybeHost = false
                    canBeLast = !requireHost || !hostEnded
                }
                c >= '0'.code && c <= '9'.code -> {
                    dotAllowed = true
                    hyphenAllowed = true
                    if (lastDot != maybeLastDot) {
                        lastDot = maybeLastDot
                        numberDots += 1
                    }
                    if (hostEnded) maybeHost = false
                    canBeLast = !requireHost || !hostEnded
                }
                c == '-'.code -> {
                    // A hyphen can't start a label (`a.-b.com`) or end one (`a.b-.com`).
                    if (!hyphenAllowed) maybeHost = false
                    dotAllowed = false
                    allNumeric = false
                    canBeLast = !requireHost
                }
                c == '.'.code -> {
                    if (!dotAllowed) hostEnded = true // a label can't be empty
                    dotAllowed = false
                    hyphenAllowed = false
                    maybeLastDot = i
                    canBeLast = false
                }
                c == '_'.code || c == '~'.code -> {
                    // Hostnames can't contain these and we don't want to treat them as delimiters.
                    maybeHost = false
                    canBeLast = false
                }
                c == '!'.code || c == '$'.code || c == '&'.code || c == '\''.code || c == '('.code || c == ')'.code ||
                    c == '*'.code || c == '+'.code || c == ','.code || c == ';'.code || c == '='.code -> {
                    // Can't be in hostnames, but we treat them as delimiters.
                    hostEnded = true
                    if (!userinfoAllowed && requireHost) break@loop
                    canBeLast = false
                }
                c == ':'.code -> {
                    if (!userinfoAllowed && !portAllowed) break@loop
                    // Don't advance the last dot when we get to port numbers.
                    maybeLastDot = lastDot
                    canBeLast = false
                }
                c == '@'.code -> {
                    if (!userinfoAllowed) return null to null // another '@' in a valid authority
                    // Everything before this was userinfo: reset our opinions about the host bits.
                    userinfoAllowed = false
                    maybeLastDot = null
                    lastDot = null
                    dotAllowed = false
                    hyphenAllowed = false
                    allNumeric = true
                    maybeHost = true
                    hostEnded = false
                    canBeLast = false
                }
                c == '/'.code -> {
                    if (!requireHost) end = i
                    break@loop
                }
                else -> break@loop
            }
            if (canBeLast) end = i + len
            i += len
        }

        if (requireHost) {
            if (maybeHost) {
                if (allNumeric) {
                    // For IPv4 addresses, require 4 numbers.
                    if (numberDots != 3) return null to null
                } else {
                    // Check that the TLD looks reasonable (avoids linking `abc@v1.1`).
                    val ld = lastDot
                    if (ld != null && !validTld(s, from + ld + 1)) return null to null
                }
                return end to lastDot
            }
            return null to null
        }
        return end to lastDot
    }

    /** At least two leading ASCII letters. */
    private fun validTld(s: String, from: Int): Boolean {
        var n = 0
        for (k in from until s.length) {
            val ch = s[k]
            if ((ch in 'a'..'z') || (ch in 'A'..'Z')) {
                n++
                if (n >= 2) return true
            } else {
                break
            }
        }
        return false
    }
}
