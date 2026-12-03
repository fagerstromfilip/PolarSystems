package net.polarsystems.polarbot.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.api.utils.data.DataType
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.HexFormat
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// OAuth state signing, refresh-token encryption and Discord token calls (Rust `web/oauth.rs`).
// `oauth_key` (32 bytes) both HMACs the state (`guild|user|expiry`, 10 min) and encrypts refresh tokens
// (AES-256-GCM). The two uses get separate subkeys derived from `oauth_key` with HKDF-SHA256, so neither
// primitive ever sees the other's key. Nothing here logs, and no error carries a token, the client secret or a key.
// Snowflakes are u64 in Rust; here they are the same 64 bits in a Long, printed and parsed unsigned.

/** Required OAuth scope. */
const val SCOPE = "applications.commands.permissions.update"
const val TOKEN_URL = "https://discord.com/api/oauth2/token"
const val AUTHORIZE_URL = "https://discord.com/oauth2/authorize"

/** Lifetime of a signed state, in seconds. */
const val STATE_TTL_SECS: Long = 600

/** Bumped if the state format or its MAC input ever changes. */
private const val STATE_VERSION = "v1"
private val KDF_SALT = "polarbot oauth_key v1".toByteArray()
private val KDF_INFO_STATE = "oauth state hmac-sha256".toByteArray()
private val KDF_INFO_TOKEN = "refresh token aes-256-gcm".toByteArray()

/** Token endpoint responses are tiny; anything larger is refused. */
private const val MAX_TOKEN_RESPONSE_BYTES = 64 * 1024

/** Upper bound on the length (bytes) of a refresh token we are willing to store. */
private const val MAX_REFRESH_TOKEN_LEN = 2048
private const val NONCE_LEN = 12
private const val TAG_BITS = 128
private const val MAX_STATE_LEN = 160

private val HEX = HexFormat.of()
private val RANDOM = SecureRandom()

/** [guild] and [user] are u64 snowflakes in a Long; [expiresAt] is unix seconds. */
data class OAuthState(val guild: Long, val user: Long, val expiresAt: Long)

/** Rust `OAuthError`; the messages are the same. */
sealed class OAuthException(message: String) : Exception(message) {
    class BadState : OAuthException("invalid or expired state")

    /** The refresh token was rejected (revoked/expired): re-authorize. */
    class InvalidGrant : OAuthException("token rejected")
    class Crypto : OAuthException("crypto error")
    class Http(val detail: String) : OAuthException("http error: $detail")
}

/** Tokens returned by the token endpoint. `toString` never prints the tokens. */
class TokenResponse(val accessToken: String, val refreshToken: String, val scope: String, val expiresIn: Long) {
    /** Whether the granted scopes include [SCOPE]. */
    fun hasRequiredScope(): Boolean = hasScope(scope)

    override fun equals(other: Any?): Boolean = other is TokenResponse && accessToken == other.accessToken &&
        refreshToken == other.refreshToken && scope == other.scope && expiresIn == other.expiresIn

    override fun hashCode(): Int = scope.hashCode()

    override fun toString(): String = "TokenResponse(scope=$scope, expiresIn=$expiresIn, ..)"
}

/** A refresh token sealed with AES-256-GCM: the ciphertext with its tag, and the random 96-bit nonce. */
class EncryptedToken(val ciphertext: ByteArray, val nonce: ByteArray)

private val ASCII_WHITESPACE = Regex("[ \\t\\n\\u000C\\r]+")

/** Whether a whitespace-separated scope list contains [SCOPE]. */
fun hasScope(scopes: String): Boolean = scopes.split(ASCII_WHITESPACE).any { it == SCOPE }

private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    parts.forEach(mac::update)
    return mac.doFinal()
}

/** HKDF-SHA256 (RFC 5869) to one 32-byte block, as ring's `Prk::expand` for HMAC-SHA256 / AES-256 keys. */
private fun hkdf32(key: ByteArray, info: ByteArray): ByteArray {
    val prk = hmac(KDF_SALT, key)
    return hmac(prk, info, byteArrayOf(1))
}

private fun requireKey(key: ByteArray) = require(key.size == 32) { "oauth_key must be 32 bytes" }

internal fun stateKey(key: ByteArray): ByteArray = requireKey(key).let { hkdf32(key, KDF_INFO_STATE) }
internal fun tokenKey(key: ByteArray): ByteArray = requireKey(key).let { hkdf32(key, KDF_INFO_TOKEN) }

/** The bytes the state MAC covers. */
internal fun stateMessage(guild: String, user: String, expiresAt: String) = "$STATE_VERSION|$guild|$user|$expiresAt"

internal fun stateMac(key: ByteArray, message: String): String = HEX.formatHex(hmac(stateKey(key), message.toByteArray()))

