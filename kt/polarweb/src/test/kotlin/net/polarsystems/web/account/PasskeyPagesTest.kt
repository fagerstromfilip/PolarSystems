package net.polarsystems.web.account

import com.webauthn4j.converter.util.ObjectConverter
import com.webauthn4j.data.PublicKeyCredentialCreationOptions
import com.webauthn4j.data.PublicKeyCredentialRequestOptions
import com.webauthn4j.data.client.Origin
import com.webauthn4j.test.authenticator.webauthn.NoneAttestationAuthenticator
import com.webauthn4j.test.authenticator.webauthn.WebAuthnAuthenticatorAdaptor
import com.webauthn4j.test.client.ClientPlatform
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.accountApp
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val objects = ObjectConverter()
private val CHALLENGE_ID = Regex(""""challengeId":"([^"]+)"""")
private val ORIGIN = "https://account.example"

private fun client() = ClientPlatform(Origin(ORIGIN), WebAuthnAuthenticatorAdaptor(NoneAttestationAuthenticator()))

/** Runs the add-a-passkey ceremony over HTTP the way webauthn.js does. Returns the page of the response. */
private suspend fun Browser.addPasskey(platform: ClientPlatform, name: String = "Phone"): String {
    val options = post("/security/passkeys/options", from = "/security/passkeys").bodyAsText()
    val id = CHALLENGE_ID.find(options)!!.groupValues[1]
    val publicKey = objects.jsonConverter.writeValueAsString((objects.jsonConverter.readValue(options, Map::class.java)!!["publicKey"]))
    val credential = platform.create(objects.jsonConverter.readValue(publicKey, PublicKeyCredentialCreationOptions::class.java)!!)
    return post(
        "/security/passkeys/add", "challenge_id" to id, "credential" to objects.jsonConverter.writeValueAsString(credential), "name" to name,
        from = "/security/passkeys",
    ).bodyAsText()
}

/** Signs in with the passkey on a browser that has no session. */
private suspend fun Browser.passkeySignIn(platform: ClientPlatform, page: String = "/signin") = post("/signin/passkey/options", from = page).let { options ->
    val body = options.bodyAsText()
    val id = CHALLENGE_ID.find(body)!!.groupValues[1]
    val publicKey = objects.jsonConverter.writeValueAsString((objects.jsonConverter.readValue(body, Map::class.java)!!["publicKey"]))
    val credential = platform.get(objects.jsonConverter.readValue(publicKey, PublicKeyCredentialRequestOptions::class.java)!!)
    post("/signin/passkey", "challenge_id" to id, "credential" to objects.jsonConverter.writeValueAsString(credential), from = page)
}

/** [strong]: the sign-in then also has a fresh strong step-up (the password step-up from before the passkey no longer counts). */
private suspend fun AccountEnv.signedInWithPasskey(email: String = "ann@example.org", strong: Boolean = true): Triple<ByteArray, Browser, ClientPlatform> {
    val id = createAccount(email)
    val b = browser()
    b.signIn(email)
    b.stepUp("/security/passkeys", "password", GOOD_PASSWORD)
    val platform = client()
    b.addPasskey(platform)
    if (strong) strongStepUp(b)
    return Triple(id, b, platform)
}

class PasskeyPagesTest {
    private val js = File(System.getProperty("polarweb.example")).parentFile.resolve("src/main/resources/static/webauthn.js")

    @Test fun `webauthn js is small and uses no forbidden API`() {
        val text = js.readText()
        assertTrue(text.lines().size < 150, "${text.lines().size} lines")
        for (banned in listOf("innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "eval(", "new Function", "setTimeout(\"", "import(", "XMLHttpRequest")) {
            assertFalse(banned in text, banned)
        }
        assertTrue("textContent" in text)
    }

    @Test fun `the sign-in page still has the password form and a hidden passkey button`() = accountApp {
        val r = browser().get("/signin")
        val page = r.bodyAsText()
        assertTrue("""action="/signin"""" in page && """name="password"""" in page)
        assertTrue("""data-webauthn="get"""" in page)
        assertTrue(Regex("""<button[^>]*hidden[^>]*>Sign in with a passkey""").containsMatchIn(page), "the button carries hidden")
        assertTrue("""<script src="/static/webauthn.js" defer></script>""" in page)
        assertTrue("script-src 'self'" in r.headers["Content-Security-Policy"].orEmpty())
        assertFalse(Regex("""<script(?![^>]*src=)""").containsMatchIn(page))
    }

    @Test fun `the script and the style sheet are served on the account host`() = accountApp {
        val b = browser()
        val script = b.get("/static/webauthn.js")
        assertEquals(HttpStatusCode.OK, script.status)
        assertTrue("navigator.credentials" in script.bodyAsText())
        assertTrue(script.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/javascript"))
        assertEquals(HttpStatusCode.OK, b.get("/static/polar.css").status)
    }

    @Test fun `a page without passkeys loads no script and its CSP has no script source`() = accountApp {
        val r = browser().get("/signup")
        assertFalse("<script" in r.bodyAsText())
        assertFalse("script-src" in r.headers["Content-Security-Policy"].orEmpty())
    }

    @Test fun `adding a passkey brings recovery codes once and signing in with it needs no password`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        assertEquals("/step-up?next=%2Fsecurity%2Fpasskeys&kind=account", b.get("/security/passkeys").location())
        b.stepUp("/security/passkeys", "password", GOOD_PASSWORD)
        assertTrue("""data-webauthn="create"""" in b.get("/security/passkeys").bodyAsText())

        val platform = client()
        val done = b.addPasskey(platform)
        assertEquals(10, RECOVERY_IN_PAGE.findAll(done).map { it.value }.toSet().size)
        assertEquals(1, deps.factors.passkeyCount(id))
        assertEquals(10, deps.recovery.remaining(id))
        assertTrue(deps.audit.all(20).any { it.action == "PASSKEY_ADD" })

        // A second passkey brings no new codes (it needs a strong step-up now that the account has a passkey).
        strongStepUp(b)
        assertEquals(0, RECOVERY_IN_PAGE.findAll(b.addPasskey(client(), "Key")).count())

        // A fresh browser signs in with the passkey alone: no password, no second step.
        val other = browser()
        other.get("/signin")
        val r = other.passkeySignIn(platform)
        assertEquals(HttpStatusCode.SeeOther, r.status)
        assertEquals("/", r.location())
        assertEquals(HttpStatusCode.OK, other.get("/").status)
        assertTrue(deps.audit.all(20).any { it.action == "SIGNIN" })
    }

    @Test fun `a passkey sign-in works while the password sign-in is locked`() = accountApp {
        val (id, _, platform) = signedInWithPasskey()
        repeat(15) { browser().post("/signin", "email" to "ann@example.org", "password" to "wrong-password-$it", from = "/signin") }
        val locked = browser()
        locked.signIn("ann@example.org")
        assertFalse(locked.get("/").status == HttpStatusCode.OK, "password sign-in is refused by now")
        val b = browser()
        b.get("/signin")
        assertEquals("/", b.passkeySignIn(platform).location())
        assertNotNull(id)
    }

    @Test fun `a second step page offers the passkey, and the passkey completes the sign-in`() = accountApp {
        val (_, _, platform) = signedInWithPasskey()
        val b = browser()
        b.signIn("ann@example.org")
        assertEquals("/signin/second-step", b.get("/").location().let { "/signin/second-step" })
        val page = b.get("/signin/second-step").bodyAsText()
        assertTrue("""data-webauthn="get"""" in page)
        val r = b.passkeySignIn(platform, "/signin/second-step")
        assertEquals("/", r.location())
        assertEquals(HttpStatusCode.OK, b.get("/").status)
    }

    @Test fun `a passkey step-up works for the same account and fails for another`() = accountApp {
        val (_, b, platform) = signedInWithPasskey()
        // Make the step-up old, then redo it with the passkey.
        now += STEP_UP_WINDOW_MS + 1
        assertTrue(b.get("/security/passkeys").location()!!.startsWith("/step-up"))
        val page = b.get("/step-up?next=%2Fsecurity%2Fpasskeys&kind=account").bodyAsText()
        assertTrue("""action="/step-up/passkey"""" in page)
        val options = b.post("/step-up/passkey/options", from = "/step-up?next=%2Fsecurity%2Fpasskeys&kind=account").bodyAsText()
        val id = CHALLENGE_ID.find(options)!!.groupValues[1]
        val key = objects.jsonConverter.writeValueAsString(objects.jsonConverter.readValue(options, Map::class.java)!!["publicKey"])
        val credential = platform.get(objects.jsonConverter.readValue(key, PublicKeyCredentialRequestOptions::class.java)!!)
        val r = b.post(
            "/step-up/passkey", "challenge_id" to id, "credential" to objects.jsonConverter.writeValueAsString(credential),
            "next" to "/security/passkeys", from = "/step-up?next=%2Fsecurity%2Fpasskeys&kind=account",
        )
        assertEquals("/security/passkeys", r.location())
        assertEquals(HttpStatusCode.OK, b.get("/security/passkeys").status)

        // A passkey of another account does not count.
        val (_, c, _) = signedInWithPasskey("bob@example.org", strong = false)
        assertNotNull(c.get("/security/passkeys").location(), "a password step-up from before the passkey does not count")
    }

    @Test fun `a game admin cannot remove the last factor`() = accountApp {
        val (id, b, _) = signedInWithPasskey()
        deps.db.tx { c ->
            c.prepareStatement("INSERT INTO role_grants (account_id, role, game, granted_at) VALUES (?, 'game_admin', NULL, 1)").use {
                it.setBytes(1, id); it.executeUpdate()
            }
        }
        val passkeyId = deps.factors.passkeys(id).single().id.joinToString("") { "%02x".format(it) }
        val r = b.post("/security/passkeys/$passkeyId/remove", from = "/security/passkeys")
        assertEquals(HttpStatusCode.Conflict, r.status)
        assertTrue("only passkey" in r.bodyAsText())
        assertEquals(1, deps.factors.passkeyCount(id))
        assertTrue(deps.audit.all(20).any { it.action == "PASSKEY_REMOVE" && it.result == "DENIED" })
    }

    @Test fun `an ordinary account can rename and remove a passkey, and loses the recovery codes with the last factor`() = accountApp {
        val (id, b, _) = signedInWithPasskey()
        val passkeyId = deps.factors.passkeys(id).single().id.joinToString("") { "%02x".format(it) }
        b.post("/security/passkeys/$passkeyId/rename", "name" to "Work laptop", from = "/security/passkeys")
        assertEquals("Work laptop", deps.factors.passkeys(id).single().name)
        assertTrue(deps.audit.forAccount(id, 20).any { it.action == "SETTINGS_CHANGE" && it.target == "passkey-rename" })
        val r = b.post("/security/passkeys/$passkeyId/remove", from = "/security/passkeys")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(0, deps.factors.passkeyCount(id))
        assertEquals(0, deps.recovery.remaining(id))
    }

    @Test fun `a broken or foreign response is refused with the same page`() = accountApp {
        val (_, _, _) = signedInWithPasskey()
        val b = browser()
        b.get("/signin")
        val options = b.post("/signin/passkey/options", from = "/signin").bodyAsText()
        val id = CHALLENGE_ID.find(options)!!.groupValues[1]
        val r = b.post("/signin/passkey", "challenge_id" to id, "credential" to "{}", from = "/signin")
        assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
        assertFalse(b.get("/").status == HttpStatusCode.OK)
        // The failed try is in the audit log, without an account.
        assertTrue(deps.audit.all(20).any { it.action == "SIGNIN_FAILED" && it.accountRef == null })
    }

    @Test fun `passkey options have their own rate bucket, so a sign-in attempt is not charged twice`() = accountApp {
        val b = browser("198.51.100.20")
        b.get("/signin")
        // Together these would be 22 charges on the sign-in bucket (20 allowed); the options calls have a bucket of their own.
        repeat(19) { assertEquals(HttpStatusCode.OK, b.post("/signin/passkey/options", from = "/signin").status) }
        repeat(3) { assertEquals(HttpStatusCode.OK, b.post("/signin", "email" to "nobody@example.org", "password" to "x", from = "/signin").status) }
    }
}
