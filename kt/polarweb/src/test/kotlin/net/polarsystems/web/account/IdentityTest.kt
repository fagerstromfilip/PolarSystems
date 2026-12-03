package net.polarsystems.web.account

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class IdentityTest {
    @Test fun `a fullwidth address and its plain form are one address`() {
        assertEquals(normaliseEmail("admin@example.com"), normaliseEmail("\uFF21dmin@Example.COM"))
        assertEquals("admin@example.com", normaliseEmail("  Admin@Example.COM "))
    }

    @Test fun `the display form keeps the local part's case and lowercases the domain`() {
        assertEquals("Admin@example.com", displayEmail(" Admin@Example.COM "))
    }

    @Test fun `zero-width, bidi, control and space characters refuse an address`() {
        assertNull(normaliseEmail("a\u200B@x.se"))
        assertNull(normaliseEmail("a\u202E@x.se"))
        assertNull(normaliseEmail("a\u0007@x.se"))
        assertNull(normaliseEmail("a b@x.se"))
        assertNull(normaliseEmail("a@x\uFEFF.se"))
    }

    @Test fun `shape rules`() {
        assertNull(normaliseEmail(""))
        assertNull(normaliseEmail("no-at-sign"))
        assertNull(normaliseEmail("two@@x.se"))
        assertNull(normaliseEmail("a@b@x.se"))
        assertNull(normaliseEmail("@x.se"))
        assertNull(normaliseEmail("a@"))
        assertNotNull(normaliseEmail("a".repeat(64) + "@" + "b".repeat(186) + ".se").also { assertEquals(254, it!!.length) })
        assertNull(normaliseEmail("a".repeat(64) + "@" + "b".repeat(187) + ".se"))
    }

    @Test fun `display names lose bidi, zero-width and control characters`() {
        assertEquals("evil", cleanDisplayName("\u202Eevil"))
        assertEquals("ab", cleanDisplayName("a\u200Bb"))
        assertEquals("a b c", cleanDisplayName("  a \t b\n\nc "))
        assertEquals("x", cleanDisplayName("x\u0000\u0007"))
    }

    @Test fun `display names are 1 to 64 code points`() {
        assertNull(cleanDisplayName(""))
        assertNull(cleanDisplayName(" \u200B "))
        assertNotNull(cleanDisplayName("a".repeat(64)))
        assertNull(cleanDisplayName("a".repeat(65)))
        assertNotNull(cleanDisplayName("\uD83D\uDC3B".repeat(64))) // 64 bears are 128 chars but 64 code points
        assertNull(cleanDisplayName("\uD83D\uDC3B".repeat(65)))
    }
}
