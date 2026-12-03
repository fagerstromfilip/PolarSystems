package net.polarsystems.web.auth

import com.webauthn4j.WebAuthnManager
import com.webauthn4j.credential.CredentialRecordImpl
import com.webauthn4j.converter.util.ObjectConverter
import com.webauthn4j.data.AuthenticationParameters
import com.webauthn4j.data.PublicKeyCredentialParameters
import com.webauthn4j.data.PublicKeyCredentialType
import com.webauthn4j.data.RegistrationParameters
import com.webauthn4j.data.attestation.authenticator.AAGUID
import com.webauthn4j.data.attestation.authenticator.AttestedCredentialData
import com.webauthn4j.data.attestation.authenticator.COSEKey
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier
import com.webauthn4j.data.attestation.statement.NoneAttestationStatement
import com.webauthn4j.data.client.Origin
import com.webauthn4j.data.client.challenge.DefaultChallenge
import com.webauthn4j.server.ServerProperty
import net.polarsystems.web.db.Factors
import java.security.MessageDigest
import java.security.SecureRandom

/** An opaque handle for a challenge held by [Passkeys]; the browser sends it back with the signed response. */
class ChallengeId(val value: String) {
    override fun toString() = "ChallengeId(redacted)"
}

class PasskeyId(val bytes: ByteArray)

/** A registration or sign-in the server refused. The message never reaches a page. */
class PasskeyException(message: String, cause: Throwable? = null) : Exception(message, cause)

const val CHALLENGE_BYTES = 32
const val CHALLENGE_TTL_MS = 5 * 60_000L
private const val MAX_CHALLENGES = 10_000
private const val TIMEOUT_MS = CHALLENGE_TTL_MS
private const val RP_NAME = "PolarSystems"

private enum class Purpose { REGISTER, AUTHENTICATE }

private class Challenge(val bytes: ByteArray, val purpose: Purpose, val accountId: ByteArray?, val binding: ByteArray, val expiresAt: Long)

/** The cookie a ceremony is tied to, hashed: the session token when signed in, else the pre-session value. */
fun passkeyBinding(kind: String, cookie: String): ByteArray = sha256("$kind:$cookie")

/**
 * WebAuthn on top of webauthn4j (attestation `none`, user verification required, resident keys preferred).
 *
 * Challenges are 32 random bytes held in memory (bounded, 5 minutes), used once (removed when read, even when the
 * response then fails) and tied to a `binding` (a hash of the session or pre-session cookie), so another browser
 * cannot redeem them. A sign-in finds the account from the credential id, so it needs no username; its user handle
 * must be that account's id. Sign counts are checked and claimed with one atomic update.
 */
