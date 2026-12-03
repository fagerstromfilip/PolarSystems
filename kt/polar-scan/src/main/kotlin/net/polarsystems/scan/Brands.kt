package net.polarsystems.scan

import com.ibm.icu.text.Normalizer2
import com.ibm.icu.text.SpoofChecker

/** Registrable domains that are never flagged by threat lists or the lookalike check. */
val OFFICIAL_DOMAINS: List<String> = listOf(
    "discord.com",
    "discord.gg",
    "discordapp.com",
    "discordapp.net",
    "discord.media",
    "steamcommunity.com",
    "steampowered.com",
    "steamstatic.com",
    "github.com",
    "youtube.com",
    "youtu.be",
    // Discord
    "discord.gift",
    "discord.new",
    "discord.dev",
    "discordstatus.com",
    "dis.gd",
    // Valve / Steam
    "steamusercontent.com",
    "steamgames.com",
    "steamdeck.com",
    "valvesoftware.com",
    // Other protected brands. Hosts where anyone can publish (github.io, googleusercontent.com, sites on
    // free hosters) are deliberately absent so threat lists still match phishing pages there.
    "twitch.tv",
    "paypal.com",
    "paypal.me",
    "epicgames.com",
    "unrealengine.com",
    "roblox.com",
    "minecraft.net",
    "mojang.com",
    "microsoft.com",
    "xbox.com",
    "live.com",
    "google.com",
    "apple.com",
    "icloud.com",
)

/** Brand words a lookalike domain imitates. */
val PROTECTED_BRANDS: List<String> = listOf(
    "discord",
    "discordapp",
    "steam",
    "steamcommunity",
    "steampowered",
    "nitro",
    "epicgames",
    "roblox",
    "paypal",
    "github",
    "twitch",
    "minecraft",
    "microsoft",
    "google",
    "apple",
)

/**
 * Brands whose exact name as the label of a foreign domain (`discord.gifts`, `steamcommunity.ru`) is itself a
 * lookalike. The others (`google.se`, `apple.co.uk`, `nitro.gg`, `minecraft.wiki`) are commonly legitimate
 * under other suffixes, so only a near-miss of them counts.
 */
private val STRICT_BRANDS = setOf("discord", "discordapp", "steamcommunity", "steampowered", "epicgames")

/** Words scam domains glue onto a brand (`discordgift`, `freenitro`, `steam-trade`). */
private val SCAM_AFFIXES = listOf(
    "gift", "gifts", "nitro", "free", "drop", "drops", "airdrop", "promo", "claim", "trade", "giveaway", "give",
    "reward", "rewards", "bonus", "login", "verify", "app", "support", "supports", "security", "secure", "appeal",
    "appeals", "staff", "badge", "badges", "redeem", "tradeoffer", "tradeoffers", "skins", "vote", "games", "launcher",
)

/** Real words and sites within one or two edits of a brand; never treated as typos of it. */
private val BENIGN_NEAR_BRANDS = setOf(
    "stream", "team", "steak", "steal", "steamy", "steem", "seam", "switch", "witch", "twitchy",
    "ample", "apply", "applet", "apples", "appel", "maple", "goggle", "googly", "intro", "nitra",
    "paypay", "discogs", "discard", "discords", "robots",
)

/**
 * Long-standing community sites whose registrable domain is a strict brand name under a foreign suffix. Not
 * official: threat lists still apply to them. `discord.py` is the Python library's name (`.py` is Paraguay's TLD).
 */
private val KNOWN_GOOD_HOSTS = setOf("discord.js.org", "discord.me", "discord.py")

/** Shortest label fragment compared against the brands. */
private const val MIN_TOKEN_CHARS = 4

/**
 * Allowed Damerau-Levenshtein distance for a brand of this length. Five- and six-letter brands allow one edit;
 * two edits on a short word reach too many real words.
 */
private fun maxDistance(brandChars: Int): Int = when {
    brandChars <= 4 -> 0
    brandChars <= 6 -> 1
    else -> 2
}

private val nfd: Normalizer2 = Normalizer2.getNFDInstance()

private val spoofChecker: SpoofChecker by lazy { SpoofChecker.Builder().build() }

/** UTS #39 skeleton: NFD, the confusables table, NFD again (the `unicode-security` `skeleton`). */
internal fun skeleton(s: String): String = spoofChecker.getSkeleton(nfd.normalize(s))

