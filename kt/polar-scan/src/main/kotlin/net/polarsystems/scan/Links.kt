package net.polarsystems.scan

import com.ibm.icu.lang.UScript
import java.util.BitSet

/** Most URLs extracted from one message. */
const val MAX_URLS: Int = 20

/** Log-odds weights of the link signals (golden-corpus tuned, see `links.rs`). */
const val W_LOOKALIKE: Float = 4.5f
const val W_PUNYCODE: Float = 2.0f
const val W_IP_URL: Float = 1.5f
const val W_SHORTENER: Float = 1.5f
const val W_SUSPICIOUS_TLD: Float = 2.5f
const val W_MASKED_LINK: Float = 3.5f
const val W_ALLOWLISTED: Float = -3.0f
const val W_GUILD_BLOCKED: Float = 6.0f

/** Registrable domains of link shorteners. */
private val SHORTENERS = setOf(
    "bit.ly", "bitly.com", "tinyurl.com", "t.co", "goo.gl", "is.gd", "v.gd", "cutt.ly", "rb.gy", "shorturl.at",
    "ow.ly", "buff.ly", "tiny.cc", "rebrand.ly", "t.ly", "s.id", "shorte.st", "adf.ly", "bit.do", "surl.li",
    "clck.ru", "u.to", "short.io", "shorturl.me", "lnkd.in", "cli.re", "qrco.de", "tny.im", "x.gd", "grabify.link",
    "iplogger.org", "iplogger.com",
)

/** TLDs popular with throwaway scam domains. Only counted together with a bait word. */
private val SUSPICIOUS_TLDS = setOf(
    "xyz", "top", "click", "gift", "gifts", "tk", "ml", "ga", "cf", "gq", "icu", "cyou", "buzz", "monster", "rest",
    "fun", "link", "cfd", "sbs", "best", "lol", "cam", "quest", "bond", "pw", "su", "ru", "biz", "win", "loan", "vip",
)

/** Bait words that make a suspicious TLD count (besides the protected brands). */
private val BAIT_WORDS = listOf(
    "gift", "free", "nitro", "drop", "giveaway", "airdrop", "claim", "promo", "reward", "bonus", "casino", "verify",
    "login", "leak", "skins", "robux", "vbucks",
)

/** One URL found in a message (`ExtractedUrl` in Rust). */
data class Link(
    /** The URL as written in the message. */
    val raw: String,
    /** ASCII lowercase, punycode (`xn--`) form. */
    val host: String,
    /** Unicode form of [host]. */
    val unicodeHost: String,
    /** Registrable domain of [host] (see [registrableDomain]). */
    val registrable: String,
    val isIp: Boolean,
    val isPunycode: Boolean,
    /** Visible text of a markdown link `[text](url)` when it differs from the URL. */
    val maskedText: String?,
)

/** A markdown link `[text](url)`: the span of the whole construct, the URL and the text. */
private class MarkdownLink(val start: Int, val end: Int, val url: String, val text: String)

private fun firstOf(text: String, from: Int, vararg chars: Char): Int = text.indexOfAny(chars, from)

/** Markdown links in [text], in order, at most [MAX_URLS]. */
private fun markdownLinks(text: String): List<MarkdownLink> {
    val out = ArrayList<MarkdownLink>()
    var from = 0
    while (out.size < MAX_URLS) {
        val open = text.indexOf('[', from)
        if (open < 0) break
        val afterOpen = open + 1
        // The visible text runs to the first `]`; a nested `[` restarts the search there.
        val close = firstOf(text, afterOpen, ']', '[')
        if (close < 0 || text[close] != ']') {
            from = afterOpen
            continue
        }
        if (!text.startsWith("(", close + 1)) {
            from = afterOpen
            continue
        }
        val urlStart = close + 2
        val urlEnd = firstOf(text, urlStart, ')', ' ', '\n', '\t')
        if (urlEnd < 0) {
            from = afterOpen
            continue
        }
        // `[text](url "title")`: skip to the closing parenthesis.
        val end = if (text[urlEnd] == ')') {
            urlEnd + 1
        } else {
            val closeParen = text.indexOf(')', urlEnd)
            if (closeParen < 0) {
                from = afterOpen
                continue
            }
            closeParen + 1
        }
        val url = text.substring(urlStart, urlEnd).trimStart('<').trimEnd('>')
        if (url.contains("://")) {
            out.add(MarkdownLink(open, end, url, text.substring(afterOpen, close)))
            from = end
        } else {
            from = afterOpen
        }
    }
    return out
}

/**
 * Parses one candidate URL. Schemeless candidates must end in a known public suffix and must not be bare IPs
 * (version numbers such as `1.2.3.4` are not links).
 */