class Passkeys(
    private val factors: Factors,
    private val rpId: String,
    private val origin: String,
    private val clock: () -> Long,
    private val rng: SecureRandom = SecureRandom(),
) {
    private val objects = ObjectConverter()
    private val manager = WebAuthnManager.createNonStrictWebAuthnManager(objects)
    private val algorithms = listOf(
        PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.ES256),
        PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.RS256),
    )
    private val challenges = object : LinkedHashMap<String, Challenge>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Challenge>) = size > MAX_CHALLENGES
    }

    private fun issue(purpose: Purpose, accountId: ByteArray?, binding: ByteArray): Pair<ChallengeId, ByteArray> {
        val bytes = ByteArray(CHALLENGE_BYTES).also(rng::nextBytes)
        val id = b64url.encodeToString(ByteArray(16).also(rng::nextBytes))
        val now = clock()
        synchronized(challenges) {
            challenges.values.removeIf { now >= it.expiresAt } // a cheap sweep, so unused challenges do not pile up until the size cap
            challenges[id] = Challenge(bytes, purpose, accountId, binding, now + CHALLENGE_TTL_MS)
        }
        return ChallengeId(id) to bytes
    }

    /** Removes the challenge, then checks it: a failed try uses it up as well. */
    private fun take(id: ChallengeId, purpose: Purpose, accountId: ByteArray?, binding: ByteArray): ByteArray {
        val c = synchronized(challenges) { challenges.remove(id.value) } ?: throw PasskeyException("unknown challenge")
        if (clock() >= c.expiresAt) throw PasskeyException("expired challenge")
        if (c.purpose != purpose) throw PasskeyException("wrong purpose")
        if (!MessageDigest.isEqual(c.binding, binding)) throw PasskeyException("challenge belongs to another browser")
        if (!MessageDigest.isEqual(c.accountId ?: ByteArray(0), accountId ?: ByteArray(0))) throw PasskeyException("challenge belongs to another account")
        return c.bytes
    }

    private fun server(challenge: ByteArray) = ServerProperty(Origin(origin), rpId, DefaultChallenge(challenge))

    /** The `publicKey` JSON for `navigator.credentials.create`. [userName] is what the device shows (default [displayName]). */
    fun registrationOptions(accountId: ByteArray, displayName: String, binding: ByteArray, userName: String = displayName): Pair<String, ChallengeId> {
        val (id, challenge) = issue(Purpose.REGISTER, accountId, binding)
        val exclude = factors.passkeys(accountId).joinToString(",") { """{"type":"public-key","id":"${b64url.encodeToString(it.credentialId)}"}""" }
        val json = """{"rp":{"id":${q(rpId)},"name":${q(RP_NAME)}},""" +
            """"user":{"id":"${b64url.encodeToString(accountId)}","name":${q(userName)},"displayName":${q(displayName)}},""" +
            """"challenge":"${b64url.encodeToString(challenge)}",""" +
            """"pubKeyCredParams":[{"type":"public-key","alg":-7},{"type":"public-key","alg":-257}],""" +
            """"timeout":$TIMEOUT_MS,"excludeCredentials":[$exclude],""" +
            """"authenticatorSelection":{"residentKey":"preferred","requireResidentKey":false,"userVerification":"required"},""" +
            """"attestation":"none"}"""
        return json to id
    }

    /** Verifies the browser's response and stores the passkey. Throws [PasskeyException] for anything wrong, including a duplicate. */
    fun finishRegistration(accountId: ByteArray, challengeId: ChallengeId, responseJson: String, name: String, binding: ByteArray): PasskeyId {
        val challenge = take(challengeId, Purpose.REGISTER, accountId, binding)
        val data = try {
            manager.verifyRegistrationResponseJSON(responseJson, RegistrationParameters(server(challenge), algorithms, true, true))
        } catch (e: RuntimeException) { // the library throws its own types and, for a malformed body, plain NPEs and the like
            throw PasskeyException("registration refused", e)
        }
        val authData = data.attestationObject?.authenticatorData ?: throw PasskeyException("no authenticator data")
        val credential = authData.attestedCredentialData ?: throw PasskeyException("no credential")
        val id = ByteArray(16).also(rng::nextBytes)
        val stored = factors.addPasskey(
            id, accountId, credential.credentialId, objects.cborConverter.writeValueAsBytes(credential.coseKey),
            authData.signCount, credential.aaguid.bytes, name, clock(),
        )
        if (!stored) throw PasskeyException("duplicate credential or too many passkeys")
        return PasskeyId(id)
    }

    /** The `publicKey` JSON for `navigator.credentials.get`: no username, so `allowCredentials` is empty. */
    fun authenticationOptions(binding: ByteArray): Pair<String, ChallengeId> {
        val (id, challenge) = issue(Purpose.AUTHENTICATE, null, binding)
        val json = """{"challenge":"${b64url.encodeToString(challenge)}","rpId":${q(rpId)},"timeout":$TIMEOUT_MS,""" +
            """"userVerification":"required","allowCredentials":[]}"""
        return json to id
    }

    /**
     * Verifies a sign-in response; the account id when it is good, else null. Once a passkey has counted, a count that
     * does not go up is refused (a clone); a passkey that never counts (0 and 0) is fine.
     */
    fun finishAuthentication(challengeId: ChallengeId, responseJson: String, binding: ByteArray): ByteArray? {
        val challenge = try {
            take(challengeId, Purpose.AUTHENTICATE, null, binding)
        } catch (_: PasskeyException) {
            return null
        }
        return try {
            val parsed = manager.parseAuthenticationResponseJSON(responseJson)
            val stored = factors.passkeyByCredential(parsed.credentialId) ?: return null
            if (parsed.userHandle?.let { !MessageDigest.isEqual(it, stored.accountId) } == true) return null
            val key = objects.cborConverter.readValue(stored.publicKey, COSEKey::class.java)!!
            val record = CredentialRecordImpl(
                NoneAttestationStatement(), null, null, null, stored.signCount,
                AttestedCredentialData(AAGUID(stored.aaguid), stored.credentialId, key), null, null, null, null,
            )
            val data = manager.verifyAuthenticationResponseJSON(responseJson, AuthenticationParameters(server(challenge), record, null, true, true))
            val count = data.authenticatorData!!.signCount
            if (stored.signCount > 0 && count <= stored.signCount) return null
            if (!factors.claimSignCount(stored.id, stored.signCount, count, clock())) return null
            stored.accountId
        } catch (_: RuntimeException) { // as above: any failure on an untrusted body is a refusal
            null
        }
    }

    private fun q(s: String): String = buildString {
        append('"')
        for (ch in s) when {
            ch == '"' -> append("\\\"")
            ch == '\\' -> append("\\\\")
            ch < ' ' -> append("\\u%04x".format(ch.code))
            else -> append(ch)
        }
        append('"')
    }
}