/**
 * The UTS #39 skeleton, lowercased, then folded further for what the confusables table leaves out because it
 * maps one character at a time: `rn`->`m`, `cl`->`d`, `vv`->`w`, and `l`/`1`/`I`->`i` (the skeleton maps `ӏ`
 * to `i` but `l` to `l`).
 */
private fun visualFold(s: String): String {
    val lower = skeleton(s).lowercase(java.util.Locale.ROOT)
    return lower.replace("rn", "m").replace("cl", "d").replace("vv", "w")
        .map { c ->
            when (c) {
                'l', '1', '|' -> 'i'
                '0' -> 'o'
                else -> c
            }
        }.joinToString("")
}

/** `(brand, visualFold(brand))`, computed once. */
private val brandSkeletons: List<Pair<String, String>> by lazy { PROTECTED_BRANDS.map { it to visualFold(it) } }

/**
 * Port of `strsim::damerau_levenshtein` (the unrestricted variant, Zhao and Sahni's linear-space algorithm),
 * over Unicode code points.
 */
internal fun damerauLevenshtein(a: String, b: String): Int {
    val s1 = a.codePoints().toArray()
    val s2 = b.codePoints().toArray()
    val len1 = s1.size
    val len2 = s2.size
    val maxVal = maxOf(len1, len2) + 1
    val lastRowId = HashMap<Int, Int>() // default -1

    val size = len2 + 2
    val fr = IntArray(size) { maxVal }
    var r1 = IntArray(size) { maxVal }
    var r = IntArray(size) { if (it == 0) maxVal else it - 1 }

    for (idx in s1.indices) {
        val i = idx + 1
        val ch1 = s1[idx]
        val tmp = r
        r = r1
        r1 = tmp
        var lastColId = -1
        var lastI2l1 = r[1]
        r[1] = i
        var t = maxVal

        for (jdx in s2.indices) {
            val j = jdx + 1
            val ch2 = s2[jdx]
            val diag = r1[j] + if (ch1 != ch2) 1 else 0
            val left = r[j] + 1
            val up = r1[j + 1] + 1
            var temp = minOf(diag, minOf(left, up))

            if (ch1 == ch2) {
                lastColId = j // last occurrence of s1_i
                fr[j + 1] = r1[j - 1] // save H_k-1,j-2
                t = lastI2l1 // save H_i-2,l-1
            } else {
                val k = lastRowId[ch2] ?: -1
                val l = lastColId
                if (j - l == 1) {
                    temp = minOf(temp, fr[j + 1] + (i - k))
                } else if (i - k == 1) {
                    temp = minOf(temp, t + (j - l))
                }
            }

            lastI2l1 = r[j + 1]
            r[j + 1] = temp
        }
        lastRowId[ch1] = i
    }
    return r[len2 + 1]
}

/**
 * The brand a label (or label fragment) imitates. With [exactCounts], an exact [STRICT_BRANDS] match also counts
 * (used for the whole registrable label only).
 */
private fun tokenBrand(token: String, exactCounts: Boolean): String? {
    val tokenLen = token.codePointCount(0, token.length)
    if (tokenLen < MIN_TOKEN_CHARS) return null
    val tokenSkel = visualFold(token)
    for ((brand, brandSkel) in brandSkeletons) {
        if (token == brand) {
            if (exactCounts && brand in STRICT_BRANDS) return brand
            continue
        }
        // Homoglyphs: `dіscord` (Cyrillic і), `discorcl` (cl ~ d), `app1e`, `rnicrosoft`.
        if (tokenSkel == brandSkel) return brand
        val brandLen = brand.length
        val max = maxDistance(brandLen)
        val lenDiff = kotlin.math.abs(tokenLen - brandLen)
        if (max == 0 || lenDiff > 1 || token in BENIGN_NEAR_BRANDS) continue
        // One edit of any kind, or two edits that keep the length (`dlscorb`). A longer label that merely starts
        // with the brand (`discordjs`, `discordpy`) is not a typo.
        val dist = damerauLevenshtein(token, brand)
        if (dist <= 1 || (dist <= max && lenDiff == 0)) return brand
        // A look-alike letter plus one typo (`dlsclord`: `cl` reads as `d` and `l` as `i`, so it folds to
        // `disdord`, one edit from `discord`). Only for brands long enough to allow two edits: on short ones
        // (`apple`, `steam`) it would catch ordinary words like `stern`.
        val skelLenDiff = kotlin.math.abs(tokenSkel.codePointCount(0, tokenSkel.length) - brandSkel.codePointCount(0, brandSkel.length))
        if (max >= 2 && skelLenDiff <= 1 && damerauLevenshtein(tokenSkel, brandSkel) <= 1) return brand
    }
    return null
}

