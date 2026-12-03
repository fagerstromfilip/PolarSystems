package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.GOOD_PASSWORD_2
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.accountApp
import net.polarsystems.web.support.withoutCsrf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SignupTest {
    private suspend fun AccountEnv.signinPost(email: String, password: String) =
        browser().post("/signin", "email" to email, "password" to password, from = "/signin")

    private suspend fun Browser.signup(email: String, name: String = "Tester") =
        post("/signup", "display_name" to name, "email" to email, "terms" to "1")

    private suspend fun Browser.verify(email: String, code: String, password: String = GOOD_PASSWORD) =
        post("/verify", "email" to email, "code" to code, "password" to password, from = "/verify")

    private suspend fun AccountEnv.signupAndVerify(b: Browser, email: String, name: String = "Tester") {
        assertEquals(HttpStatusCode.OK, b.signup(email, name).status)
        val r = b.verify(email, codeOf(mailer.sent.last()))
        assertEquals(HttpStatusCode.SeeOther, r.status)
    }

    @Test fun `sign-up, then the emailed code, verifies the account and lands on the second-step page`() = accountApp {
        val b = browser()
        val page = b.signup("Ann@Example.org", "Ann")
        assertEquals(HttpStatusCode.OK, page.status)
        val body = page.bodyAsText()
        assertTrue("Check your inbox" in body)
        assertEquals(listOf(MailKind.VERIFY), kinds())
        assertNull(deps.accounts.findByEmail("ann@example.org")!!.verifiedAt)
        assertEquals("Ann@example.org", deps.accounts.findByEmail("ann@example.org")!!.emailDisplay)

        val r = b.verify("Ann@Example.org", codeOf(mailer.sent.single()))
        assertEquals(HttpStatusCode.SeeOther, r.status)
        assertEquals("/welcome/second-step", r.headers[HttpHeaders.Location])
        assertNotNull(deps.accounts.findByEmail("ann@example.org")!!.verifiedAt)
        assertTrue(b.has("__Host-ps_account") && b.has("__Host-ps_device"))

        val welcome = b.get("/welcome/second-step").bodyAsText()
        assertTrue("Add a passkey" in welcome)
        assertTrue("Set up an authenticator app" in welcome)
        assertTrue("I understand the risk, skip for now" in welcome)
        val skip = b.post("/welcome/second-step")
        assertEquals("/", skip.headers[HttpHeaders.Location])
        val actions = deps.audit.forAccount(deps.accounts.findByEmail("ann@example.org")!!.id, 10).map { it.action }
        assertTrue(setOf("SIGNUP", "VERIFY_EMAIL", "SIGNIN").all { it in actions }, actions.toString())
    }

    @Test fun `the mail link only asks to confirm on GET and is used up by the POST`() = accountApp {
        val b = browser()
        b.signup("ann@example.org")
        val token = tokenOf(mailer.sent.single())
        val get = b.get("/verify?token=$token")
        assertEquals(HttpStatusCode.OK, get.status)
        assertNull(deps.accounts.findByEmail("ann@example.org")!!.verifiedAt)
        val r = b.post("/verify", "token" to token, "password" to GOOD_PASSWORD, from = "/verify?token=$token")
        assertEquals("/welcome/second-step", r.headers[HttpHeaders.Location])
        assertNotNull(deps.accounts.findByEmail("ann@example.org")!!.verifiedAt)
        val again = browser().post("/verify", "token" to token, "password" to GOOD_PASSWORD, from = "/verify")
        assertEquals(HttpStatusCode.UnprocessableEntity, again.status)
    }

    @Test fun `a wrong code or another address does not verify`() = accountApp {
        val b = browser()
        b.signup("ann@example.org")
        val code = codeOf(mailer.sent.single())
        assertEquals(HttpStatusCode.UnprocessableEntity, b.verify("ann@example.org", "00000000").status)
        assertEquals(HttpStatusCode.UnprocessableEntity, b.verify("other@example.org", code).status)
        assertNull(deps.accounts.findByEmail("ann@example.org")!!.verifiedAt)
    }

    @Test fun `an unverified account has no password and cannot sign in`() = accountApp {
        val b = browser()
        b.signup("ann@example.org")
        assertNull(deps.accounts.findByEmail("ann@example.org")!!.passwordHash)
        val r = b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD)
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue("don't match an account" in r.bodyAsText())
        assertFalse(b.has("__Host-ps_account"))
    }

    @Test fun `sign-up for an existing address looks the same and mails that address`() = accountApp {
        val fresh = browser().signup("new@example.org").bodyAsText()
        createAccount("old@example.org")
        mailer.sent.clear()
        val existing = browser().signup("old@example.org")
        assertEquals(HttpStatusCode.OK, existing.status)
        assertEquals(fresh.withoutCsrf().replace("new@example.org", "X"), existing.bodyAsText().withoutCsrf().replace("old@example.org", "X"))
        assertEquals(listOf(MailKind.SIGNUP_EXISTING), kinds())
        assertEquals("old@example.org", mailer.sent.single().to)
    }

    @Test fun `the same address in fullwidth letters and other case takes the existing-account path`() = accountApp {
        createAccount("admin@example.com")
        val r = browser().signup("\uFF21dmin@Example.COM")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(listOf(MailKind.SIGNUP_EXISTING), kinds())
        assertEquals(1, listOf("admin@example.com").count { deps.accounts.findByEmail(it) != null })
    }

    @Test fun `an attacker's sign-up cannot give anyone a known password for the victim's account`() = accountApp {
        val victim = browser()
        val first = victim.signup("ann@example.org").bodyAsText()
        // The attacker signs up for the victim's address too, and has no code: nothing they can send sets a password.
        val attacker = browser()
        val second = attacker.signup("ann@example.org").bodyAsText()
        assertEquals(first.withoutCsrf(), second.withoutCsrf())
        assertEquals(listOf(MailKind.VERIFY, MailKind.VERIFY), kinds())
        assertEquals(HttpStatusCode.UnprocessableEntity, attacker.verify("ann@example.org", "00000000", GOOD_PASSWORD_2).status)
        assertNull(deps.accounts.findByEmail("ann@example.org")!!.passwordHash)
        // The victim, who has the code, chooses the password.
        assertEquals(HttpStatusCode.SeeOther, victim.verify("ann@example.org", codeOf(mailer.sent.last())).status)
        assertEquals("/", signinPost("ann@example.org", GOOD_PASSWORD).headers[HttpHeaders.Location])
        assertEquals(HttpStatusCode.OK, signinPost("ann@example.org", GOOD_PASSWORD_2).status)
    }

    @Test fun `verify only takes a password for an unverified account`() = accountApp {
        val b = browser()
        b.signup("ann@example.org")
        val code = codeOf(mailer.sent.single())
        assertEquals(HttpStatusCode.SeeOther, b.verify("ann@example.org", code).status)
        // The account is verified now: a code mailed later, with a new password, is answered like a wrong code.
        val id = deps.accounts.findByEmail("ann@example.org")!!.id
        val late = deps.emailCodes.issue(id, net.polarsystems.web.auth.CodePurpose.VERIFY)
        assertEquals(HttpStatusCode.UnprocessableEntity, browser().verify("ann@example.org", late.code8, GOOD_PASSWORD_2).status)
        assertEquals(HttpStatusCode.UnprocessableEntity, browser().post("/verify", "token" to late.linkToken, "password" to GOOD_PASSWORD_2, from = "/verify").status)
        assertEquals("/", signinPost("ann@example.org", GOOD_PASSWORD).headers[HttpHeaders.Location])
        assertEquals(HttpStatusCode.OK, signinPost("ann@example.org", GOOD_PASSWORD_2).status)
    }

    @Test fun `a refused password on the verify page keeps the code usable`() = accountApp {
        val b = browser()
        b.signup("ann@example.org")
        val code = codeOf(mailer.sent.single())
        val weak = b.verify("ann@example.org", code, "password1234")
        assertEquals(HttpStatusCode.UnprocessableEntity, weak.status)
        assertTrue("too easy to guess" in weak.bodyAsText())
        assertNull(deps.accounts.findByEmail("ann@example.org")!!.verifiedAt)
        assertEquals(HttpStatusCode.SeeOther, b.verify("ann@example.org", code).status)
    }

    @Test fun `a display name with markup is escaped on the welcome page`() = accountApp {
        val b = browser()
        signupAndVerify(b, "ann@example.org", "<script>alert(1)</script>")
        val body = b.get("/welcome/second-step").bodyAsText()
        assertTrue("&lt;script&gt;" in body, body)
        assertFalse("<script>alert" in body)
    }

    @Test fun `bad input is refused, creates nothing and a password field is not accepted`() = accountApp {
        val b = browser()
        assertEquals(HttpStatusCode.BadRequest, b.post("/signup", "display_name" to "A", "email" to "ann@example.org", "password" to GOOD_PASSWORD).status)
        assertNull(deps.accounts.findByEmail("ann@example.org"))
        assertEquals(HttpStatusCode.UnprocessableEntity, b.signup("not-an-email").status)
        assertEquals(HttpStatusCode.UnprocessableEntity, b.signup("ann@example.org", name = " \u200B ").status)
        assertTrue(mailer.sent.isEmpty())
    }

    @Test fun `the sign-up page has no password field, the verify pages say the rules and set autocomplete`() = accountApp {
        val signup = browser().get("/signup").bodyAsText()
        assertFalse("type=\"password\"" in signup)
        assertTrue("autocomplete=\"email\"" in signup)
        for (path in listOf("/verify", "/verify?token=abc")) {
            val body = browser().get(path).bodyAsText()
            assertTrue("at least 12 characters" in body && "passphrase" in body && "passkey" in body, path)
            assertTrue("autocomplete=\"new-password\"" in body, path)
        }
    }

    @Test fun `the 6th sign-up from one address in the window gets 429 with Retry-After`() = accountApp {
        val b = browser("203.0.113.9")
        repeat(5) { assertEquals(HttpStatusCode.OK, b.signup("u$it@example.org").status, "sign-up $it") }
        val sixth = b.signup("u5@example.org")
        assertEquals(HttpStatusCode.TooManyRequests, sixth.status)
        assertNotNull(sixth.headers[HttpHeaders.RetryAfter])
        assertEquals(HttpStatusCode.OK, browser("203.0.113.10").signup("v@example.org").status)
    }

    @Test fun `guessing codes for one address is limited per address, whatever the client address`() = accountApp {
        browser().signup("ann@example.org")
        val statuses = (0 until 12).map { browser("203.0.113.${it + 1}").verify("ann@example.org", "0000000$it").status }
        assertEquals(HttpStatusCode.UnprocessableEntity, statuses.first())
        assertEquals(HttpStatusCode.TooManyRequests, statuses.last())
        assertNull(deps.accounts.findByEmail("ann@example.org")!!.verifiedAt)
    }

    @Test fun `the account host serves the second-step page only with a session`() = accountApp {
        val r = browser().get("/welcome/second-step")
        assertEquals("/signin", r.headers[HttpHeaders.Location])
    }
}