private fun uns(v: Long): String = java.lang.Long.toUnsignedString(v)

/** `<guild>.<user>.<expiry>.<hex hmac>`: only `[0-9a-f.-]`, so it needs no URL escaping. */
fun signState(key: ByteArray, state: OAuthState): String {
    val guild = uns(state.guild)
    val user = uns(state.user)
    val expires = state.expiresAt.toString()
    return "$guild.$user.$expires.${stateMac(key, stateMessage(guild, user, expires))}"
}

/** A canonical positive decimal: ASCII digits only, no sign, no leading zero, ≤ 20 digits, fits a u64. */
internal fun parseDecimal(s: String): ULong? {
    if (s.isEmpty() || s.length > 20 || s[0] == '0' || !s.all { it in '0'..'9' }) return null
    return s.toULongOrNull()
}

private fun isLowerHex(s: String) = s.all { it in '0'..'9' || it in 'a'..'f' }

/** Verifies the HMAC (constant time) and the expiry against [now]; throws [OAuthException.BadState]. */
fun verifyState(key: ByteArray, raw: String, now: Long): OAuthState {
    // 3 × 20 digits + 64 hex + 3 dots; anything longer is not ours.
    if (raw.toByteArray().size > MAX_STATE_LEN) throw OAuthException.BadState()
    val parts = raw.split('.')
    if (parts.size != 4) throw OAuthException.BadState()
    val (guild, user, expires, mac) = parts
    // Only the canonical (lowercase) encoding is accepted: the MAC string is the single-use key,
    // so `AB..` and `ab..` must not count as two different states.
    if (mac.length != 64 || !isLowerHex(mac)) throw OAuthException.BadState()
    val tag = HEX.parseHex(mac)
    val expected = hmac(stateKey(key), stateMessage(guild, user, expires).toByteArray())
    if (!MessageDigest.isEqual(expected, tag)) throw OAuthException.BadState()

    // Authentic from here on; still parse strictly.
    val g = parseDecimal(guild) ?: throw OAuthException.BadState()
    val u = parseDecimal(user) ?: throw OAuthException.BadState()
    val e = parseDecimal(expires)?.takeIf { it <= Long.MAX_VALUE.toULong() }?.toLong() ?: throw OAuthException.BadState()
    // Expired, or further in the future than any state we issue (defence in depth).
    val latest = if (now > Long.MAX_VALUE - STATE_TTL_SECS) Long.MAX_VALUE else now + STATE_TTL_SECS
    if (now >= e || e > latest) throw OAuthException.BadState()
    return OAuthState(g.toLong(), u.toLong(), e)
}

/** The guild id, as associated data: a ciphertext only decrypts for the guild it was made for. */
private fun guildAad(guild: Long): ByteArray = ByteBuffer.allocate(8).putLong(guild).array()

private fun gcm(mode: Int, key: ByteArray, guild: Long, nonce: ByteArray): Cipher =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(tokenKey(key), "AES"), GCMParameterSpec(TAG_BITS, nonce))
        updateAAD(guildAad(guild))
    }

/** A fresh random 96-bit nonce is drawn for every call, and the guild id is bound in as associated data. */
fun encryptRefreshToken(key: ByteArray, guild: Long, token: String): EncryptedToken {
    val nonce = ByteArray(NONCE_LEN).also(RANDOM::nextBytes)
    return EncryptedToken(sealWithNonce(key, guild, token, nonce), nonce)
}

/** [encryptRefreshToken] with a caller-chosen nonce (tests and goldens only). */
internal fun sealWithNonce(key: ByteArray, guild: Long, token: String, nonce: ByteArray): ByteArray = try {
    gcm(Cipher.ENCRYPT_MODE, key, guild, nonce).doFinal(token.toByteArray())
} catch (_: GeneralSecurityException) {
    throw OAuthException.Crypto()
}

/** Fails with [OAuthException.Crypto] for a wrong key, a wrong guild, a bad nonce or any tampering. */
fun decryptRefreshToken(key: ByteArray, guild: Long, ciphertext: ByteArray, nonce: ByteArray): String {
    if (nonce.size != NONCE_LEN) throw OAuthException.Crypto()
    val plain = try {
        gcm(Cipher.DECRYPT_MODE, key, guild, nonce).doFinal(ciphertext)
    } catch (_: GeneralSecurityException) {
        throw OAuthException.Crypto()
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(plain)).toString()
    } catch (_: CharacterCodingException) {
        throw OAuthException.Crypto()
    }
}

/** `<publicUrl>/oauth/callback` (trailing slashes on [publicUrl] are ignored). */
fun redirectUri(publicUrl: String): String = "${publicUrl.trimEnd('/')}/oauth/callback"

private fun form(pairs: List<Pair<String, String>>): String =
    pairs.joinToString("&") { (k, v) -> "${URLEncoder.encode(k, Charsets.UTF_8)}=${URLEncoder.encode(v, Charsets.UTF_8)}" }