/**
 * A brand glued to a scam word: `discordgift`, `dlscordnitro`, `steamcommunitytrade`, `freestearn`. The exact name
 * only counts for [STRICT_BRANDS] (`steamgifts.com` is a real site).
 */
private fun compoundBrand(label: String): String? {
    for (affix in SCAM_AFFIXES) {
        val rests = listOfNotNull(
            if (label.endsWith(affix)) label.removeSuffix(affix) else null,
            if (label.startsWith(affix)) label.removePrefix(affix) else null,
        )
        for (rest in rests) {
            tokenBrand(rest.trim('-'), true)?.let { return it }
        }
    }
    return null
}

/** `discord.com.evil.net`, `steamcommunity.com-trade.ru`: an official domain at the start of a label inside a foreign host. */
private fun embeddedOfficial(host: String): String? {
    for (official in OFFICIAL_DOMAINS) {
        var from = 0
        while (true) {
            val at = host.indexOf(official, from)
            if (at < 0) break
            from = at + official.length // match_indices: non-overlapping
            val beforeOk = at == 0 || host[at - 1] == '.'
            val after = host.getOrNull(at + official.length)
            if (beforeOk && (after == '.' || after == '-')) {
                // Rust's max_by_key keeps the last of equally long brands.
                var best: String? = null
                for (b in PROTECTED_BRANDS) {
                    if (official.contains(b) && (best == null || b.length >= best.length)) best = b
                }
                if (best != null) return best
            }
        }
    }
    return null
}

/** True if [host] (ASCII lowercase, punycode) is an official domain or a subdomain of one. */
fun isOfficial(host: String): Boolean {
    val h = host.trimEnd('.')
    return OFFICIAL_DOMAINS.any { d -> h == d || (h.endsWith(d) && h.length > d.length && h[h.length - d.length - 1] == '.') }
}

/** True if [host] parses as an IP address (`host.parse::<IpAddr>()`). */
private fun isIpAddress(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size == 4 && parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } && (p.length == 1 || p[0] != '0') && p.toInt() <= 255
        }
    ) {
        return true
    }
    return ':' in host && WebHosts.parseIpv6(host) != null
}

/**
 * The protected brand [host] (ASCII lowercase, punycode) imitates, if any: homoglyph skeleton equal, or
 * Damerau-Levenshtein <= 2 (<= 1 for five- and six-letter brands, and two edits only when the length is unchanged).
 * Never returns a brand for an official domain.
 *
 * Checked, in order: an official domain embedded in a foreign host (`discord.com.evil.net`), the registrable label
 * (`discorcl` in `discorcl.com`, decoded from `xn--` first), its hyphen tokens, the label without hyphens, and
 * brand+scam-word compounds (`discord-gift`, `steamtrade`).
 */
fun lookalikeBrand(hostIn: String): String? {
    val host = asciiLowercase(hostIn.trimEnd('.'))
    if (host.isEmpty() || isOfficial(host) || isIpAddress(host)) return null
    embeddedOfficial(host)?.let { return it }

    val registrable = registrableDomain(host)
    if (registrable in KNOWN_GOOD_HOSTS) return null
    val suffix = Psl.suffixStr(registrable) ?: ""
    val labelAscii = registrable.removeSuffixOrNull(suffix)?.removeSuffixOrNull(".")?.takeIf { it.isNotEmpty() } ?: registrable
    val label = WebHosts.domainToUnicode(labelAscii).lowercase(java.util.Locale.ROOT)

    tokenBrand(label, true)?.let { return it }
    if ('-' in label) {
        label.split('-').firstNotNullOfOrNull { tokenBrand(it, false) }?.let { return it }
        val joined = label.filter { it != '-' }
        tokenBrand(joined, true)?.let { return it }
    }
    return compoundBrand(label.replace("-", ""))
}

private fun String.removeSuffixOrNull(suffix: String): String? = if (endsWith(suffix)) substring(0, length - suffix.length) else null

/** Rust's `to_ascii_lowercase`: only A-Z change. */