internal fun parseUrl(raw: String, schemeless: Boolean): Link? {
    val parsed = WebHosts.parseWebHost(if (schemeless) "http://$raw" else raw) ?: return null
    val host = parsed.host
    val isIp = parsed.isIp
    if (host.isEmpty()) return null
    if (schemeless && (isIp || Psl.suffix(host)?.known != true)) return null
    val unicodeHost: String
    val registrable: String
    val isPunycode: Boolean
    if (isIp) {
        unicodeHost = host
        registrable = host
        isPunycode = false
    } else {
        isPunycode = host.split('.').any { it.startsWith("xn--") }
        unicodeHost = if (isPunycode) WebHosts.domainToUnicode(host) else host
        registrable = registrableDomain(host)
    }
    return Link(raw, host, unicodeHost, registrable, isIp, isPunycode, null)
}

/** URL candidates the linkify port finds in [text], with their spans. */
private fun linkifyUrls(text: String): Sequence<Triple<Int, Int, String>> =
    Linkify.findUrlSequence(text, mustHaveScheme = false).map { Triple(it.start, it.end, text.substring(it.start, it.end)) }

/** Parses a linkify match, which may or may not have a scheme. */
private fun parseFound(raw: String): Link? = parseUrl(raw, !raw.contains("://"))

/** linkify URLs plus schemeless domains plus markdown `[text](url)`; at most [MAX_URLS]. */
fun extractLinks(text: String): List<Link> {
    val markdown = markdownLinks(text)
    val found = ArrayList<Pair<Int, Link>>()

    for (md in markdown) {
        var url = parseUrl(md.url, false) ?: continue
        val shown = md.text.trim(::isRustWhitespace)
        val same = shown.trimEnd('/') == md.url.trimEnd('/')
        if (!same) url = url.copy(maskedText = shown)
        found.add(md.start to url)
    }

    // Plain links outside markdown constructs (the text and URL of those are handled above).
    var plain = 0
    for ((start, end, raw) in linkifyUrls(text)) {
        if (plain >= MAX_URLS) break
        if (markdown.any { start < it.end && end > it.start }) continue
        // `user@example.com` is an email address, not a link to example.com.
        if (start > 0 && text[start - 1] == '@') continue
        val url = parseFound(raw)
        if (url != null) {
            found.add(start to url)
            plain += 1
        }
    }

    // Stable sort by start, like Rust's sort_by_key.
    found.sortBy { it.first }
    return found.take(MAX_URLS).map { it.second }
}

/**
 * Registrable domain (eTLD+1, public suffix list) of an ASCII lowercase host; the host itself when it has no known
 * suffix or is a suffix itself.
 */
fun registrableDomain(host: String): String {
    val h = host.trimEnd('.')
    return Psl.domain(h) ?: h
}

/** Script_Extensions of a code point as a set; null stands for Common or Inherited (any script). */
private fun scriptSet(cp: Int): Set<Int>? {
    val bits = BitSet()
    UScript.getScriptExtensions(cp, bits)
    val scripts = (0 until bits.length()).filter { bits[it] }
    if (scripts.size == 1 && (scripts[0] == UScript.COMMON || scripts[0] == UScript.INHERITED)) return null
    if (scripts.any { it == UScript.UNKNOWN }) return emptySet()
    return scripts.toSet()
}

/** UTS 39 augmented script set of one string, as in `unicode-security`'s `AugmentedScriptSet::for_str`. */
private class Augmented(var base: Set<Int>?, var hanb: Boolean, var jpan: Boolean, var kore: Boolean) {
    fun intersect(other: Augmented) {
        val a = base
        val b = other.base
        base = when {
            a == null -> b
            b == null -> a
            else -> a intersect b
        }
        hanb = hanb && other.hanb
        jpan = jpan && other.jpan
        kore = kore && other.kore
    }

    fun isEmpty() = base?.isEmpty() == true && !hanb && !jpan && !kore
}

private fun augmentedFor(cp: Int): Augmented {
    val ext = scriptSet(cp)
    return if (ext == null || UScript.HAN in ext) {
        Augmented(ext, true, true, true)
    } else {
        Augmented(
            ext,
            hanb = UScript.BOPOMOFO in ext,
            jpan = UScript.HIRAGANA in ext || UScript.KATAKANA in ext,
            kore = UScript.HANGUL in ext,
        )
    }
}

/** UTS 39 single-script test (`MixedScript::is_single_script`). */
internal fun isSingleScript(label: String): Boolean {
    val set = Augmented(null, true, true, true)
    var i = 0
    while (i < label.length) {
        val cp = label.codePointAt(i)
        set.intersect(augmentedFor(cp))
        i += Character.charCount(cp)
    }
    return !set.isEmpty()
}

/** True if some label of the punycode host decodes to a mixed-script label (`pаypal`). */
private fun isMixedScript(url: Link): Boolean =
    url.isPunycode && url.unicodeHost.split('.').any { !isSingleScript(it) }

