package net.polarsystems.web.auth

import com.webauthn4j.converter.util.ObjectConverter
import com.webauthn4j.data.PublicKeyCredentialCreationOptions
import com.webauthn4j.data.PublicKeyCredentialRequestOptions
import com.webauthn4j.data.client.Origin
import com.webauthn4j.test.authenticator.webauthn.NoneAttestationAuthenticator
import com.webauthn4j.test.authenticator.webauthn.WebAuthnAuthenticatorAdaptor
import com.webauthn4j.test.client.ClientPlatform
import net.polarsystems.web.db.Accounts
import net.polarsystems.web.db.Factors
import net.polarsystems.web.db.Store
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasskeysTest {
    private val rp = "account.example"
    private val origin = "https://$rp"
    private val objects = ObjectConverter()
    private val clock = AtomicLong(1_700_000_000_000L)
    private val store = Store.open(Files.createTempDirectory("passkeys").resolve("polarweb.db"))
    private val factors = Factors(store)
    private val passkeys = Passkeys(factors, rp, origin, { clock.get() })
    private val binding = passkeyBinding("p", "browser-one")
    private val account = ByteArray(16) { 1 }

    init {
        Accounts(store).insert(account, "ann@example.org", "ann@example.org", "Ann", clock.get())
    }

    private val device = WebAuthnAuthenticatorAdaptor(NoneAttestationAuthenticator())

    private fun platform(at: String = origin) = ClientPlatform(Origin(at), device)

    private fun register(p: ClientPlatform, who: ByteArray = account, name: String = "Phone", bind: ByteArray = binding): PasskeyId {
        val (json, id) = passkeys.registrationOptions(who, "Ann", bind)
        val credential = p.create(objects.jsonConverter.readValue(json, PublicKeyCredentialCreationOptions::class.java)!!)
        return passkeys.finishRegistration(who, id, objects.jsonConverter.writeValueAsString(credential), name, bind)
    }

    private fun assertion(p: ClientPlatform): Pair<ChallengeId, String> {
        val (json, id) = passkeys.authenticationOptions(binding)
        val credential = p.get(objects.jsonConverter.readValue(json, PublicKeyCredentialRequestOptions::class.java)!!)
        return id to objects.jsonConverter.writeValueAsString(credential)
    }

    @Test fun `register then sign in without a username returns the account`() {
        val p = platform()
        register(p)
        assertEquals(1, factors.passkeyCount(account))
        val (id, response) = assertion(p)
        assertContentEquals(account, passkeys.finishAuthentication(id, response, binding))
    }

    @Test fun `options carry the required settings`() {
        register(platform())
        val (json, _) = passkeys.registrationOptions(account, "Ann \"the\" Bear", binding)
        val tree = objects.jsonConverter.readValue(json, Map::class.java)!!
        assertEquals("none", tree["attestation"])
        assertEquals(1, (tree["excludeCredentials"] as List<*>).size)
        val selection = tree["authenticatorSelection"] as Map<*, *>
        assertEquals("required", selection["userVerification"])
        assertEquals("preferred", selection["residentKey"])
        assertEquals(listOf(-7, -257), (tree["pubKeyCredParams"] as List<*>).map { (it as Map<*, *>)["alg"] })
        val (authJson, _) = passkeys.authenticationOptions(binding)
        assertEquals(emptyList<Any>(), (objects.jsonConverter.readValue(authJson, Map::class.java)!!["allowCredentials"]))
    }

    @Test fun `a wrong origin fails`() {
        register(platform())
        val (id, response) = assertion(platform("https://evil.example"))
        assertNull(passkeys.finishAuthentication(id, response, binding))
    }

    @Test fun `registering from a wrong origin fails`() {
        val (json, id) = passkeys.registrationOptions(account, "Ann", binding)
        val credential = platform("https://evil.example").create(objects.jsonConverter.readValue(json, PublicKeyCredentialCreationOptions::class.java)!!)
        assertFailsWith<PasskeyException> {
            passkeys.finishRegistration(account, id, objects.jsonConverter.writeValueAsString(credential), "x", binding)
        }
    }

    @Test fun `a challenge works once`() {
        val p = platform()
        register(p)
        val (id, response) = assertion(p)
        assertNotNull(passkeys.finishAuthentication(id, response, binding))
        assertNull(passkeys.finishAuthentication(id, response, binding))
    }

    @Test fun `a challenge expires after five minutes`() {
        val p = platform()
        register(p)
        val (id, response) = assertion(p)
        clock.addAndGet(CHALLENGE_TTL_MS + 1)
        assertNull(passkeys.finishAuthentication(id, response, binding))
    }

    @Test fun `another browser cannot redeem a challenge`() {
        val p = platform()
        register(p)
        val (id, response) = assertion(p)
        assertNull(passkeys.finishAuthentication(id, response, passkeyBinding("p", "browser-two")))
        // and the wrong try used it up
        assertNull(passkeys.finishAuthentication(id, response, binding))
    }

    @Test fun `a registration challenge is not an account's to share`() {
        val (json, id) = passkeys.registrationOptions(account, "Ann", binding)
        val credential = platform().create(objects.jsonConverter.readValue(json, PublicKeyCredentialCreationOptions::class.java)!!)
        assertFailsWith<PasskeyException> {
            passkeys.finishRegistration(ByteArray(16) { 2 }, id, objects.jsonConverter.writeValueAsString(credential), "x", binding)
        }
    }

    @Test fun `a sign count that went down is refused`() {
        val p = platform()
        register(p)
        val (id1, r1) = assertion(p)
        assertNotNull(passkeys.finishAuthentication(id1, r1, binding))
        val stored = factors.passkeys(account).single()
        val row = factors.passkeyByCredential(stored.credentialId)!!
        store.tx { c -> c.prepareStatement("UPDATE passkeys SET sign_count = ?").use { it.setLong(1, row.signCount + 1_000); it.executeUpdate() } }
        val (id2, r2) = assertion(p)
        assertNull(passkeys.finishAuthentication(id2, r2, binding))
    }

    @Test fun `a count that does not go up is refused once the passkey has counted`() {
        val p = platform()
        register(p)
        val credentialId = factors.passkeys(account).single().credentialId
        fun setCount(n: Long) = store.tx { c -> c.prepareStatement("UPDATE passkeys SET sign_count = ?").use { it.setLong(1, n); it.executeUpdate() } }
        val (id1, r1) = assertion(p)
        assertNotNull(passkeys.finishAuthentication(id1, r1, binding))
        val counted = factors.passkeyByCredential(credentialId)!!.signCount
        assertTrue(counted > 0)
        // The next assertion carries counted + 1; a stored count equal to it is a replay or a clone.
        val (id2, r2) = assertion(p)
        setCount(counted + 1)
        assertNull(passkeys.finishAuthentication(id2, r2, binding))
        // A passkey that never counted (stored 0) takes whatever count comes.
        setCount(0)
        val (id3, r3) = assertion(p)
        assertNotNull(passkeys.finishAuthentication(id3, r3, binding))
    }

    @Test fun `a credential id cannot belong to two accounts`() {
        val other = ByteArray(16) { 2 }
        Accounts(store).insert(other, "bob@example.org", "bob@example.org", "Bob", clock.get())
        assertTrue(factors.addPasskey(ByteArray(16) { 9 }, other, byteArrayOf(1, 2, 3), byteArrayOf(0), 0, ByteArray(16), "x", 1))
        assertTrue(!factors.addPasskey(ByteArray(16) { 8 }, account, byteArrayOf(1, 2, 3), byteArrayOf(0), 0, ByteArray(16), "y", 1))
    }
}
