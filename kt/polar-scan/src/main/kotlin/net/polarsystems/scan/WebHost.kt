package net.polarsystems.scan

import com.ibm.icu.text.IDNA
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** The host of a parsed http(s) URL, as `url::Url::host()` reports it. */
internal data class WebHost(
    /** Lowercase ASCII (punycode) domain without trailing dots, or the textual IP address. */
    val host: String,
    val isIp: Boolean,
)

/**
 * The part of the WHATWG URL parser (`url` crate 2.5) the scanner needs: [parseWebHost] returns the
 * host of an http or https URL, or null where `Url::parse` fails or the scheme is not a web scheme.
 * Domains go through UTS 46 (non-transitional, CheckHyphens off, CheckBidi, CheckJoiners, VerifyDnsLength
 * off) like `idna::domain_to_ascii_from_cow(.., AsciiDenyList::URL)`, using ICU4J.
 */
internal object WebHosts {
    private val uts46: IDNA = IDNA.getUTS46Instance(
        IDNA.CHECK_BIDI or IDNA.CHECK_CONTEXTJ or IDNA.NONTRANSITIONAL_TO_ASCII or IDNA.NONTRANSITIONAL_TO_UNICODE,
    )

    /** Errors UTS 46 reports that the WHATWG settings switch off (hyphens, empty labels, lengths). */
    private val ignoredErrors = setOf(
        IDNA.Error.EMPTY_LABEL,
        IDNA.Error.LABEL_TOO_LONG,
        IDNA.Error.DOMAIN_NAME_TOO_LONG,
        IDNA.Error.LEADING_HYPHEN,
        IDNA.Error.TRAILING_HYPHEN,
        IDNA.Error.HYPHEN_3_4,
    )

    /** ASCII the URL deny list rejects in a domain: C0 controls, space, DEL and `%#/:<>?@[\]^|`. */
    private fun isDeniedAscii(c: Char): Boolean =
        c.code <= 0x20 || c.code == 0x7F || c in "%#/:<>?@[\\]^|"

    /** UTS 46 ToASCII as the URL parser uses it; null on any error. */
    fun domainToAscii(domain: String): String? {
        val info = IDNA.Info()
        val out = StringBuilder()
        uts46.nameToASCII(domain, out, info)
        if (info.errors.any { it !in ignoredErrors }) return null
        val s = out.toString()
        if (s.any { isDeniedAscii(it) }) return null
        if (s.any { it.code >= 0x80 }) return null
        return s
    }

    /** `idna::domain_to_unicode(host).0`: the Unicode form; errors show up as U+FFFD like in `idna`. */
    fun domainToUnicode(domain: String): String {
        val info = IDNA.Info()
        val out = StringBuilder()
        uts46.nameToUnicode(domain, out, info)
        return out.toString()
    }

    private fun isC0OrSpace(c: Char) = c.code <= 0x20

    /** Parses [raw] like `Url::parse(raw)` and returns the host when the scheme is http or https. */
    fun parseWebHost(raw: String): WebHost? {
        // Leading and trailing C0 control and space are trimmed, tab and newlines vanish everywhere.
        val input = raw.trim(::isC0OrSpace).filter { it != '\t' && it != '\n' && it != '\r' }

        // Scheme.
        if (input.isEmpty() || !(input[0] in 'a'..'z' || input[0] in 'A'..'Z')) return null
        var i = 0
        val scheme = StringBuilder()
        while (true) {
            if (i >= input.length) return null // EOF before ':'
            val c = input[i++]
            when {
                c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '-' || c == '.' -> scheme.append(c)
                c in 'A'..'Z' -> scheme.append(c.lowercaseChar())
                c == ':' -> break
                else -> return null
            }
        }
        if (scheme.toString() != "http" && scheme.toString() != "https") return null

        // Special authority: any number of slashes or backslashes.
        while (i < input.length && (input[i] == '/' || input[i] == '\\')) i++
        var rest = input.substring(i)

        // Userinfo: everything up to the last '@' before the first '/', '?', '#' or '\'.
        var lastAt = -1
        for ((idx, c) in rest.withIndex()) {
            if (c == '@') {
                lastAt = idx
            } else if (c == '/' || c == '?' || c == '#' || c == '\\') {
                break
            }
        }
        if (lastAt >= 0) {
            rest = rest.substring(lastAt + 1)
            if (lastAt == 0) {
                val next = rest.firstOrNull()
                if (next == '/' || next == '?' || next == '#' || next == '\\') return null
            }
        }

        // Host: up to ':' (outside brackets), '\', '/', '?' or '#'.
        var insideBrackets = false
        var hostEnd = rest.length
        for ((idx, c) in rest.withIndex()) {
            if ((c == ':' && !insideBrackets) || c == '\\' || c == '/' || c == '?' || c == '#') {
                hostEnd = idx
                break
            }
            if (c == '[') insideBrackets = true else if (c == ']') insideBrackets = false
        }
        val hostStr = rest.substring(0, hostEnd)
        if (hostStr.isEmpty()) return null
        val host = parseHost(hostStr) ?: return null

        // Port.
        var p = hostEnd
        if (p < rest.length && rest[p] == ':') {
            p++
            var port = 0L
            while (p < rest.length) {
                val c = rest[p]
                if (c in '0'..'9') {
                    port = port * 10 + (c - '0')
                    if (port > 65535) return null
                } else if (c == '/' || c == '\\' || c == '?' || c == '#') {
                    break
                } else {
                    return null
                }
                p++
            }
        }

        val text = if (host.isIp) host.host else host.host.trimEnd('.').lowercase(java.util.Locale.ROOT)
        if (text.isEmpty()) return null
        return WebHost(text, host.isIp)
    }

