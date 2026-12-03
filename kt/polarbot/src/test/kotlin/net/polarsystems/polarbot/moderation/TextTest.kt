package net.polarsystems.polarbot.moderation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

private fun String.scalars() = codePointCount(0, length)

class TextTest {
    @Test
    fun truncateRespectsCharBoundaries() {
        val s = "å".repeat(600)
        val t = truncateChars(s, AUDIT_REASON_MAX)
        assertEquals(AUDIT_REASON_MAX, t.scalars())
        assertTrue(t.endsWith('…'))

        val emoji = "👨‍👩‍👧‍👦".repeat(100)
        for (max in listOf(1, 2, 3, 7, 512, 1024)) {
            val cut = truncateChars(emoji, max)
            assertTrue(cut.scalars() <= max)
            // never a lone surrogate: the text survives a UTF-8 round trip
            assertEquals(cut, String(cut.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
        }
        // astral characters count once
        assertEquals("😀😀…", truncateChars("😀😀😀😀", 3))

        val short = "short"
        assertSame(short, truncateChars(short, 512))
        val exact = "a".repeat(512)
        assertSame(exact, truncateChars(exact, 512))
    }

    @Test
    fun truncateZeroMax() {
        assertEquals("", truncateChars("hello", 0))
        assertEquals("", truncateChars("", 0))
        assertEquals("…", truncateChars("hello", 1))
    }

    @Test
    fun auditReasonFormatAndLimit() {
        assertEquals("Filip: spam", auditReason("Filip", "spam"))
        assertEquals("Filip", auditReason("Filip", null))
        assertEquals("Filip", auditReason("Filip", "  "))
        val long = auditReason("Filip", "ä".repeat(2000))
        assertEquals(AUDIT_REASON_MAX, long.scalars())
        assertTrue(long.startsWith("Filip: ä"))
        assertTrue(long.endsWith('…'))
    }

    @Test
    fun trimMatchesRust() {
        assertEquals("a", rustTrim("\u0085 a "))
        assertEquals("a", rustTrim("  a　"))
        // Not White_Space in Rust: U+200B, U+FEFF
        assertEquals("​a", rustTrim("​a"))
        assertEquals("", rustTrim("  \t\n"))
    }
}
