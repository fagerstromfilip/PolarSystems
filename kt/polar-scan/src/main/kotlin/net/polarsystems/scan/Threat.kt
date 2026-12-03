package net.polarsystems.scan

import java.util.concurrent.atomic.AtomicReference

/** Log-odds weight of a host found on a threat list. */
const val THREAT_WEIGHT: Float = 7.0f

/** Fluent key of the threat-list reason (argument `domain`). */
const val THREAT_REASON_KEY: String = "scan-reason-threat-list"

/** Fluent key of the adult-site reason (argument `domain`). */
const val ADULT_REASON_KEY: String = "scan-reason-adult-domain"

/** Longest valid DNS name. */
private const val MAX_HOST_LEN = 253

/** How much of a download is inspected for HTML markers. */
private const val HTML_SNIFF_BYTES = 4096

/**
 * Hosts from the threat lists (lowercase, punycode). Immutable; [SharedThreatIndex] swaps whole indexes.
 * As a [DomainLookup] it answers like [containsHost]: the host or any parent down to the registrable domain.
 */
class ThreatIndex private constructor(private val hosts: Set<String>) : DomainLookup {
    val size: Int get() = hosts.size

    fun isEmpty(): Boolean = hosts.isEmpty()

    override fun contains(registrable: String): Boolean = containsHost(registrable)

    /** Checks [hostIn] and each parent down to the registrable domain. Official domains never match. */
    fun containsHost(hostIn: String): Boolean {
        if (hosts.isEmpty()) return false
        val host = asciiLowercase(hostIn.trimEnd('.'))
        if (host.isEmpty() || isOfficial(host)) return false
        val registrable = registrableDomain(host)
        var candidate = host
        while (true) {
            if (candidate in hosts) return true
            // Stop at the registrable domain so a listed public suffix never matches.
            if (candidate == registrable || candidate.length <= registrable.length) return false
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
    }

    override fun equals(other: Any?): Boolean = other is ThreatIndex && other.hosts == hosts

    override fun hashCode(): Int = hosts.hashCode()

    override fun toString(): String = "ThreatIndex(${hosts.size} hosts)"

    companion object {
        fun empty(): ThreatIndex = ThreatIndex(emptySet())

        /** Builds an index from list file contents (see [parseList]). Official domains are dropped even if a list names them. */
        fun fromTexts(texts: Iterable<String>): ThreatIndex {
            val hosts = HashSet<String>()
            for (text in texts) for (h in parseList(text)) if (!isOfficial(h)) hosts.add(h)
            return ThreatIndex(hosts)
        }

        fun fromText(text: String): ThreatIndex = fromTexts(listOf(text))

        /** Test hook: an index holding exactly [hosts], official domains included. */
        internal fun forced(hosts: Collection<String>): ThreatIndex = ThreatIndex(hosts.toSet())
    }
}

/** An atomically swappable [ThreatIndex] (the updater swaps, scans read). Also a [DomainLookup] over the current index. */
class SharedThreatIndex(initial: ThreatIndex = ThreatIndex.empty()) : DomainLookup {
    private val ref = AtomicReference(initial)

    fun load(): ThreatIndex = ref.get()

    fun store(index: ThreatIndex) = ref.set(index)

    /** Installs [index] and returns the previous one. */
    fun swap(index: ThreatIndex): ThreatIndex = ref.getAndSet(index)

    override fun contains(registrable: String): Boolean = load().contains(registrable)
}

/** Rust's `str::lines`: split at `\n`, one trailing `\r` removed from each line. */
private fun rustLines(text: String): Sequence<String> = sequence {
    var start = 0
    while (start < text.length) {
        val nl = text.indexOf('\n', start)
        val end = if (nl < 0) text.length else nl
        yield(if (end > start && text[end - 1] == '\r') text.substring(start, end - 1) else text.substring(start, end))
        if (nl < 0) break
        start = nl + 1
    }
}

/** Plain lines or hosts format, `#`/`!` comments, BOM, CRLF, lowercase/punycode. HTML input yields nothing. */
fun parseList(textIn: String): Sequence<String> {
    val text = textIn.removePrefix("\uFEFF")
    if (looksLikeHtml(text)) return emptySequence()
    return rustLines(text).flatMap { parseLine(it).asSequence() }
}

/** True for an HTML page (e.g. an error page served instead of the list). */
private fun looksLikeHtml(text: String): Boolean {
    if (text.trimStart(::isRustWhitespace).startsWith('<')) return true
    // The first 4096 bytes of UTF-8, cut at a character boundary.
    val head = StringBuilder()
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val n = when {
            cp < 0x80 -> 1
            cp < 0x800 -> 2
            cp < 0x10000 -> 3
            else -> 4
        }
        if (bytes + n > HTML_SNIFF_BYTES) break
        bytes += n
        head.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    val lower = asciiLowercase(head.toString())
    return listOf("<!doctype", "<html", "<head", "<body").any { lower.contains(it) }
}

/** Rust's `str::parse::<Ipv4Addr>`: four decimal parts of 0-255, no leading zeros. */
private fun isIpv4(s: String): Boolean {
    val parts = s.split('.')
    return parts.size == 4 && parts.all { p ->
        p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } && (p.length == 1 || p[0] != '0') && p.toInt() <= 255
    }
}

