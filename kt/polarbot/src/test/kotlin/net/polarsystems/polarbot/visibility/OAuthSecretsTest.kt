package net.polarsystems.polarbot.visibility

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class OAuthSecretsTest {
    private val hexKey = "ab".repeat(32)

    @Test
    fun bothCredentialsNeeded() {
        assertNull(OAuthSecrets.load { null })
        assertNull(OAuthSecrets.load { if (it == "oauth_key") hexKey else null })
        assertNull(OAuthSecrets.load { if (it == "discord_client_secret") "s" else null })
        assertNull(OAuthSecrets.load { if (it == "oauth_key") throw IOException("denied") else "s" })
    }

    @Test
    fun keyIsDecodedFromHex() {
        val s = OAuthSecrets.load { if (it == "oauth_key") " ${hexKey.uppercase()}\n" else "topsecret" }!!
        assertEquals("topsecret", s.clientSecret)
        assertContentEquals(ByteArray(32) { 0xAB.toByte() }, s.oauthKey)
    }

    @Test
    fun badKeyIsAnError() {
        for (bad in listOf("ab".repeat(31), "ab".repeat(33), "zz".repeat(32), "ab".repeat(16) + " " + "ab".repeat(16))) {
            val e = assertFailsWith<IllegalArgumentException> { OAuthSecrets.load { if (it == "oauth_key") bad else "s" } }
            assertEquals("oauth_key must be 32 bytes as 64 hex characters", e.message)
        }
    }

    @Test
    fun toStringHidesEverything() {
        val s = OAuthSecrets("topsecret", ByteArray(32) { 0xAB.toByte() }).toString()
        assertEquals("OAuthSecrets { .. }", s)
        assertFalse("topsecret" in s)
    }
}
