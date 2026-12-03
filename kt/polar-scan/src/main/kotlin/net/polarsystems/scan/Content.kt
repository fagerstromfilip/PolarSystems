package net.polarsystems.scan

import com.ibm.icu.text.Normalizer2

/**
 * Text normalization and content rules. Port of `content.rs`.
 *
 * False positives are worst: the account-age, recently-joined and prior-punishment signals only
 * count when the message also carries a link or a scam phrase, and the phrase bank leaves ordinary
 * chat alone.
 *
 * Rust counts `str` in UTF-8 bytes and `char` in code points; every index here is a UTF-16 offset
 * into a string and every per-character test works on code points.
 */

/** At most this many distinct scam phrases count towards one message. */
const val MAX_PHRASE_HITS: Int = 3

private const val INVITE_WEIGHT = 1.5f
private const val MASS_MENTION_WEIGHT = 2.0f
private const val MASS_MENTION_MIN = 5L
private const val EVERYONE_WEIGHT = 1.5f
private const val NEW_ACCOUNT_WEIGHT = 1.0f
internal const val NEW_ACCOUNT_SECS: Long = 7 * 86_400
private const val RECENT_JOIN_WEIGHT = 1.0f
internal const val RECENT_JOIN_SECS: Long = 3_600
private const val PRIOR_PUNISHMENT_WEIGHT = 0.5f
internal const val PRIOR_PUNISHMENT_CAP = 1.5f

/** A critical phrase outside a discussion; [CRITICAL_FLOOR] puts it at 90 or more. */
const val CRITICAL_WEIGHT: Float = 3.0f

/** One step of the "move off Discord" funnel: low on its own (friends say "add me on snap"). */
const val FUNNEL_WEIGHT: Float = 1.5f

/**
 * Bonus once two funnel steps, or one plus a profile link, come together: two steps then score
 * about 73, the full "alt account … text me on my main" message about 88.
 */
const val FUNNEL_COMBO_WEIGHT: Float = 2.0f

/** A link to a Discord user profile. */
const val PROFILE_LINK_WEIGHT: Float = 1.0f

internal const val KEY_PHRASE = "scan-reason-scam-phrase"
internal const val KEY_INVITE = "scan-reason-invite"
internal const val KEY_MASS_MENTION = "scan-reason-mass-mention"
internal const val KEY_EVERYONE = "scan-reason-everyone"
internal const val KEY_NEW_ACCOUNT = "scan-reason-new-account"
internal const val KEY_RECENT_JOIN = "scan-reason-recently-joined"
internal const val KEY_PRIOR = "scan-reason-prior-punishments"
internal const val KEY_CRITICAL = "scan-reason-critical-phrase"
internal const val KEY_FUNNEL_COMBO = "scan-reason-funnel-combo"
internal const val KEY_PROFILE = "scan-reason-profile-link"
internal const val KEY_CUSTOM_PHRASE = "scan-reason-custom-phrase"

/** A server's custom phrases beyond this many are ignored (the bot caps them at 50 as well; this bounds the work per message). */
const val MAX_CUSTOM_PHRASES: Int = 50

/**
 * Weight of a custom phrase (1..=5, clamped) on the phrase scale: 0.6 per step, so 5 gives [CRITICAL_WEIGHT] (3.0) and never
 * more. The total of all custom phrases in one message is capped at the same value. A custom phrase has no floor (unlike a critical phrase), so even weight 5 alone scores about 27 and needs a
 * link or another signal to reach the delete threshold. The scale is strictly increasing.
 */
fun customPhraseWeight(weight: Int): Float = when (weight.coerceIn(1, 5)) {
    1 -> 0.6f
    2 -> 1.2f
    3 -> 1.8f
    4 -> 2.4f
    else -> CRITICAL_WEIGHT
}

/**
 * English scam phrases in "phrase form" (see [phraseText]) with their log-odds weight. Words common
 * in ordinary chat stay at +1.0; phrases that are almost only ever scams get up to +3.0.
 */