private fun isIpAddr(s: String): Boolean = isIpv4(s) || (s.contains(':') && WebHosts.parseIpv6(s) != null)

/** Hosts on one list line: `host`, `<ip> host [host…]`, `||host^`, `*.host` or a URL. */
private fun parseLine(lineIn: String): List<String> {
    val line = lineIn.trim(::isRustWhitespace).trimStart('\uFEFF')
    if (line.isEmpty() || line.startsWith('#') || line.startsWith('!')) return emptyList()
    val tokens = rustSplitWhitespace(line.substringBefore('#'))
    if (tokens.isEmpty()) return emptyList()
    val first = tokens[0]
    return when {
        // Hosts format: every name after the address.
        isIpAddr(first) -> tokens.drop(1).mapNotNull(::normalizeHost)
        tokens.size == 1 -> listOfNotNull(normalizeHost(first))
        // Free text (e.g. "404: Not Found"): not a list entry.
        else -> emptyList()
    }
}

/** Lowercase punycode host of one list entry, or null if it is not a domain name. */
private fun normalizeHost(entry: String): String? {
    var s = entry
    if (s.startsWith("||")) s = s.substring(2).trimEnd('^')
    val scheme = s.indexOf("://")
    if (scheme >= 0) s = s.substring(scheme + 3)
    // Drop path, query, fragment, credentials and port.
    s = s.substring(0, s.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) s.length else it })
    val at = s.lastIndexOf('@')
    if (at >= 0) s = s.substring(at + 1)
    s = s.substringBefore(':')
    s = s.removePrefix("*.")
    s = s.trimStart('.').trimEnd('.')
    if (s.isEmpty() || s.toByteArray(Charsets.UTF_8).size > MAX_HOST_LEN * 4) return null

    val host = if (s.all { it.code < 0x80 }) asciiLowercase(s) else WebHosts.domainToAscii(s) ?: return null
    return host.takeIf(::validHost)
}

/**
 * At least two labels of `[a-z0-9_-]`, 1–63 chars each, not starting or ending with `-`, at most 253 chars, and
 * not an IP address.
 */
private fun validHost(host: String): Boolean {
    if (host.length > MAX_HOST_LEN || !host.contains('.') || isIpAddr(host)) return false
    val labels = host.split('.')
    val labelsOk = labels.all { label ->
        label.isNotEmpty() && label.length <= 63 && !label.startsWith('-') && !label.endsWith('-') &&
            label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }
    }
    return labelsOk && !labels.last().all { it in '0'..'9' }
}

/** +7.0 per listed domain; never for an official domain. */
fun threatSignals(urls: List<Link>, index: ThreatIndex): List<Signal> =
    listedSignals(urls, index, SignalKind.ThreatListDomain, THREAT_WEIGHT, THREAT_REASON_KEY)

/**
 * One [SignalKind.AdultDomain] (weight 0: not scam evidence) per domain on the adult-domain lists (an index built
 * like the threat lists); never for an official domain.
 */
fun adultSignals(urls: List<Link>, index: ThreatIndex): List<Signal> =
    listedSignals(urls, index, SignalKind.AdultDomain, 0.0f, ADULT_REASON_KEY)

/** One signal per listed registrable domain (host and parents are checked). */
private fun listedSignals(urls: List<Link>, index: ThreatIndex, kind: SignalKind, weight: Float, key: String): List<Signal> {
    val seen = HashSet<String>()
    val out = ArrayList<Signal>()
    for (url in urls) {
        if (url.isIp || url.host.isEmpty()) continue
        if (isOfficial(url.host) || (url.registrable.isNotEmpty() && isOfficial(url.registrable))) continue
        val domain = url.registrable.ifEmpty { url.host }
        if (domain in seen || !index.containsHost(url.host)) continue
        seen.add(domain)
        out.add(Signal(kind, weight, Reason(key, listOf("domain" to domain))))
    }
    return out
}
