package net.polarsystems.web.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TotpTest {
    private val secret = "12345678901234567890".toByteArray()

    @Test fun `RFC 6238 SHA-1 vectors at 6 digits`() {
        assertEquals("287082", Totp.code(secret, 59 / 30))
        assertEquals("081804", Totp.code(secret, 1111111109L / 30))
        assertEquals("050471", Totp.code(secret, 1111111111L / 30))
        assertEquals("005924", Totp.code(secret, 1234567890L / 30))
    }

    @Test fun `accepts the current step and one either side, returning the matched step`() {
        val now = 1_000_000L * 30_000 + 5
        for (d in -1L..1L) assertEquals(1_000_000L + d, Totp.verify(secret, Totp.code(secret, 1_000_000L + d), now, null))
    }

    @Test fun `a step two away is refused`() {
        val now = 1_000_000L * 30_000
        assertNull(Totp.verify(secret, Totp.code(secret, 1_000_002L), now, null))
        assertNull(Totp.verify(secret, Totp.code(secret, 999_998L), now, null))
    }

    @Test fun `a step at or below the last used step is refused`() {
        val now = 1_000_000L * 30_000
        val code = Totp.code(secret, 1_000_000L)
        assertEquals(1_000_000L, Totp.verify(secret, code, now, 999_999L))
        assertNull(Totp.verify(secret, code, now, 1_000_000L))
        assertNull(Totp.verify(secret, code, now, 1_000_001L))
    }

    @Test fun `malformed codes are refused`() {
        val now = 1_000_000L * 30_000
        for (bad in listOf("", "12345", "1234567", "12345a", "١٢٣٤٥٦")) assertNull(Totp.verify(secret, bad, now, null))
    }

    @Test fun `base32 and the otpauth uri`() {
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", base32(secret))
        val uri = Totp.uri(secret, "ann+x@example.org")
        assertTrue(uri.startsWith("otpauth://totp/PolarSystems:ann%2Bx%40example.org?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=PolarSystems"), uri)
    }
}