internal val PHRASES: List<Pair<String, Float>> = listOf(
    "free nitro" to 3.0f,
    "free discord nitro" to 3.0f,
    "nitro for free" to 3.0f,
    "nitro giveaway" to 2.5f,
    "steam gift card" to 2.0f,
    "free steam gift" to 2.5f,
    "accidentally reported" to 3.0f,
    "account will be disabled" to 2.5f,
    "account will be banned" to 2.0f,
    "account will be terminated" to 2.0f,
    "verify your account" to 1.5f,
    "who is first" to 1.5f,
    "whos first" to 1.5f,
    "first 100 users" to 2.0f,
    "airdrop" to 1.0f,
    "claim your" to 2.0f,
    "crypto casino" to 2.5f,
    "promo code" to 1.0f,
    "withdraw" to 1.0f,
    "withdrawal" to 1.0f,
    "dm me for" to 1.5f,
    "check my bio" to 1.5f,
    "nudes" to 1.5f,
    "onlyfans leak" to 2.5f,
    "try my game" to 2.5f,
    "test my game" to 2.5f,
    "discord staff" to 1.0f,
    "free robux" to 3.0f,
    "free vbucks" to 2.5f,
    "free v bucks" to 2.5f,
    "giving away my inventory" to 2.0f,
    "hot singles" to 2.5f,
    "guaranteed profit" to 3.0f,
    "double your money" to 2.5f,
    "investment opportunity" to 1.5f,
    // Added in Task E (golden corpus tuning).
    "youve been gifted" to 2.0f,
    "you have been gifted" to 2.0f,
    "gifted you" to 1.0f,
    "accidentally sent you" to 2.0f,
    "sent you a trade offer by mistake" to 2.0f,
    "send it back" to 1.0f,
    "claim it" to 1.0f,
    "claim here" to 1.5f,
    "claim now" to 1.5f,
    "login with discord" to 1.5f,
    "log in with discord" to 1.5f,
    "login with steam" to 1.5f,
    "log in with steam" to 1.5f,
    "log in through steam" to 1.5f,
    "sign in with steam" to 1.5f,
    "sorry to bother you" to 1.0f,
    "vote for my" to 1.0f,
    "vote for me" to 1.0f,
    "vote for our team" to 1.5f,
    "rate my team" to 1.5f,
    "giving away my" to 1.5f,
    "is giving away" to 1.5f,
    "is that you in" to 2.5f,
    "is this you in" to 2.5f,
    "account has been compromised" to 1.5f,
    "account was flagged" to 1.5f,
    "suspicious activity" to 1.0f,
    "has been limited" to 1.5f,
    "youve been selected" to 1.5f,
    "you have been selected" to 1.5f,
    "you got selected" to 1.5f,
    "free skins" to 1.5f,
    "free cases" to 1.5f,
    "free gift" to 1.5f,
    "free crypto" to 2.0f,
    "free mint" to 2.0f,
    "need testers" to 1.0f,
    "beta testers" to 1.0f,
    "connect your wallet" to 2.0f,
    "connect wallet" to 2.0f,
    "nitro generator" to 2.5f,
    "code generator" to 1.0f,
    "cheap nitro" to 2.0f,
    "cheap discord nitro" to 2.0f,
    "no human verification" to 2.0f,
    "100 working" to 1.5f,
    "send me your token" to 2.5f,
    "your password" to 1.0f,
    "scan this qr" to 2.0f,
    "make easy money" to 1.5f,
    "easy money" to 1.0f,
    "daily returns" to 1.5f,
    "pump group" to 1.5f,
    "leaked content" to 1.5f,
    "teen leak" to 2.5f,
    "private pics" to 1.5f,
    "job for you" to 1.0f,
    "cashed out" to 1.0f,
    "accidently reported" to 3.0f,
    "trust and safety" to 1.5f,
    "trust safety" to 1.5f,
    "login to claim" to 2.0f,
    "log in to claim" to 2.0f,
    "reported you by accident" to 2.5f,
)

/** Invisible characters used to split words past filters. */
private fun isZeroWidth(c: Int): Boolean = when (c) {
    0x00AD, 0x180E, in 0x200B..0x200F, in 0x2060..0x2064, 0xFEFF -> true
    else -> false
}

private val nfkc: Normalizer2 = Normalizer2.getNFKCInstance()

private fun isAscii(s: String): Boolean = s.all { it.code < 0x80 }

/** Rust's `char::to_lowercase` (full, context-free mapping), appended code point by code point. */
internal fun appendLowercase(out: StringBuilder, cp: Int) {
    if (cp < 0x80) {
        out.append(if (cp in 'A'.code..'Z'.code) (cp + 32).toChar() else cp.toChar())
        return
    }
    // A one-code-point string has no context, so Java's final-sigma rule cannot fire (Rust has none).
    out.append(String(Character.toChars(cp)).lowercase(java.util.Locale.ROOT))
}

