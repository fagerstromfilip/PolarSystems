package net.polarsystems.scan

import com.google.common.net.InternetDomainName

/**
 * Public suffix list lookups over Guava's `InternetDomainName` (PSL data, private section included),
 * with the semantics of the Rust `psl` crate: an unknown top-level label is its own suffix (the
 * implicit `*` rule, not "known"), and a host that is itself a suffix has no registrable domain.
 */
internal object Psl {
    /** No public suffix rule has more labels than this (wildcard rules add one). */
    private const val MAX_SUFFIX_LABELS = 8

    /** The suffix of a host: its number of labels, and whether the list itself names it. */
    data class Suffix(val labels: Int, val known: Boolean)

    /** Guava rejects labels the URL parser accepts (`a!b.com`, `-x.com`, digits first in the TLD); look those up as `x`. */
    private fun sanitizeLabel(label: String, last: Boolean): String {
        if (label.isEmpty()) return "x"
        val sb = StringBuilder(minOf(label.length, 63))
        for ((i, c) in label.withIndex()) {
            if (i >= 63) break
            val edge = i == 0 || i == label.length - 1 // Guava wants a letter or digit at both ends
            if (c.code >= 0x80) {
                // Raw UTF-8 suffixes (рф, 中国) are in the list like Rust's psl has them; keep letters and digits.
                sb.append(if (Character.isLetterOrDigit(c)) c else 'x')
                continue
            }
            val lc = if (c in 'A'..'Z') c + 32 else c
            val ok = lc in 'a'..'z' || lc in '0'..'9' || (!edge && (lc == '_' || lc == '-'))
            sb.append(if (ok) lc else 'x')
        }
        if (last && sb[0] in '0'..'9') sb.setCharAt(0, 'x')
        return sb.toString()
    }

    /** The suffix of [host] (ASCII, no trailing dot); null for an empty host. */
    fun suffix(host: String): Suffix? {
        if (host.isEmpty()) return null
        val labels = host.split('.')
        // Guava rejects names over 253 characters; a suffix is only a few labels long, so look at the tail.
        var from = labels.size
        var length = 0
        while (from > 0 && labels.size - from < MAX_SUFFIX_LABELS) {
            val add = minOf(labels[from - 1].length, 63) + 1
            if (length + add > 253 && from < labels.size) break
            length += add
            from--
        }
        val clean = (from until labels.size).map { sanitizeLabel(labels[it], it == labels.size - 1) }
        return try {
            val name = InternetDomainName.from(clean.joinToString("."))
            if (name.hasPublicSuffix()) Suffix(name.publicSuffix()!!.parts().size, true) else Suffix(1, false)
        } catch (_: IllegalArgumentException) {
            Suffix(1, false)
        }
    }

    /** `psl::domain_str(host)`: the suffix plus one label, or null when the host has no label beyond its suffix. */
    fun domain(host: String): String? {
        val s = suffix(host) ?: return null
        val labels = host.split('.')
        if (labels.size <= s.labels) return null
        return labels.takeLast(s.labels + 1).joinToString(".")
    }

    /** `psl::suffix_str(host)`. */
    fun suffixStr(host: String): String? {
        val s = suffix(host) ?: return null
        return host.split('.').takeLast(s.labels).joinToString(".")
    }
}
