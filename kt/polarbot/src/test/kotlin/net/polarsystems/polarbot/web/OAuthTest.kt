package net.polarsystems.polarbot.web

import java.net.URI
import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class OAuthTest {
    private val key = ByteArray(32) { 7 }
    private val now = 1_800_000_000L

    private fun state() = OAuthState(123_456_789_012_345_678, 876_543_210_987_654_321, now + STATE_TTL_SECS)

    private fun rejected(k: ByteArray, raw: String, at: Long) =
        runCatching { verifyState(k, raw, at) }.exceptionOrNull() is OAuthException.BadState

    @Test
    fun stateHmacRoundtripAndExpiryAndTamper() {
        val s = state()
        val signed = signState(key, s)
        assertTrue(signed.all { it.isDigit() || it in 'a'..'f' || it == '.' }, signed)
        assertEquals(s, verifyState(key, signed, now))
        assertEquals(s, verifyState(key, signed, s.expiresAt - 1))

        // Expiry is exclusive.
        assertTrue(rejected(key, signed, s.expiresAt))
        assertTrue(rejected(key, signed, s.expiresAt + 1000))
        // A validly signed state that lives longer than the TTL is refused too.
        assertTrue(rejected(key, signState(key, s.copy(expiresAt = now + STATE_TTL_SECS + 1)), now))

        // Wrong key.
        assertTrue(rejected(ByteArray(32) { 8 }, signed, now))

        // Every single-character change is rejected.
        for (i in signed.indices) {
            val chars = signed.toCharArray()
            chars[i] = if (chars[i] == '1') '2' else '1'
            val tampered = String(chars)
            assertTrue(rejected(key, tampered, now), tampered)
        }

        // Swapping guild or user (re-signing impossible without the key) fails.
        assertTrue(rejected(key, signed.replaceFirst("123456789012345678", "123456789012345679"), now))

        // Structural garbage.
        for (bad in listOf("", "...", "1.2.3", "1.2.3.4.5", "$signed.x", "${signed}0", "a".repeat(500), "<script>.1.2.zz")) {
            assertTrue(rejected(key, bad, now), bad)
        }
    }

    @Test
    fun stateMacMustBeLowercaseHex() {
        val signed = signState(key, state())
        val head = signed.substringBeforeLast('.')
        val mac = signed.substringAfterLast('.')
        verifyState(key, signed, now)
        assertTrue(rejected(key, "$head.${mac.uppercase()}", now))
    }

    @Test
    fun stateWithNonCanonicalNumbersRejectedEvenIfSigned() {
        // A MAC over "0123" would be valid input to the HMAC; strict parsing still refuses.
        val exp = (now + 60).toString()
        val forged = "0123.5.$exp.${stateMac(key, stateMessage("0123", "5", exp))}"
        assertTrue(rejected(key, forged, now))
        assertEquals(null, parseDecimal("0"))
        assertEquals(null, parseDecimal("+1"))
        assertEquals(12uL, parseDecimal("12"))
    }

    @Test
    fun refreshTokenEncryptDecryptAndWrongKeyFails() {
        val g = 42L
        val enc = encryptRefreshToken(key, g, "refresh-abc")
        val ct = enc.ciphertext
        val nonce = enc.nonce
        assertEquals(12, nonce.size)
        assertEquals("refresh-abc".length + 16, ct.size)
        assertFalse(String(ct, Charsets.ISO_8859_1).contains("refresh"))
        assertEquals("refresh-abc", decryptRefreshToken(key, g, ct, nonce))

        fun fails(k: ByteArray, guild: Long, c: ByteArray, n: ByteArray) =
            assertFailsWith<OAuthException.Crypto> { decryptRefreshToken(k, guild, c, n) }

        fails(ByteArray(32) { 9 }, g, ct, nonce) // wrong key
        fails(key, 43, ct, nonce) // wrong guild (AAD)
        fails(key, g, ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }, nonce)
        fails(key, g, ct.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }, nonce)
        fails(key, g, ct, nonce.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        fails(key, g, ct, nonce.copyOf(11))
        fails(key, g, ByteArray(0), nonce)

        // A fresh nonce every time.
        val enc2 = encryptRefreshToken(key, g, "refresh-abc")
        assertFalse(nonce.contentEquals(enc2.nonce))
        assertFalse(ct.contentEquals(enc2.ciphertext))
    }

    @Test
    fun subkeysDifferPerPurpose() {
        // The HMAC subkey must not equal the raw key (domain separation via HKDF).
        assertFalse(key.contentEquals(stateKey(key)))
        assertFalse(stateKey(key).contentEquals(tokenKey(key)))
    }

    @Test
    fun authorizeUrlHasEveryParameter() {
        val url = authorizeUrl(111, "https://bot.example.net/", "1.2.3.ab", 222)
        val parsed = URI(url)
        assertEquals("discord.com", parsed.host)
        assertEquals("/oauth2/authorize", parsed.path)
        val q = parsed.rawQuery.split('&').filter { it.isNotEmpty() }.associate {
            val (k, v) = it.split('=', limit = 2)
            k to URLDecoder.decode(v, Charsets.UTF_8)
        }
        assertEquals("111", q["client_id"])
        assertEquals("code", q["response_type"])
        assertEquals(SCOPE, q["scope"])
        assertEquals("https://bot.example.net/oauth/callback", q["redirect_uri"])
        assertEquals("1.2.3.ab", q["state"])
        assertEquals("222", q["guild_id"])
        assertEquals("true", q["disable_guild_select"])
    }

    @Test
    fun tokenResponseParsing() {
        val ok = """{"access_token":"a","token_type":"Bearer","expires_in":604800,
                     "refresh_token":"r","scope":"applications.commands.permissions.update"}"""
        val t = parseTokenResponse(200, ok.toByteArray())
        assertEquals("a", t.accessToken)
        assertEquals("r", t.refreshToken)
        assertEquals(604_800, t.expiresIn)
        assertTrue(t.hasRequiredScope())
        val secret = parseTokenResponse(200, """{"access_token":"ACCESS-XYZ","refresh_token":"REFRESH-XYZ"}""".toByteArray())
        assertFalse("XYZ" in secret.toString(), secret.toString())

        val narrow = """{"access_token":"a","refresh_token":"r","scope":"identify"}"""
        assertFalse(parseTokenResponse(200, narrow.toByteArray()).hasRequiredScope())
        assertTrue(hasScope("identify applications.commands.permissions.update"))
        assertFalse(hasScope("applications.commands.permissions.update.x"))

        assertFailsWith<OAuthException.InvalidGrant> {
            parseTokenResponse(400, """{"error":"invalid_grant","error_description":"x"}""".toByteArray())
        }
        // Unknown error codes and descriptions are never echoed.
        assertEquals("HTTP 400", assertFailsWith<OAuthException.Http> { parseTokenResponse(400, """{"error":"<b>secret</b>"}""".toByteArray()) }.detail)
        assertEquals("HTTP 401: invalid_client", assertFailsWith<OAuthException.Http> { parseTokenResponse(401, """{"error":"invalid_client"}""".toByteArray()) }.detail)
        assertFailsWith<OAuthException> { parseTokenResponse(200, "<html>".toByteArray()) }
        assertFailsWith<OAuthException> { parseTokenResponse(200, """{"access_token":"","refresh_token":"r"}""".toByteArray()) }
        assertFailsWith<OAuthException> { parseTokenResponse(502, ByteArray(0)) }
    }

    @Test
    fun sealWithNonceIsDeterministic() {
        val n = ByteArray(12) { it.toByte() }
        assertContentEquals(sealWithNonce(key, 1, "x", n), sealWithNonce(key, 1, "x", n))
        assertNotEquals(sealWithNonce(key, 1, "x", n).toList(), sealWithNonce(key, 2, "x", n).toList())
    }
}