/** NFKC, lowercase and zero-width characters removed (no leetspeak folding). */
private fun clean(text: String): String {
    // Latency: NFKC is the identity on ASCII and no zero-width character is ASCII.
    if (isAscii(text)) return asciiLowercase(text)
    val normalized = nfkc.normalize(text)
    val lower = StringBuilder(normalized.length)
    var i = 0
    while (i < normalized.length) {
        val cp = normalized.codePointAt(i)
        appendLowercase(lower, cp)
        i += Character.charCount(cp)
    }
    // Zero-width characters are removed after lowercasing, as in Rust.
    val out = StringBuilder(lower.length)
    i = 0
    while (i < lower.length) {
        val cp = lower.codePointAt(i)
        if (!isZeroWidth(cp)) out.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    return out.toString()
}

/** Rust's `Ipv4Addr::from_str`: four decimal octets, no leading zeros, ASCII only. */
private fun isIpv4(s: String): Boolean {
    val parts = s.split('.')
    if (parts.size != 4) return false
    return parts.all { p ->
        p.length in 1..3 && p.all { it in '0'..'9' } && (p.length == 1 || p[0] != '0') && p.toInt() <= 255
    }
}

private fun isUrlHostDelimiter(c: Char): Boolean = c == '/' || c == '?' || c == '#' || c == ')' || c == ']' || c == '>' || c == ':'

private fun trimStartNonAlnum(s: String): String {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (isRustAlphanumeric(cp)) break
        i += Character.charCount(cp)
    }
    return s.substring(i)
}

private fun trimEndNonAlnum(s: String): String {
    var end = s.length
    while (end > 0) {
        val cp = s.codePointBefore(end)
        if (isRustAlphanumeric(cp)) break
        end -= Character.charCount(cp)
    }
    return s.substring(0, end)
}

/**
 * True if [tokIn] (already lowercase) looks like a URL or bare domain: it has a scheme, starts with
 * `www.`, or its host part is an IPv4 address or ends in a known public suffix.
 */
internal fun looksLikeUrl(tokIn: String): Boolean {
    if (tokIn.contains("://") || tokIn.startsWith("www.")) return true
    val tok = trimStartNonAlnum(tokIn)
    val firstPart = tok.substring(0, tok.indexOfFirst(::isUrlHostDelimiter).let { if (it < 0) tok.length else it })
    val host = trimEndNonAlnum(firstPart)
    if (!host.contains('.')) return false
    if (isIpv4(host)) return true
    val labels = host.split('.')
    if (labels.any { it.isEmpty() }) return false
    var i = 0
    while (i < host.length) {
        val cp = host.codePointAt(i)
        if (!(isRustAlphanumeric(cp) || cp == '-'.code || cp == '.'.code)) return false
        i += Character.charCount(cp)
    }
    val suffix = Psl.suffix(host) ?: return false
    // A host that is itself a suffix has as many labels as its suffix.
    return suffix.known && suffix.labels != labels.size
}

private fun foldLeet(c: Char): Char = when (c) {
    '0' -> 'o'
    '1' -> 'i'
    '3' -> 'e'
    '4' -> 'a'
    '5' -> 's'
    '7' -> 't'
    '@' -> 'a'
    else -> c
}