/**
 * `https://discord.com/oauth2/authorize?&client_id=…&response_type=code&scope=…&redirect_uri=…&state=…&guild_id=…
 * &disable_guild_select=true`, with the guild pre-selected and locked. The `?&` is Rust's serializer's output, kept
 * byte for byte (Discord ignores the empty pair).
 */
fun authorizeUrl(clientId: Long, publicUrl: String, state: String, guild: Long): String = "$AUTHORIZE_URL?&" + form(
    listOf(
        "client_id" to uns(clientId),
        "response_type" to "code",
        "scope" to SCOPE,
        "redirect_uri" to redirectUri(publicUrl),
        "state" to state,
        "guild_id" to uns(guild),
        "disable_guild_select" to "true",
    ),
)

private fun malformed() = OAuthException.Http("malformed token response")

/** Turns a token endpoint response into tokens or throws, without echoing the body. */
internal fun parseTokenResponse(status: Int, body: ByteArray): TokenResponse {
    if (status in 200..299) {
        val obj = try {
            DataObject.fromJson(body)
        } catch (_: Exception) {
            throw malformed()
        }
        fun str(k: String): String? = if (obj.isType(k, DataType.STRING)) obj.getString(k) else null
        val access = str("access_token") ?: throw malformed()
        val refresh = str("refresh_token") ?: throw malformed()
        val scope = if (obj.hasKey("scope")) str("scope") ?: throw malformed() else ""
        val expiresIn = if (obj.hasKey("expires_in")) {
            if (!obj.isType("expires_in", DataType.INT)) throw malformed()
            obj.getLong("expires_in").takeIf { it >= 0 } ?: throw malformed()
        } else {
            0L
        }
        if (access.isEmpty() || refresh.isEmpty() || refresh.toByteArray().size > MAX_REFRESH_TOKEN_LEN) throw malformed()
        return TokenResponse(access, refresh, scope, expiresIn)
    }
    val code = try {
        DataObject.fromJson(body).let { if (it.isType("error", DataType.STRING)) it.getString("error") else "" }
    } catch (_: Exception) {
        ""
    }
    // Only well-known OAuth error codes are echoed into the error (never the description).
    throw when (code) {
        "invalid_grant" -> OAuthException.InvalidGrant()
        "invalid_client", "invalid_request", "unauthorized_client", "invalid_scope", "unsupported_grant_type" ->
            OAuthException.Http("HTTP $status: $code")
        else -> OAuthException.Http("HTTP $status")
    }
}

/** The two calls to Discord's token endpoint (faked in tests). Both throw [OAuthException]. */
interface OAuthHttp {
    /** Exchanges an authorization code (redirect URI `<publicUrl>/oauth/callback`). */
    suspend fun exchangeCode(clientId: Long, clientSecret: String, publicUrl: String, code: String): TokenResponse

    /** Refreshes an access token; Discord returns a new refresh token that must be stored. */
    suspend fun refresh(clientId: Long, clientSecret: String, refreshToken: String): TokenResponse
}

/** [OAuthHttp] on `java.net.http`, 10 s timeouts, responses capped at 64 KiB. */
class JavaOAuthHttp(
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
    private val tokenUrl: String = TOKEN_URL,
) : OAuthHttp {
    override suspend fun exchangeCode(clientId: Long, clientSecret: String, publicUrl: String, code: String) =
        tokenRequest(
            listOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to redirectUri(publicUrl),
                "client_id" to uns(clientId),
                "client_secret" to clientSecret,
            ),
        )

    override suspend fun refresh(clientId: Long, clientSecret: String, refreshToken: String) = tokenRequest(
        listOf(
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
            "client_id" to uns(clientId),
            "client_secret" to clientSecret,
        ),
    )

    private suspend fun tokenRequest(pairs: List<Pair<String, String>>): TokenResponse = withContext(Dispatchers.IO) {
        val request = HttpRequest.newBuilder(URI.create(tokenUrl))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(form(pairs)))
            .build()
        // Transport errors are reduced to their kind: their messages may contain the URL.
        val (status, bytes) = try {
            val resp = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            resp.body().use { input ->
                val bytes = input.readNBytes(MAX_TOKEN_RESPONSE_BYTES + 1)
                if (bytes.size > MAX_TOKEN_RESPONSE_BYTES) throw OAuthException.Http("token response too large")
                resp.statusCode() to bytes
            }
        } catch (e: HttpTimeoutException) {
            throw OAuthException.Http("timeout")
        } catch (e: ConnectException) {
            throw OAuthException.Http("connect failed")
        } catch (e: IOException) {
            throw OAuthException.Http("request failed")
        }
        parseTokenResponse(status, bytes)
    }
}
