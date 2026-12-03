package net.polarsystems.scan

/**
 * Word patterns with gaps: critical scam phrases, the "move off Discord" funnel and the discussion
 * guard. Port of `patterns.rs`; see there for the syntax (`(a|b c)` groups, `~N` gaps).
 */

/** Rust's `char::is_whitespace` (Unicode White_Space). */
internal fun isRustWhitespace(c: Char): Boolean = when (c.code) {
    in 0x09..0x0D, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
    else -> false
}

/** Rust's `char::is_alphanumeric` (Alphabetic or Numeric). */
internal fun isRustAlphanumeric(cp: Int): Boolean =
    Character.isAlphabetic(cp) || when (Character.getType(cp)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
        else -> false
    }

internal fun rustSplitWhitespace(s: String): List<String> {
    val out = mutableListOf<String>()
    var start = -1
    for (i in s.indices) {
        if (isRustWhitespace(s[i])) {
            if (start >= 0) {
                out += s.substring(start, i)
                start = -1
            }
        } else if (start < 0) {
            start = i
        }
    }
    if (start >= 0) out += s.substring(start)
    return out
}

private fun rustTrim(s: String): String = s.trim(::isRustWhitespace)

private fun rustTrimStart(s: String): String = s.trimStart(::isRustWhitespace)

/**
 * A message in phrase form, split into words, with a set of its words so a pattern whose steps
 * cannot all occur is rejected without scanning.
 */
class Words(phraseText: String) {
    internal val list: List<String> = rustSplitWhitespace(phraseText)
    internal val set: Set<String> = list.toHashSet()

    val size: Int get() = list.size

    fun isEmpty(): Boolean = list.isEmpty()
}

/** One step: its alternatives (each a word sequence) and the gap allowed before it. */
private class Step(val gap: Int, val alts: List<List<String>>)

/** A parsed pattern. */
class Pattern private constructor(private val steps: List<Step>) {
    /** Whether the pattern occurs anywhere in [words]. */
    fun isMatch(words: Words): Boolean {
        val possible = steps.all { step -> step.alts.any { alt -> alt.all { it in words.set } } }
        return possible && words.list.indices.any { matchAt(words.list, 0, it, true) }
    }

    /** Step [i] starting at [pos] (the first step must start exactly there). */
    private fun matchAt(words: List<String>, i: Int, pos: Int, first: Boolean): Boolean {
        val step = steps.getOrNull(i) ?: return true
        val maxSkip = if (first) 0 else step.gap
        return (0..maxSkip).any { skip ->
            val at = pos + skip
            step.alts.any { alt ->
                val end = at + alt.size
                end <= words.size &&
                    alt.indices.all { words[at + it] == alt[it] } &&
                    matchAt(words, i + 1, end, false)
            }
        }
    }

    companion object {
        /** `null` for an empty pattern, an unbalanced group or a bad gap. */
        fun parse(src: String): Pattern? {
            val steps = mutableListOf<Step>()
            var gap = 0
            var rest = rustTrim(src)
            while (rest.isNotEmpty()) {
                if (rest.startsWith('~')) {
                    val r = rest.substring(1)
                    val end = r.indexOf(' ').let { if (it < 0) r.length else it }
                    gap = parseUsize(r.substring(0, end)) ?: return null
                    rest = rustTrimStart(r.substring(end))
                    continue
                }
                val alts: List<List<String>>
                val after: String
                if (rest.startsWith('(')) {
                    val r = rest.substring(1)
                    val close = r.indexOf(')')
                    if (close < 0) return null
                    alts = r.substring(0, close).split('|').map { rustSplitWhitespace(it) }
                    if (alts.any { it.isEmpty() }) return null
                    after = r.substring(close + 1)
                } else {
                    val end = rest.indexOf(' ').let { if (it < 0) rest.length else it }
                    val word = rest.substring(0, end)
                    if (word.any { it == '(' || it == ')' || it == '|' }) return null
                    alts = listOf(listOf(word))
                    after = rest.substring(end)
                }
                steps += Step(gap, alts)
                gap = 0
                rest = rustTrimStart(after)
            }
            return if (steps.isNotEmpty() && gap == 0) Pattern(steps) else null
        }

        /** Rust's `usize::from_str`: optional `+`, ASCII digits only. */
        private fun parseUsize(s: String): Int? {
            val digits = if (s.startsWith('+')) s.substring(1) else s
            if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
            return digits.toIntOrNull()
        }
    }
}

/**
 * A critical phrase: its label (shown as the reason), the pattern, and the weight it gets as an
 * ordinary scam phrase when the message talks about scams.
 */
class Critical(val label: String, val pattern: Pattern, val fallbackWeight: Float)

internal class CriticalSrc(val label: String, val src: String, val weight: Float)

internal val CRITICAL_SRC: List<CriticalSrc> = listOf(
    CriticalSrc(
        "i accidentally reported you",
        "(i|1) (accidentally|accidently|mistakenly) reported (you|u|your account|your acc|ur account|ur acc)",
        2.5f,
    ),
    CriticalSrc(
        "i reported you by accident",
        "(i|1) reported (you|u|your account|ur account) by (accident|mistake)",
        2.5f,
    ),
    CriticalSrc(
        "your account will be disabled … verify",
        "(your|ur) (account|acc) (will be|is going to be|will get|gonna be|is about to be|might be) " +
            "(disabled|banned|terminated|suspended|deleted|locked) ~15 (verify|verification|appeal)",
        2.0f,
    ),
    CriticalSrc(
        "add my friend … discord staff … unban",
        "add my friend ~10 (discord staff|discord admin|discord moderator|discord mod|discord " +
            "employee|discord support|trust and safety) ~15 (fix|unban|sort|resolve)",
        2.0f,
    ),
    CriticalSrc(
        "verify your account to avoid a ban",
        "verify (your|ur) (account|acc) to avoid ~2 (ban|banned|suspension|termination)",
        2.0f,
    ),
    CriticalSrc(
        "steam support … reported you",
        "steam (support|admin|admins|staff|moderator|moderators|security) ~10 (reported you|" +
            "reported your|reported ur|you were reported|your account was reported|your account has " +
            "been reported|your account got reported)",
        2.0f,
    ),
    CriticalSrc(
        "quitting cs … giving away my skins",
        "(im|i am) quitting (cs|csgo|cs2|cs go|counter strike) ~10 giving away ~3 " +
            "(skins|skin|inventory)",
        2.0f,
    ),
)

