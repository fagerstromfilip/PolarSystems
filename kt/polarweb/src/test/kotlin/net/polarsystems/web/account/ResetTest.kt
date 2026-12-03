package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.GOOD_PASSWORD_2
import net.polarsystems.web.support.accountApp
import net.polarsystems.web.support.withoutCsrf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResetTest {
    @Test fun `after a reset an account with an authenticator app still gets the second step`() = accountApp {
        val id = createAccount("ann@example.org")
        val signedIn = browser()
        signedIn.signIn("ann@example.org")
        enableTotp(signedIn)
        mailer.sent.clear()

        val b = browser()
        assertEquals(HttpStatusCode.OK, b.post("/reset", "email" to "ann@example.org", from = "/reset").status)
        val mail = mailer.sent.single()
        assertEquals(listOf(MailKind.RESET), kinds())
        // A wrong password policy keeps the code usable.
        val weak = b.post("/reset/confirm", "email" to "ann@example.org", "code" to codeOf(mail), "password" to "short", from = "/reset/confirm")
        assertEquals(HttpStatusCode.UnprocessableEntity, weak.status)
        val done = b.post("/reset/confirm", "email" to "ann@example.org", "code" to codeOf(mail), "password" to GOOD_PASSWORD_2, from = "/reset/confirm")
        assertEquals(HttpStatusCode.OK, done.status)
        assertEquals(MailKind.PASSWORD_CHANGED, kinds().last())
        assertTrue(deps.sessions.list(id).isEmpty(), "every sign-in ended")
        assertEquals("/signin", signedIn.get("/").location())
        assertNotNull(deps.factors.totp(id), "the second factor stays")
        // The code is used up.
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post("/reset/confirm", "email" to "ann@example.org", "code" to codeOf(mail), "password" to GOOD_PASSWORD, from = "/reset/confirm").status)

        val next = browser()
        assertEquals("/signin/second-step", next.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD_2, from = "/signin").location())
        assertTrue(deps.audit.all(20).any { it.action == "PASSWORD_RESET" })
    }

    @Test fun `the request page is identical for known, unknown and unverified addresses`() = accountApp {
        createAccount("known@example.org")
        createAccount("fresh@example.org", verified = false)
        suspend fun ask(email: String) = browser().post("/reset", "email" to email, from = "/reset").let { it.status to it.bodyAsText().withoutCsrf() }
        val known = ask("known@example.org")
        assertEquals(known, ask("nobody@example.org"))
        assertEquals(known, ask("fresh@example.org"))
        assertEquals(known, ask("not an address"))
        assertTrue("If that address has an account, we sent a link." in known.second)
        assertFalse("known@example.org" in known.second)
        assertEquals(setOf("known@example.org", "fresh@example.org"), mailer.sent.map { it.to }.toSet())
    }

    @Test fun `a reset link works once and marks an unverified address verified`() = accountApp {
        val id = createAccount("fresh@example.org", verified = false)
        val b = browser()
        b.post("/reset", "email" to "fresh@example.org", from = "/reset")
        val token = tokenOf(mailer.sent.single())
        val form = b.get("/reset/confirm?token=$token")
        assertEquals(HttpStatusCode.OK, form.status)
        assertNotNull(deps.accounts.findById(id)!!.let { it.passwordHash }.takeIf { true })
        assertNull(deps.accounts.findById(id)!!.verifiedAt, "opening the form changes nothing")
        assertEquals(HttpStatusCode.OK, b.get("/reset?token=$token").status)
        val ok = b.post("/reset/confirm", "token" to token, "password" to GOOD_PASSWORD_2, from = "/reset/confirm?token=$token")
        assertEquals(HttpStatusCode.OK, ok.status)
        assertNotNull(deps.accounts.findById(id)!!.verifiedAt)
        assertEquals("/", browser().post("/signin", "email" to "fresh@example.org", "password" to GOOD_PASSWORD_2, from = "/signin").location())
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post("/reset/confirm", "token" to token, "password" to GOOD_PASSWORD, from = "/reset/confirm").status)
    }

    @Test fun `wrong codes are limited per address`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        var limited = false
        repeat(14) {
            val r = b.post("/reset/confirm", "email" to "ann@example.org", "code" to "00000000", "password" to GOOD_PASSWORD_2, from = "/reset/confirm")
            if (r.status == HttpStatusCode.TooManyRequests) limited = true
        }
        assertTrue(limited)
    }

    @Test fun `the sign-in page links to the reset page and to sign up`() = accountApp {
        val page = browser().get("/signin").bodyAsText()
        assertTrue("href=\"/reset\"" in page && "Forgot your password?" in page)
        assertTrue("href=\"/signup\"" in page)
    }
}