/** The top-level label of a host. */
private fun tld(host: String): String = host.substringAfterLast('.')

/** A suspicious TLD whose labels contain a brand or bait word (`free-nitro.xyz`). */
private fun suspiciousTld(url: Link): Boolean {
    val host = url.unicodeHost
    if (tld(url.host) !in SUSPICIOUS_TLDS) return false
    val labels = if ('.' in host) host.substring(0, host.lastIndexOf('.')) else host
    return (BAIT_WORDS.asSequence() + PROTECTED_BRANDS.asSequence()).any { labels.contains(it) }
}

/**
 * A masked link whose visible text names a different site than the link goes to
 * (`[discord.com/gift](https://evil.example)`). Plain-text labels (`[docs](...)`) are ordinary Discord formatting
 * and do not count.
 */
private fun deceptiveMask(url: Link): String? {
    val shown = url.maskedText ?: return null
    return linkifyUrls(shown)
        .mapNotNull { parseFound(it.third)?.registrable }
        .firstOrNull { it != url.registrable }
}

private fun reason(key: String, domain: String) = Reason(key, listOf("domain" to domain))

/**
 * Lookalike, punycode, IP, shortener, suspicious TLD, masked link, guild allow/block signals.
 *
 * At most one signal of each kind per registrable domain. A guild-allowlisted domain gets
 * [SignalKind.AllowlistedDomain] instead of the lookalike, punycode, shortener and suspicious-TLD signals; a
 * guild-blocked one always gets [SignalKind.GuildBlockedDomain] (block wins over allow). Official domains never get
 * the domain-shape signals. The threat list is a separate step (`threat_signals`).
 */
fun linkSignals(urls: List<Link>, lists: GuildLists): List<Signal> {
    val out = ArrayList<Signal>()
    val seen = HashSet<Pair<SignalKind, String>>()
    fun push(kind: SignalKind, weight: Float, reason: Reason, domain: String) {
        if (seen.add(kind to domain)) out.add(Signal(kind, weight, reason))
    }

    for (url in urls.take(MAX_URLS)) {
        val domain = url.registrable
        val blocked = domain in lists.block || url.host in lists.block
        val allowed = !blocked && (domain in lists.allow || url.host in lists.allow)
        val official = !url.isIp && isOfficial(url.host)

        if (blocked) push(SignalKind.GuildBlockedDomain, W_GUILD_BLOCKED, reason("scan-reason-guild-blocked", domain), domain)
        if (allowed) push(SignalKind.AllowlistedDomain, W_ALLOWLISTED, reason("scan-reason-allowlisted", domain), domain)

        val shown = deceptiveMask(url)
        if (shown != null) {
            val r = Reason("scan-reason-masked-link", listOf("domain" to domain, "shown" to shown))
            push(SignalKind.MaskedLink, W_MASKED_LINK, r, domain)
        }

        if (url.isIp) {
            push(SignalKind.IpAddressUrl, W_IP_URL, reason("scan-reason-ip-url", domain), domain)
            continue
        }
        if (official || allowed) continue

        val brand = lookalikeBrand(url.host)
        if (brand != null) {
            val r = Reason("scan-reason-lookalike", listOf("domain" to domain, "brand" to brand))
            push(SignalKind.LookalikeDomain, W_LOOKALIKE, r, domain)
        }
        if (isMixedScript(url)) push(SignalKind.PunycodeDomain, W_PUNYCODE, reason("scan-reason-punycode", domain), domain)
        if (domain in SHORTENERS) push(SignalKind.UrlShortener, W_SHORTENER, reason("scan-reason-shortener", domain), domain)
        if (suspiciousTld(url)) {
            push(SignalKind.SuspiciousTld, W_SUSPICIOUS_TLD, reason("scan-reason-suspicious-tld", domain), domain)
        }
    }
    return out
}

/** The `domain` argument of a signal's reason, if it has one. */
fun signalDomain(signal: Signal): String? = signal.detail.args.firstOrNull { it.first == "domain" }?.second

/** Whether a signal kind is evidence against the domain it names. */
private fun isDomainSignal(kind: SignalKind): Boolean = when (kind) {
    SignalKind.ThreatListDomain, SignalKind.LookalikeDomain, SignalKind.PunycodeDomain, SignalKind.IpAddressUrl,
    SignalKind.UrlShortener, SignalKind.SuspiciousTld, SignalKind.MaskedLink,
    -> true
    else -> false
}

/** The message's domains (in message order) that carry a domain signal; never official. */
fun riskyDomains(signals: List<Signal>, domains: List<String>): List<String> =
    domains.filter { !isOfficial(it) }
        .filter { d -> signals.any { isDomainSignal(it.kind) && signalDomain(it) == d } }