/** The critical phrases, parsed once. */
val CRITICAL: List<Critical> = CRITICAL_SRC.mapNotNull { s ->
    Pattern.parse(s.src)?.let { Critical(s.label, it, s.weight) }
}

/**
 * Words and phrases that show a message is about a scam (a warning, a joke, a report): a critical
 * phrase in it falls back to an ordinary phrase weight and the funnel bonus is not given.
 */
internal val DISCUSSION_SRC: List<String> = listOf(
    "(scam|scams|scammer|scammers|scammed|scamming|scammy|psa|beware|phishing|phish)",
    "watch out",
    "someone sent me",
    "got this dm",
    "got a dm",
    "got this message",
    "(dont|do not|never) fall for",
    "(report|block) ~3 (them|him|her|it|anyone)",
)

internal val DISCUSSION: List<Pattern> = DISCUSSION_SRC.mapNotNull { Pattern.parse(it) }

/** Whether the message talks about scams rather than being one. */
fun isDiscussion(words: Words): Boolean = DISCUSSION.any { it.isMatch(words) }

/** The steps of the "move off Discord" funnel. Each counts once per message. */
enum class Funnel(val reasonKey: String) {
    /** Snapchat / Telegram / WhatsApp ... "in my bio", "add me", "hmu". */
    OffPlatform("scan-reason-funnel-off-platform"),

    /** "texting you from my alt account because I was too shy". */
    AltShy("scan-reason-funnel-alt-shy"),

    /** "text me on my personal/main account". */
    PersonalAccount("scan-reason-funnel-personal-account"),

    /** Cold-contact opener: "saw you were online", "hope I'm not bothering you". */
    ColdOpener("scan-reason-funnel-cold-opener"),
    ;

    companion object {
        val ALL: List<Funnel> = entries
    }
}

private const val APPS = "(snap|snapchat|telegram|whatsapp|kik|insta|instagram)"

internal val FUNNEL: List<Pair<Funnel, Pattern>> = listOf(
    Funnel.OffPlatform to "$APPS ~8 (bio|add me|text me|hmu|dm me|message me|hit me up)",
    Funnel.OffPlatform to "(add|text|hmu|message|msg|dm|talk|chat|hit me up) ~3 on $APPS",
    Funnel.AltShy to "(alt|alt account|alt acc|second account|other account|new account) ~8 (shy|nervous)",
    Funnel.PersonalAccount to "(text|dm|message|msg|add|hmu|talk to) me on my (personal|main|real|other|private) " +
        "(acc|account|discord)",
    Funnel.ColdOpener to "(saw|seen|noticed|see) (you|u) ~2 online",
    Funnel.ColdOpener to "hope (im|i am) not bothering (you|u)",
).mapNotNull { (f, s) -> Pattern.parse(s)?.let { f to it } }

/** The distinct funnel steps in [words], in [Funnel.ALL] order. */
fun funnelHits(words: Words): List<Funnel> =
    Funnel.ALL.filter { f -> FUNNEL.any { (g, p) -> g == f && p.isMatch(words) } }

private val QUOTES = "\"“”„«»`'‘’".toSet()

/** Whether [text] has any quote character (otherwise [stripQuoted] changes nothing). */
fun hasQuote(text: String): Boolean = text.any { it in QUOTES }

/**
 * [text] without the parts in quotes: `"..."`, curly quotes, `<<...>>`, backticks and single quotes
 * used as quotes (at word edges, never an apostrophe inside a word such as `i'm`). An unterminated
 * quote is kept.
 */
fun stripQuoted(text: String): String {
    val chars = text.codePoints().toArray()
    val out = StringBuilder(text.length)
    var i = 0
    while (i < chars.size) {
        val c = chars[i]
        val prevAlnum = i > 0 && isRustAlphanumeric(chars[i - 1])
        val closer: Int? = when (c.toChar().takeIf { c <= 0xFFFF }) {
            '"' -> '"'.code
            '“', '”', '„' -> '”'.code
            '«' -> '»'.code
            '`' -> '`'.code
            '\'', '‘', '’' -> if (!prevAlnum) '\''.code else null
            else -> null
        }
        if (closer == null) {
            out.appendCodePoint(c)
            i++
            continue
        }
        var close = -1
        for (j in i + 1 until chars.size) {
            val d = chars[j]
            val nextAlnum = j + 1 < chars.size && isRustAlphanumeric(chars[j + 1])
            val hit = when (closer) {
                '"'.code -> d == '"'.code || d == '”'.code
                '”'.code -> d == '”'.code || d == '“'.code || d == '"'.code
                '\''.code -> (d == '\''.code || d == '’'.code || d == '‘'.code) && !nextAlnum
                else -> d == closer
            }
            if (hit) {
                close = j
                break
            }
        }
        if (close >= 0) {
            out.append(' ')
            i = close + 1
        } else {
            out.appendCodePoint(c)
            i++
        }
    }
    return out.toString()
}
