package net.polarsystems.polarbot.moderation

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import java.math.BigInteger
import java.time.Duration

const val MAX_TIMEOUT_DAYS = 28L

/** Why a duration was refused (Rust `DurationError`). */
sealed interface DurationError {
    data object Empty : DurationError
    data object Invalid : DurationError
    data object Zero : DurationError
    data class TooLong(val maxDays: Long = MAX_TIMEOUT_DAYS) : DurationError
}

/** Result of [parseDurationResult] (Rust `Result<Duration, DurationError>`). */
sealed interface DurationParse {
    data class Ok(val duration: Duration) : DurationParse
    data class Err(val error: DurationError) : DurationParse
}

private const val MINUTE = 60L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR
private const val WEEK = 7 * DAY
private const val MAX_SECS = MAX_TIMEOUT_DAYS * DAY

private fun isAsciiWhitespace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000C' || c == '\r'

/**
 * One or more `<int><unit>` (s, m, h, d, w), case-insensitive, spaces allowed between parts. Total must be > 0 and
 * <= 28 days. The number must be directly followed by its unit (`"1 h"` is invalid). A number too large to represent is
 * `TooLong`, since it is well-formed but exceeds the maximum (Rust `parse_duration`).
 */
fun parseDurationResult(input: String): DurationParse {
    val s = rustTrim(input)
    if (s.isEmpty()) return DurationParse.Err(DurationError.Empty)
    var i = 0
    var total = BigInteger.ZERO
    while (i < s.length) {
        if (isAsciiWhitespace(s[i])) {
            i++
            continue
        }
        val start = i
        while (i < s.length && s[i] in '0'..'9') i++
        if (i == start || i == s.length) return DurationParse.Err(DurationError.Invalid)
        val unit = when (s[i].lowercaseChar().takeIf { it.code < 128 }) {
            's' -> 1L
            'm' -> MINUTE
            'h' -> HOUR
            'd' -> DAY
            'w' -> WEEK
            else -> return DurationParse.Err(DurationError.Invalid)
        }
        // Exact arithmetic: anything past the maximum is TooLong, but the rest of the input is still validated first.
        total += BigInteger(s.substring(start, i)) * BigInteger.valueOf(unit)
        i++
    }
    if (total > BigInteger.valueOf(MAX_SECS)) return DurationParse.Err(DurationError.TooLong())
    if (total.signum() == 0) return DurationParse.Err(DurationError.Zero)
    return DurationParse.Ok(Duration.ofSeconds(total.toLong()))
}

/** [parseDurationResult] without the reason: `null` for anything refused. */
fun parseDuration(s: String): Duration? = (parseDurationResult(s) as? DurationParse.Ok)?.duration

/** The duration, or throws [ModException.InvalidDuration] (`err-invalid-duration` / `err-duration-too-long`). */
fun requireDuration(s: String): Duration = when (val r = parseDurationResult(s)) {
    is DurationParse.Ok -> r.duration
    is DurationParse.Err -> throw ModException.InvalidDuration(r.error)
}

private val UNITS = listOf(
    WEEK to "duration-weeks",
    DAY to "duration-days",
    HOUR to "duration-hours",
    MINUTE to "duration-minutes",
    1L to "duration-seconds",
)

/**
 * E.g. "1 h 30 min" (units translated via `duration-*` keys). Largest units first, zero parts skipped; a zero duration
 * formats as `duration-seconds` with n = 0.
 */
fun formatDuration(d: Duration, loc: Locale, tr: Translator): String {
    fun unit(key: String, n: Long) = tr.t(loc, key, mapOf("n" to n))
    var rest = d.seconds
    if (rest == 0L) return unit("duration-seconds", 0)
    val parts = ArrayList<String>()
    for ((size, key) in UNITS) {
        val n = rest / size
        rest %= size
        if (n > 0) parts += unit(key, n)
    }
    return parts.joinToString(" ")
}