private fun hasAlphabetic(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (Character.isAlphabetic(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

/**
 * Folds leetspeak in one whitespace-free token. URLs, Discord mentions (`<@…>`) and tokens without
 * any letter (plain numbers such as `100`) are left untouched. The text of a markdown link
 * `[text](url)` is folded, its URL is not.
 */
private fun foldToken(tok: String, out: StringBuilder) {
    val i = tok.indexOf("](")
    if (i >= 0) {
        foldToken(tok.substring(0, i), out)
        out.append("](")
        foldToken(tok.substring(i + 2), out)
        return
    }
    if (tok.startsWith('<') || looksLikeUrl(tok) || !hasAlphabetic(tok)) {
        out.append(tok)
    } else {
        // Only ASCII characters change, so a per-UTF-16-unit map keeps surrogate pairs intact.
        for (c in tok) out.append(foldLeet(c))
    }
}

/**
 * NFKC, lowercase, strip zero-width characters, fold leetspeak outside URLs
 * (0→o 1→i 3→e 4→a 5→s 7→t @→a), collapse whitespace.
 *
 * Folding applies per whitespace-separated token and only to tokens that contain a letter, so plain
 * numbers (`100`), URLs, bare domains and mentions keep their digits.
 */
fun normalizeText(text: String): String = foldCleaned(clean(text))

/** [normalizeText] on text that has already been through [clean] (`contentSignals` needs both and NFKC is the expensive part). */
private fun foldCleaned(cleaned: String): String {
    val out = StringBuilder(cleaned.length)
    for (tok in rustSplitWhitespace(cleaned)) {
        if (out.isNotEmpty()) out.append(' ')
        foldToken(tok, out)
    }
    return out.toString()
}

/**
 * True if [normalized] (a [normalizePhrase] result) is exactly one of the built-in bank phrases. Only the bank
 * ([PHRASES]) is compared: critical phrases and funnel patterns are regex-like patterns, not phrases, and are not.
 */
fun isBuiltInPhrase(normalized: String): Boolean = PHRASES.any { it.first == normalized }

/**
 * A phrase in the form the phrase bank matches against: [normalizeText] then [phraseText] (lowercase, no URLs, apostrophes
 * dropped, punctuation turned into single spaces, leetspeak folded). Case, spacing, punctuation, fullwidth and look-alike
 * spellings of the same words give the same result; text with no letter or digit gives `""`.
 */
fun normalizePhrase(text: String): String = phraseText(normalizeText(text))

/**
 * Text used for phrase matching: normalized text without URLs, with apostrophes removed and every
 * other non-alphanumeric character turned into a single space.
 */
internal fun phraseText(normalized: String): String {
    val words = StringBuilder(normalized.length)
    fun pushPart(part: String) {
        if (looksLikeUrl(part)) {
            words.append(' ')
            return
        }
        var i = 0
        while (i < part.length) {
            val c = part.codePointAt(i)
            if (isRustAlphanumeric(c)) {
                words.appendCodePoint(c)
            } else if (c != '\''.code && c != 0x2019) {
                words.append(' ')
            }
            i += Character.charCount(c)
        }
        words.append(' ')
    }
    for (tok in rustSplitWhitespace(normalized)) {
        var rest = tok
        while (true) {
            val i = rest.indexOf("](")
            if (i < 0) break
            pushPart(rest.substring(0, i))
            rest = rest.substring(i + 2)
        }
        pushPart(rest)
    }
    return rustSplitWhitespace(words.toString()).joinToString(" ")
}

/** True if [phrase] (phrase form) occurs in [text] (phrase form) as whole words; a trailing plural `s` still counts as a boundary. */
private fun containsPhrase(text: String, phrase: String): Boolean {
    if (phrase.isEmpty()) return false
    var from = text.indexOf(phrase)
    while (from >= 0) {
        val end = from + phrase.length
        val startOk = from == 0 || text[from - 1] == ' '
        val endOk = end == text.length || text[end] == ' ' ||
            (text[end] == 's' && (end + 1 == text.length || text[end + 1] == ' '))
        if (startOk && endOk) return true
        from = text.indexOf(phrase, from + 1)
    }
    return false
}

/**
 * Indices into [PHRASES] of the distinct whole-word phrases in [text] (phrase form), ascending. A
 * trailing plural `s` still counts as a word boundary. Every occurrence of every phrase is
 * considered, overlapping ones too (Rust's `find_overlapping_iter`).
 */
private fun phraseHits(text: String): List<Int> {
    val hits = ArrayList<Int>()
    for ((idx, entry) in PHRASES.withIndex()) {
        if (containsPhrase(text, entry.first)) hits += idx
    }
    return hits
}

/**
 * The server's custom phrases found in [text] (phrase form): the same word-boundary and overlapping-match rules as the
 * phrase bank, a phrase counted once however often it occurs, the strongest [MAX_PHRASE_HITS] (weight descending, then
 * list order). Selected apart from the built-in phrases so a custom phrase can never push a built-in one out.
 */
private fun customPhraseHits(text: String, phrases: List<CustomPhrase>): List<CustomPhrase> {
    if (phrases.isEmpty() || text.isEmpty()) return emptyList()
    val seen = HashSet<String>()
    return phrases.asSequence()
        .take(MAX_CUSTOM_PHRASES)
        .filter { it.normalized.isNotEmpty() && seen.add(it.normalized) && containsPhrase(text, it.normalized) }
        .withIndex()
        .sortedWith(compareByDescending<IndexedValue<CustomPhrase>> { it.value.weight.coerceIn(1, 5) }.thenBy { it.index })
        .take(MAX_PHRASE_HITS)
        .map { it.value }
        .toList()
}

/** True if [needle] occurs in [hay] not glued to a preceding domain label character (non-overlapping matches, as `match_indices`). */
private fun containsAtLabelStart(hay: String, needle: String): Boolean {
    var i = hay.indexOf(needle)
    while (i >= 0) {
        val beforeOk = i == 0 || Character.codePointBefore(hay, i).let { !(isRustAlphanumeric(it) || it == '-'.code) }
        val after = i + needle.length
        val afterOk = after < hay.length && isRustAlphanumeric(hay.codePointAt(after))
        if (beforeOk && afterOk) return true
        i = hay.indexOf(needle, after)
    }
    return false
}

private val INVITE_PREFIXES = listOf("discord.gg/", "discord.com/invite/", "discordapp.com/invite/", "dsc.gg/")

private fun isInviteUrl(u: Link): Boolean {
    val raw = asciiLowercase(u.raw)
    return when (u.host) {
        "discord.gg", "dsc.gg" -> true
        else -> (u.registrable == "discord.com" || u.registrable == "discordapp.com") && raw.contains("/invite/")
    }
}

/** A link to a Discord user profile: `discord.com/users/<id>` (also `discordapp.com`). */
internal fun isProfileUrl(u: Link): Boolean {
    if (u.registrable != "discord.com" && u.registrable != "discordapp.com") return false
    val raw = asciiLowercase(u.raw)
    val m = "/users/"
    var i = raw.indexOf(m)
    while (i >= 0) {
        val after = i + m.length
        if (after < raw.length && raw[after] in '0'..'9') return true
        i = raw.indexOf(m, after)
    }
    return false
}

private fun hasInvite(cleaned: String, urls: List<Link>): Boolean =
    urls.any(::isInviteUrl) || INVITE_PREFIXES.any { containsAtLabelStart(cleaned, it) }

/** `@everyone` / `@here` as a whole word. */
private fun hasEveryone(cleaned: String): Boolean = listOf("@everyone", "@here").any { n ->
    var i = cleaned.indexOf(n)
    var found = false
    while (i >= 0 && !found) {
        val beforeOk = i == 0 || !isRustAlphanumeric(Character.codePointBefore(cleaned, i))
        val after = i + n.length
        val afterOk = after >= cleaned.length || !isRustAlphanumeric(cleaned.codePointAt(after))
        found = beforeOk && afterOk
        i = cleaned.indexOf(n, after)
    }
    found
}

private fun signal(kind: SignalKind, weight: Float, key: String, args: List<Pair<String, String>> = emptyList()) =
    Signal(kind, weight, Reason(key, args))

internal fun saturatingAdd(a: Long, b: Long): Long {
    val s = a + b
    return if (((a xor s) and (b xor s)) < 0) (if (a < 0) Long.MIN_VALUE else Long.MAX_VALUE) else s
}

internal fun saturatingSub(a: Long, b: Long): Long {
    val d = a - b
    return if (((a xor b) and (a xor d)) < 0) (if (a < 0) Long.MIN_VALUE else Long.MAX_VALUE) else d
}

/**
 * Mention counts are Rust `usize` clamped to [Long.MAX_VALUE] on the way in; the clamp value stands
 * for "u64::MAX or anything above Long.MAX_VALUE" and prints as Rust's `usize::MAX`.
 */
private fun mentionCountText(n: Long): String = if (n == Long.MAX_VALUE) ULong.MAX_VALUE.toString() else n.toString()

/**
 * Scam phrases, invites, mass mentions, `@everyone`, account age, recent join and prior
 * punishments. [now] is unix seconds.
 */
fun contentSignals(input: MessageInput, urls: List<Link>, lists: GuildLists, now: Long): List<Signal> {
    val signals = ArrayList<Signal>()
    val cleaned = clean(input.content)

    val text = phraseText(foldCleaned(cleaned))
    val words = Words(text)
    val hits = phraseHits(text)
        .sortedWith(compareByDescending<Int> { PHRASES[it].second }.thenBy { it })
        .take(MAX_PHRASE_HITS)
    for (i in hits) {
        val (phrase, weight) = PHRASES[i]
        signals += signal(SignalKind.ScamPhrase, weight, KEY_PHRASE, listOf("phrase" to phrase))
    }

    // Critical phrases and the funnel. A message that talks *about* scams (a warning, a joke, a
    // quote) gets neither the critical floor nor the funnel bonus.
    val critical = CRITICAL.firstOrNull { it.pattern.isMatch(words) }
    val funnel = funnelHits(words)
    val discussion = (critical != null || funnel.isNotEmpty()) && isDiscussion(words)
    // The server's own phrases only add signals: they never count as a bank phrase for the critical fallback below.
    val customHits = customPhraseHits(text, lists.customPhrases)
    // Together the server's phrases add at most CRITICAL_WEIGHT (3.0), so common words can never add up to a flag:
    // above that the weights are scaled down proportionally.
    val rawWeights = customHits.map { customPhraseWeight(it.weight) }
    val rawSum = rawWeights.sum()
    val factor = if (rawSum > CRITICAL_WEIGHT) CRITICAL_WEIGHT / rawSum else 1.0f
    for ((i, c) in customHits.withIndex()) {
        signals += signal(SignalKind.CustomPhrase, rawWeights[i] * factor, KEY_CUSTOM_PHRASE, listOf("phrase" to c.normalized))
    }
    var phraseHit = hits.isNotEmpty()
    if (critical != null) {
        // Only the unquoted part counts: "they always say 'i accidentally reported you'".
        val outsideQuotes = {
            if (!hasQuote(cleaned)) {
                true
            } else {
                val unquoted = phraseText(foldCleaned(stripQuoted(cleaned)))
                critical.pattern.isMatch(Words(unquoted))
            }
        }
        if (!discussion && outsideQuotes()) {
            phraseHit = true
            signals += signal(SignalKind.CriticalPhrase, CRITICAL_WEIGHT, KEY_CRITICAL, listOf("phrase" to critical.label))
        } else if (!phraseHit) {
            // Fallback: an ordinary scam phrase (never on top of a bank phrase).
            phraseHit = true
            signals += signal(SignalKind.ScamPhrase, critical.fallbackWeight, KEY_PHRASE, listOf("phrase" to critical.label))
        }
    }

    for (f in funnel) signals += signal(SignalKind.SocialFunnel, FUNNEL_WEIGHT, f.reasonKey)
    val profile = urls.any(::isProfileUrl)
    if (profile) signals += signal(SignalKind.ProfileRedirect, PROFILE_LINK_WEIGHT, KEY_PROFILE)
    val steps = funnel.size + if (profile) 1 else 0
    if (!discussion && funnel.isNotEmpty() && steps >= 2) {
        signals += signal(SignalKind.SocialFunnel, FUNNEL_COMBO_WEIGHT, KEY_FUNNEL_COMBO, listOf("count" to steps.toString()))
    }

    val invite = hasInvite(cleaned, urls)
    if (invite && !lists.allowInvites) signals += signal(SignalKind.DiscordInvite, INVITE_WEIGHT, KEY_INVITE)

    val mentions = saturatingAdd(input.mentionCount, input.roleMentionCount)
    if (mentions >= MASS_MENTION_MIN) {
        signals += signal(SignalKind.MassMention, MASS_MENTION_WEIGHT, KEY_MASS_MENTION, listOf("count" to mentionCountText(mentions)))
    }

    if (hasEveryone(cleaned)) signals += signal(SignalKind.EveryoneAttempt, EVERYONE_WEIGHT, KEY_EVERYONE)

    // Author signals only amplify a message that already carries a link or a scam phrase
    // (including a critical phrase or a funnel step).
    val hasLink = urls.isNotEmpty() || invite
    // A custom phrase alone does not unlock these: a new member saying a common word must not jump to a flag.
    if (!(hasLink || phraseHit || funnel.isNotEmpty())) return signals

    val age = maxOf(saturatingSub(now, input.accountCreatedAt), 0L)
    if (age < NEW_ACCOUNT_SECS) {
        signals += signal(SignalKind.NewAccount, NEW_ACCOUNT_WEIGHT, KEY_NEW_ACCOUNT, listOf("hours" to (age / 3_600).toString()))
    }

    input.joinedAt?.let { joined ->
        val since = maxOf(saturatingSub(now, joined), 0L)
        if (since < RECENT_JOIN_SECS) {
            signals += signal(SignalKind.RecentlyJoined, RECENT_JOIN_WEIGHT, KEY_RECENT_JOIN, listOf("minutes" to (since / 60).toString()))
        }
    }

    if (input.priorPunishments > 0) {
        val weight = minOf(minOf(input.priorPunishments, 100).toFloat() * PRIOR_PUNISHMENT_WEIGHT, PRIOR_PUNISHMENT_CAP)
        signals += signal(SignalKind.PriorPunishments, weight, KEY_PRIOR, listOf("count" to input.priorPunishments.toString()))
    }

    return signals
}
