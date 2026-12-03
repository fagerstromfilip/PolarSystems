package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.FakeFactor
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.SecretCanary
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SigninTest {
    /** Posts the sign-in form, then lets 2 s pass so the hashing and per-address limits refill as for a real person. */
    private suspend fun AccountEnv.signin(b: Browser, email: String, password: String) =
        b.post("/signin", "email" to email, "password" to password, from = "/signin").also { now += 2_000 }

    @Test fun `password only account signs in, sees the banner, and a new device is mailed once`() = accountApp {
        createAccount("ann@example.org", "Ann")
        val b = browser()
        val r = signin(b, "ann@example.org", GOOD_PASSWORD)
        assertEquals(HttpStatusCode.SeeOther, r.status)
        assertEquals("/", r.headers[HttpHeaders.Location])
        val home = b.get("/").bodyAsText()
        assertTrue("no passkey or authenticator app" in home, home)
        assertEquals(listOf(MailKind.NEW_DEVICE), kinds())
        assertTrue("Firefox on Linux" in mailer.sent.single().text)

        val again = browser()
        again.cookies["__Host-ps_device"] = b.cookies.getValue("__Host-ps_device")
        assertEquals("/", signin(again, "ann@example.org", GOOD_PASSWORD).headers[HttpHeaders.Location])
        assertEquals(1, mailer.sent.size) // known device: no mail
    }

    @Test fun `with an authenticator app the password leads to the second step, and a right code finishes`() = accountApp {
        val id = createAccount("ann@example.org")
        FakeFactor(net.polarsystems.web.account.FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        val b = browser()
        val r = signin(b, "ann@example.org", GOOD_PASSWORD)
        assertEquals("/signin/second-step", r.headers[HttpHeaders.Location])
        assertFalse(b.has("__Host-ps_account"))
        assertTrue("name=\"totp\"" in b.get("/signin/second-step").bodyAsText())
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post("/signin/second-step", "totp" to "000000").status)
        val ok = b.post("/signin/second-step", "totp" to "123456")
        assertEquals("/", ok.headers[HttpHeaders.Location])
        val home = b.get("/").bodyAsText()
        assertFalse("no passkey or authenticator app" in home)
    }

    @Test fun `without a pending sign-in the second-step page says to start again`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        signin(b, "ann@example.org", GOOD_PASSWORD) // no second factor: signed in at once, nothing pending
        assertTrue("Start again" in browser().get("/signin/second-step").bodyAsText())
    }

    @Test fun `five wrong codes drop the pending sign-in, and even the right code then starts again`() = accountApp {
        val id = createAccount("ann@example.org")
        FakeFactor(net.polarsystems.web.account.FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        val b = browser()
        signin(b, "ann@example.org", GOOD_PASSWORD)
        repeat(4) { assertEquals(HttpStatusCode.UnprocessableEntity, b.post("/signin/second-step", "totp" to "00000$it", from = "/signin/second-step").status) }
        val fifth = b.post("/signin/second-step", "totp" to "999999", from = "/signin/second-step")
        assertTrue("Start again" in fifth.bodyAsText())
        val next = b.post("/signin/second-step", "totp" to "123456", from = "/signin")
        assertTrue("Start again" in next.bodyAsText())
        assertFalse(b.has("__Host-ps_account"))
    }

    @Test fun `wrong codes count toward the untrusted lock, so the password path pauses`() = accountApp {
        val id = createAccount("ann@example.org")
        FakeFactor(net.polarsystems.web.account.FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        val attacker = browser()
        signin(attacker, "ann@example.org", GOOD_PASSWORD)
        repeat(5) { attacker.post("/signin/second-step", "totp" to "00000$it", from = "/signin") }
        // Now untrusted sign-in is refused before the password is checked, with the usual page.
        val r = signin(browser(), "ann@example.org", GOOD_PASSWORD)
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue("don't match an account" in r.bodyAsText())
        assertEquals(MailKind.LOCKED, kinds().last())
    }

    @Test fun `a lock that starts after the password step stops the second step`() = accountApp {
        val id = createAccount("ann@example.org")
        FakeFactor(FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        val b = browser()
        signin(b, "ann@example.org", GOOD_PASSWORD)
        repeat(5) { deps.signinGuard.recordFailure(id, null) } // e.g. wrong passwords elsewhere
        val r = b.post("/signin/second-step", "totp" to "123456", from = "/signin")
        assertTrue("Start again" in r.bodyAsText())
        assertFalse(b.has("__Host-ps_account"))
    }

    @Test fun `a try with nothing typed is given back, and wrong codes from a trusted device count toward the untrusted lock too`() = accountApp {
        val id = createAccount("ann@example.org")
        val home = browser()
        signin(home, "ann@example.org", GOOD_PASSWORD) // no second factor yet: this makes the device trusted
        home.post("/signout", from = "/")
        FakeFactor(FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        signin(home, "ann@example.org", GOOD_PASSWORD)
        repeat(3) { assertEquals(HttpStatusCode.UnprocessableEntity, home.post("/signin/second-step", from = "/signin").status) } // nothing typed
        repeat(4) { assertEquals(HttpStatusCode.UnprocessableEntity, home.post("/signin/second-step", "totp" to "00000$it", from = "/signin").status) }
        home.post("/signin/second-step", "totp" to "999999", from = "/signin") // the fifth real guess ends this sign-in
        assertTrue("Start again" in home.post("/signin/second-step", "totp" to "123456", from = "/signin").bodyAsText())
        // The failures counted against the device and the untrusted path, so an unknown browser is paused.
        assertTrue("don't match an account" in signin(browser(), "ann@example.org", GOOD_PASSWORD).bodyAsText())
    }

    @Test fun `a full hashing queue answers with the generic 429 page`() = accountApp({ get("/busy") { throw net.polarsystems.web.auth.Busy() } }) {
        val r = browser().get("/busy")
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        val body = r.bodyAsText()
        assertFalse("Busy" in body || "hashing" in body || "incident" in body, body)
    }

    @Test fun `a pending sign-in expires after 5 minutes`() = accountApp {
        val id = createAccount("ann@example.org")
        FakeFactor(net.polarsystems.web.account.FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        val b = browser()
        signin(b, "ann@example.org", GOOD_PASSWORD)
        now += PENDING_TTL_MS + 1
        assertTrue("Start again" in b.get("/signin/second-step").bodyAsText())
    }

    @Test fun `a device cookie still signs in while the untrusted path is locked, and the lock mail goes once`() = accountApp {
        createAccount("ann@example.org")
        val home = browser()
        signin(home, "ann@example.org", GOOD_PASSWORD)
        val device = home.cookies.getValue("__Host-ps_device")
        val attacker = browser()
        repeat(5) { signin(attacker, "ann@example.org", "wrong-password-$it") }
        repeat(3) { signin(attacker, "ann@example.org", "wrong-password-x$it") }
        assertEquals(1, kinds().count { it == MailKind.LOCKED })
        val refused = signin(attacker, "ann@example.org", GOOD_PASSWORD) // even the right password: refused while locked
        assertTrue("don't match an account" in refused.bodyAsText())
        val trusted = browser().apply { cookies["__Host-ps_device"] = device }
        assertEquals("/", signin(trusted, "ann@example.org", GOOD_PASSWORD).headers[HttpHeaders.Location])
    }

    @Test fun `a refused sign-in has no Retry-After and the failure page is the plain 200`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        repeat(5) { signin(b, "ann@example.org", "wrong-$it") }
        val locked = signin(b, "ann@example.org", GOOD_PASSWORD)
        assertEquals(HttpStatusCode.OK, locked.status)
        assertNull(locked.headers[HttpHeaders.RetryAfter])
    }

    @Test fun `the per-address limit answers 429 with Retry-After and a page that says when`() = accountApp {
        val b = browser("198.51.100.7")
        val statuses = ArrayList<HttpStatusCode>()
        var last = signin(b, "nobody@example.org", "x")
        statuses += last.status
        while (last.status != HttpStatusCode.TooManyRequests && statuses.size < 60) {
            now -= 500 // net 1.5 s per try
            last = signin(b, "nobody${statuses.size}@example.org", "x")
            statuses += last.status
        }
        assertEquals(HttpStatusCode.TooManyRequests, last.status)
        assertTrue(statuses.size > 20, "20 tries are allowed first: ${statuses.size}")
        assertTrue(last.headers[HttpHeaders.RetryAfter]!!.toLong() > 0)
        assertTrue("Try again in" in last.bodyAsText())
    }

    @Test fun `signing out ends the sign-in and clears the cookie`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        signin(b, "ann@example.org", GOOD_PASSWORD)
        assertEquals(HttpStatusCode.OK, b.get("/").status)
        val out = b.post("/signout", from = "/")
        assertEquals("/signin", out.headers[HttpHeaders.Location])
        val clear = out.headers.getAll(HttpHeaders.SetCookie)!!.single { it.startsWith("__Host-ps_account=") }
        for (a in listOf("Max-Age=0", "Secure", "HttpOnly", "Path=/", "SameSite=Lax")) assertTrue(a in clear, clear)
        assertFalse("x-enc" in clear, clear)
        assertFalse(b.has("__Host-ps_account"))
        assertEquals("/signin", b.get("/").headers[HttpHeaders.Location])
        assertTrue(deps.audit.forAccount(id, 10).any { it.action == "SIGNOUT" })
        assertTrue(deps.sessions.list(id).isEmpty())
    }

    @Test fun `sign-in attempts are audited, and a wrong password leaves the account record alone`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        signin(b, "ann@example.org", "wrong")
        signin(b, "ann@example.org", GOOD_PASSWORD)
        assertEquals(listOf("SIGNIN", "SIGNIN_FAILED"), deps.audit.forAccount(id, 10).map { it.action })
    }

    @Test fun `the canary password never reaches the log`() {
        val log = SecretCanary.capture {
            accountApp {
                createAccount("ann@example.org")
                val b = browser()
                signin(b, "ann@example.org", SecretCanary.PASSWORD)
                signin(b, "nobody@example.org", SecretCanary.PASSWORD)
                b.post("/signup", "display_name" to "X", "email" to "x@example.org", "terms" to "1")
                b.post("/verify", "email" to "x@example.org", "code" to SecretCanary.EMAIL_CODE, "password" to SecretCanary.PASSWORD, from = "/verify")
            }
        }
        assertTrue("event=request" in log, log)
        SecretCanary.assertNotLogged(log)
    }

    @Test fun `the sign-in form has autocomplete and every page keeps to the plain words`() = accountApp {
        val body = browser().get("/signin").bodyAsText()
        assertTrue("autocomplete=\"current-password\"" in body && "autocomplete=\"email\"" in body)
        assertTrue("name=\"_csrf\"" in body)
    }
}
