package net.polarsystems.polarbot.moderation

import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DurationTest {
    private fun ok(secs: Long) = DurationParse.Ok(Duration.ofSeconds(secs))
    private fun err(e: DurationError) = DurationParse.Err(e)
    private fun p(s: String) = parseDurationResult(s)
    private val tooLong = err(DurationError.TooLong(28))

    @Test
    fun parsesSimpleAndCompound() {
        assertEquals(ok(600), p("10m"))
        assertEquals(ok(5400), p("1h30m"))
        assertEquals(ok(5400), p("1H 30M"))
    }

    @Test
    fun rejectsBadDurations() {
        assertEquals(err(DurationError.Empty), p(""))
        assertEquals(err(DurationError.Empty), p("   "))
        assertEquals(err(DurationError.Invalid), p("abc"))
        assertEquals(err(DurationError.Zero), p("0m"))
        assertEquals(tooLong, p("29d"))
        assertEquals(err(DurationError.Invalid), p("5x"))
        assertEquals(err(DurationError.Invalid), p("m"))
        assertEquals(err(DurationError.Invalid), p("10"))
        assertEquals(err(DurationError.Invalid), p("1 h"))
        assertEquals(err(DurationError.Invalid), p("-5m"))
        assertEquals(tooLong, p("99999999999999999999999m"))
    }

    @Test
    fun maxIs28Days() {
        assertEquals(ok(28 * 86_400), p("28d"))
        assertEquals(ok(28 * 86_400), p("4w"))
        assertEquals(tooLong, p("4w1s"))
    }

    @Test
    fun edgesMatchRust() {
        // Malformed input stays Invalid even after the total is known to be too long.
        assertEquals(err(DurationError.Invalid), p("99999999999999999999999m 5x"))
        assertEquals(err(DurationError.Invalid), p("99999999999999999999999m 5"))
        assertEquals(ok(90), p("90s"))
        assertEquals(err(DurationError.Invalid), p("90"))
        assertEquals(ok(3), p("1s1s1s"))
        assertEquals(ok(600 + 1), p("\t10m\n1s "))
        assertEquals(err(DurationError.Zero), p("0s0m"))
        assertEquals(err(DurationError.Invalid), p("1é"))
        assertEquals(err(DurationError.Invalid), p("١m")) // non-ASCII digit
        assertEquals(ok(60), p(" 1m ")) // Unicode space is trimmed like Rust `trim`
    }

    @Test
    fun nullableAndThrowingForms() {
        assertEquals(Duration.ofSeconds(600), parseDuration("10m"))
        assertNull(parseDuration("0m"))
        assertNull(parseDuration("29d"))
        assertEquals(Duration.ofSeconds(60), requireDuration("1m"))
        val tooLongEx = kotlin.runCatching { requireDuration("29d") }.exceptionOrNull() as ModException
        assertEquals("err-duration-too-long", tooLongEx.key)
        assertEquals(mapOf("max_days" to "28"), tooLongEx.args)
        assertEquals("err-invalid-duration", (kotlin.runCatching { requireDuration("") }.exceptionOrNull() as ModException).key)
    }

    @Test
    fun formatDurationCompound() {
        val tr = CommandDefs.translator
        val s = formatDuration(Duration.ofSeconds(5400), Locale.EN, tr)
        val h = s.indexOf("1 h")
        val m = s.indexOf("30 min")
        assertTrue(h >= 0 && m >= 0 && h < m, s)
        assertEquals("0 s", formatDuration(Duration.ZERO, Locale.EN, tr))
        assertEquals("1 w 1 d 5 s", formatDuration(Duration.ofSeconds(8 * 86_400 + 5), Locale.EN, tr))
    }
}
