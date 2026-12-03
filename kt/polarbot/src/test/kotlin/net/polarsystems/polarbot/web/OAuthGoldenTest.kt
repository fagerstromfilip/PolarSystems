package net.polarsystems.polarbot.web

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/** `oauthGoldensMatchRust`: the Kotlin OAuth crypto against `kt/testdata/oauth.json` (exported by Rust). */
class OAuthGoldenTest {
    private val golden: JsonObject by lazy {
        Json.parseToJsonElement(Files.readString(Path.of(System.getProperty("polar.testdata"), "oauth.json"))).jsonObject
    }
    private val hex = HexFormat.of()

    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.id(k: String) = java.lang.Long.parseUnsignedLong(str(k))
    private fun JsonObject.bytes(k: String) = hex.parseHex(str(k))
    private fun list(k: String) = golden.getValue(k).jsonArray.map { it.jsonObject }

    private val key get() = hex.parseHex(golden.getValue("oauth_key_hex").jsonPrimitive.content)
    private val otherKey get() = hex.parseHex(golden.getValue("other_key_hex").jsonPrimitive.content)

    @Test
    fun constantsMatchRust() {
        val c = golden.getValue("constants").jsonObject
        assertEquals(SCOPE, c.str("scope"))
        assertEquals(TOKEN_URL, c.str("token_url"))
        assertEquals(AUTHORIZE_URL, c.str("authorize_url"))
        assertEquals(STATE_TTL_SECS, c.getValue("state_ttl_secs").jsonPrimitive.long)
        assertEquals("v1|1|2|3", stateMessage("1", "2", "3"))
    }

    @Test
    fun derivedKeysMatchRust() {
        val d = golden.getValue("derived_keys").jsonObject
        assertEquals(d.str("state_hmac_hex"), hex.formatHex(stateKey(key)))
        assertEquals(d.str("token_aes_hex"), hex.formatHex(tokenKey(key)))
        assertEquals(d.str("other_state_hmac_hex"), hex.formatHex(stateKey(otherKey)))
        assertEquals(d.str("other_token_aes_hex"), hex.formatHex(tokenKey(otherKey)))
    }

    @Test
    fun signedStatesMatchRust() {
        for (c in list("sign_state")) {
            val s = OAuthState(c.id("guild"), c.id("user"), c.getValue("expires_at").jsonPrimitive.long)
            assertEquals(c.str("signed"), signState(key, s), c.toString())
        }
    }

    @Test
    fun verifyStateMatchesRust() {
        for (c in list("verify_state")) {
            val name = c.str("name")
            val result = c.getValue("result").jsonObject
            val at = c.getValue("now").jsonPrimitive.long
            val ok = result["ok"]?.jsonObject
            if (ok != null) {
                assertEquals(OAuthState(ok.id("guild"), ok.id("user"), ok.getValue("expires_at").jsonPrimitive.long), verifyState(key, c.str("state"), at), name)
            } else {
                assertEquals("BadState", result.str("error"), name)
                assertFailsWith<OAuthException.BadState>(name) { verifyState(key, c.str("state"), at) }
            }
        }
    }

    @Test
    fun rustTokensDecryptAndKotlinTokensRoundTrip() {
        val tokens = list("encrypted_tokens")
        assertTrue(tokens.size >= 20)
        for (t in tokens) {
            val guild = t.id("guild")
            val plain = t.str("plaintext")
            assertEquals(plain, decryptRefreshToken(key, guild, t.bytes("ciphertext_hex"), t.bytes("nonce_hex")))
            // Same nonce: Kotlin seals to Rust's bytes; fresh nonce: round-trips.
            assertEquals(t.str("ciphertext_hex"), hex.formatHex(sealWithNonce(key, guild, plain, t.bytes("nonce_hex"))))
            val enc = encryptRefreshToken(key, guild, plain)
            assertEquals(plain, decryptRefreshToken(key, guild, enc.ciphertext, enc.nonce))
        }
    }

    @Test
    fun decryptFailuresMatchRust() {
        for (c in list("decrypt_must_fail")) {
            assertFailsWith<OAuthException.Crypto>(c.str("name")) {
                decryptRefreshToken(key, c.id("guild"), c.bytes("ciphertext_hex"), c.bytes("nonce_hex"))
            }
        }
    }

    @Test
    fun scopesMatchRust() {
        for (c in list("scopes")) assertEquals(c.getValue("has_scope").jsonPrimitive.boolean, hasScope(c.str("scope")), c.str("scope"))
    }

    @Test
    fun urlsMatchRust() {
        for (c in list("urls")) {
            assertEquals(c.str("redirect_uri"), redirectUri(c.str("public_url")))
            assertEquals(c.str("authorize_url"), authorizeUrl(c.id("client_id"), c.str("public_url"), c.str("state"), c.id("guild")))
        }
    }

    @Test
    fun tokenResponsesMatchRust() {
        for (c in list("token_responses")) {
            val name = c.str("name")
            val result = c.getValue("result").jsonObject
            val status = c.getValue("status").jsonPrimitive.int
            val body = c.str("body").toByteArray()
            val ok = result["ok"]?.jsonObject
            if (ok != null) {
                val t = parseTokenResponse(status, body)
                assertEquals(ok.str("access_token"), t.accessToken, name)
                assertEquals(ok.str("refresh_token"), t.refreshToken, name)
                assertEquals(ok.str("scope"), t.scope, name)
                assertEquals(ok.getValue("expires_in").jsonPrimitive.long, t.expiresIn, name)
                assertEquals(ok.getValue("has_required_scope").jsonPrimitive.boolean, t.hasRequiredScope(), name)
                continue
            }
            val e = runCatching { parseTokenResponse(status, body) }.exceptionOrNull() ?: fail("$name: no error")
            when (result.str("error")) {
                "InvalidGrant" -> assertTrue(e is OAuthException.InvalidGrant, name)
                "Http" -> assertEquals(result.str("message"), (e as OAuthException.Http).detail, name)
                else -> fail("$name: unknown error kind")
            }
        }
    }
}