    /** `Host::parse`: a bracketed IPv6 address, an IPv4 address or a domain. */
    private fun parseHost(input: String): WebHost? {
        if (input.startsWith("[")) {
            if (!input.endsWith("]")) return null
            val v6 = parseIpv6(input.substring(1, input.length - 1)) ?: return null
            return WebHost(formatIpv6(v6), true)
        }
        val decoded = percentDecode(input) ?: return null
        val ascii = domainToAscii(decoded) ?: return null
        if (ascii.isEmpty()) return null
        if (endsInANumber(ascii)) {
            val v4 = parseIpv4(ascii) ?: return null
            return WebHost(v4, true)
        }
        return WebHost(ascii, false)
    }

    /** Percent-decodes to bytes and reads them as UTF-8; null on invalid UTF-8 (UTS 46 rejects it). */
    private fun percentDecode(input: String): String? {
        if ('%' !in input) return input
        val bytes = java.io.ByteArrayOutputStream()
        val raw = input.toByteArray(StandardCharsets.UTF_8)
        var i = 0
        while (i < raw.size) {
            val b = raw[i].toInt() and 0xFF
            if (b == '%'.code && i + 2 < raw.size) {
                val h = hexVal(raw[i + 1].toInt() and 0xFF)
                val l = hexVal(raw[i + 2].toInt() and 0xFF)
                if (h >= 0 && l >= 0) {
                    bytes.write(h * 16 + l)
                    i += 3
                    continue
                }
            }
            bytes.write(b)
            i++
        }
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun hexVal(b: Int): Int = when (b) {
        in '0'.code..'9'.code -> b - '0'.code
        in 'a'.code..'f'.code -> b - 'a'.code + 10
        in 'A'.code..'F'.code -> b - 'A'.code + 10
        else -> -1
    }

    /** <https://url.spec.whatwg.org/#ends-in-a-number-checker> */
    private fun endsInANumber(input: String): Boolean {
        val parts = input.split('.')
        var idx = parts.size - 1
        var last = parts[idx]
        if (last.isEmpty()) {
            if (idx == 0) return false
            idx--
            last = parts[idx]
        }
        if (last.isNotEmpty() && last.all { it in '0'..'9' }) return true
        return parseIpv4Number(last) != null
    }

    /** `Ok(Some(n))` as a Long, `Ok(None)` (overflow) as -1, `Err` as null. */
    private fun parseIpv4Number(inputIn: String): Long? {
        var input = inputIn
        if (input.isEmpty()) return null
        var radix = 10
        if (input.startsWith("0x") || input.startsWith("0X")) {
            input = input.substring(2)
            radix = 16
        } else if (input.length >= 2 && input.startsWith("0")) {
            input = input.substring(1)
            radix = 8
        }
        if (input.isEmpty()) return 0
        val valid = when (radix) {
            8 -> input.all { it in '0'..'7' }
            10 -> input.all { it in '0'..'9' }
            else -> input.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }
        if (!valid) return null
        val n = input.toBigInteger(radix)
        return if (n > 0xFFFFFFFFL.toBigInteger()) -1 else n.toLong()
    }

    /** <https://url.spec.whatwg.org/#concept-ipv4-parser>; the dotted-quad text or null. */
    private fun parseIpv4(input: String): String? {
        val parts = input.split('.').toMutableList()
        if (parts.last().isEmpty()) parts.removeAt(parts.size - 1)
        if (parts.size > 4) return null
        val numbers = ArrayList<Long>()
        for (part in parts) {
            val n = parseIpv4Number(part) ?: return null
            if (n < 0) return null // overflow
            numbers.add(n)
        }
        var ipv4 = numbers.removeAt(numbers.size - 1)
        if (ipv4 > (0xFFFFFFFFL ushr (8 * numbers.size))) return null
        if (numbers.any { it > 255 }) return null
        for ((counter, n) in numbers.withIndex()) ipv4 += n shl (8 * (3 - counter))
        return "${(ipv4 shr 24) and 0xFF}.${(ipv4 shr 16) and 0xFF}.${(ipv4 shr 8) and 0xFF}.${ipv4 and 0xFF}"
    }

    /** <https://url.spec.whatwg.org/#concept-ipv6-parser>; the eight 16-bit pieces or null. */
    fun parseIpv6(text: String): IntArray? {
        val input = text.toByteArray(StandardCharsets.UTF_8)
        val len = input.size
        var isIpV4 = false
        val pieces = IntArray(8)
        var piecePointer = 0
        var compressPointer = -1
        var i = 0

        fun at(k: Int) = input[k].toInt() and 0xFF

        if (len < 2) return null
        if (at(0) == ':'.code) {
            if (at(1) != ':'.code) return null
            i = 2
            piecePointer = 1
            compressPointer = 1
        }

        while (i < len) {
            if (piecePointer == 8) return null
            if (at(i) == ':'.code) {
                if (compressPointer >= 0) return null
                i += 1
                piecePointer += 1
                compressPointer = piecePointer
                continue
            }
            val start = i
            val end = minOf(len, start + 4)
            var value = 0
            while (i < end) {
                val d = hexVal(at(i))
                if (d >= 0) {
                    value = value * 0x10 + d
                    i += 1
                } else {
                    break
                }
            }
            if (i < len) {
                when (at(i)) {
                    '.'.code -> {
                        if (i == start) return null
                        i = start
                        if (piecePointer > 6) return null
                        isIpV4 = true
                    }
                    ':'.code -> {
                        i += 1
                        if (i == len) return null
                    }
                    else -> return null
                }
            }
            if (isIpV4) break
            pieces[piecePointer] = value
            piecePointer += 1
        }

        if (isIpV4) {
            if (piecePointer > 6) return null
            var numbersSeen = 0
            while (i < len) {
                if (numbersSeen > 0) {
                    if (numbersSeen < 4 && i < len && at(i) == '.'.code) i += 1 else return null
                }
                var ipv4Piece = -1
                while (i < len) {
                    val c = at(i)
                    if (c < '0'.code || c > '9'.code) break
                    val digit = c - '0'.code
                    when {
                        ipv4Piece == -1 -> ipv4Piece = digit
                        ipv4Piece == 0 -> return null // no leading zero
                        else -> {
                            ipv4Piece = ipv4Piece * 10 + digit
                            if (ipv4Piece > 255) return null
                        }
                    }
                    i += 1
                }
                if (ipv4Piece == -1) return null
                pieces[piecePointer] = pieces[piecePointer] * 0x100 + ipv4Piece
                numbersSeen += 1
                if (numbersSeen == 2 || numbersSeen == 4) piecePointer += 1
            }
            if (numbersSeen != 4) return null
        }

        if (i < len) return null

        if (compressPointer >= 0) {
            var swaps = piecePointer - compressPointer
            piecePointer = 7
            while (swaps > 0) {
                val a = piecePointer
                val b = compressPointer + swaps - 1
                val t = pieces[a]
                pieces[a] = pieces[b]
                pieces[b] = t
                swaps -= 1
                piecePointer -= 1
            }
        } else if (piecePointer != 8) {
            return null
        }
        return pieces
    }

    /** `Ipv6Addr::to_string`: longest zero run (two or more, first on ties) as `::`; IPv4-mapped in dotted form. */
    private fun formatIpv6(p: IntArray): String {
        if (p[0] == 0 && p[1] == 0 && p[2] == 0 && p[3] == 0 && p[4] == 0 && p[5] == 0xFFFF) {
            return "::ffff:${p[6] shr 8}.${p[6] and 0xFF}.${p[7] shr 8}.${p[7] and 0xFF}"
        }
        var bestStart = -1
        var bestLen = 0
        var i = 0
        while (i < 8) {
            if (p[i] == 0) {
                var j = i
                while (j < 8 && p[j] == 0) j++
                if (j - i > bestLen) {
                    bestStart = i
                    bestLen = j - i
                }
                i = j
            } else {
                i++
            }
        }
        if (bestLen < 2) return p.joinToString(":") { it.toString(16) }
        val head = (0 until bestStart).joinToString(":") { p[it].toString(16) }
        val tail = (bestStart + bestLen until 8).joinToString(":") { p[it].toString(16) }
        return "$head::$tail"
    }
}

/**
 * The domain (lowercase ASCII, punycode, no trailing dot) of an http or https URL as `url::Url::host()` reports it for a
 * `Host::Domain`; `null` where `Url::parse` fails, the scheme is not http(s) or the host is an IP address. Public for the
 * bot's `/scanner allow|block|unlist` domain input (Rust `normalize_domain`).
 */
fun webDomainHost(url: String): String? =
    WebHosts.parseWebHost(url)?.takeUnless { it.isIp }?.host
