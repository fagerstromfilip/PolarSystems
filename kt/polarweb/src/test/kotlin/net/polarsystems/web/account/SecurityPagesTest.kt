package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.GOOD_PASSWORD_2
import net.polarsystems.web.support.accountApp
import net.polarsystems.web.support.withoutCsrf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SecurityPagesTest {
    private suspend fun AccountEnv.signedIn(email: String = "ann@example.org"): Browser = browser().also { it.signIn(email) }

    @Test fun `a password only account changes its password after a password step-up`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = signedIn()
        val other = signedIn()
        assertTrue(b.get(PASSWORD_PAGE).location()!!.startsWith("/step-up"))
        b.stepUp(PASSWORD_PAGE, "password", GOOD_PASSWORD)
        // The policy applies.
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post(PASSWORD_PAGE, "password" to "short", from = PASSWORD_PAGE).status)
        val ok = b.post(PASSWORD_PAGE, "password" to GOOD_PASSWORD_2, from = PASSWORD_PAGE)
        assertEquals(HttpStatusCode.OK, ok.status)
        assertTrue(MailKind.PASSWORD_CHANGED in kinds())
        assertTrue(deps.audit.all(20).any { it.action == "PASSWORD_CHANGE" })
        // The other sign-in ended; this one stays.
        assertEquals("/signin", other.get(SECURITY_PAGE).location())
        assertEquals(HttpStatusCode.OK, b.get(SECURITY_PAGE).status)
        assertEquals(1, deps.sessions.list(id).size)
        val fresh = browser()
        assertEquals(HttpStatusCode.OK, fresh.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin").status)
        assertEquals("/", fresh.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD_2, from = "/signin").location())
    }

    @Test fun `an account with an authenticator app cannot use its password to step up`() = accountApp {
        createAccount("ann@example.org")
        val b = signedIn()
        val (secret, _) = enableTotp(b)
        now += 11 * 60_000
        assertTrue(b.get(PASSWORD_PAGE).location()!!.startsWith("/step-up"))
        val r = b.post("/step-up", "password" to GOOD_PASSWORD, "next" to PASSWORD_PAGE, from = "/step-up")
        assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
        assertTrue(b.get(PASSWORD_PAGE).location()!!.startsWith("/step-up"))
        b.stepUp(PASSWORD_PAGE, "totp", codeFor(secret))
        assertEquals(HttpStatusCode.OK, b.get(PASSWORD_PAGE).status)
    }

    @Test fun `a step-up older than ten minutes redirects`() = accountApp {
        createAccount("ann@example.org")
        val b = signedIn()
        b.stepUp(PASSWORD_PAGE, "password", GOOD_PASSWORD)
        assertEquals(HttpStatusCode.OK, b.get(PASSWORD_PAGE).status)
        now += 11 * 60_000
        assertTrue(b.get(PASSWORD_PAGE).location()!!.startsWith("/step-up"))
        assertTrue(b.get(EMAIL_PAGE).location()!!.startsWith("/step-up"))
    }

    @Test fun `end others leaves exactly the current sign-in and one sign-in can be ended`() = accountApp {
        val id = createAccount("ann@example.org")
        val a = signedIn(); val b = signedIn(); val c = signedIn()
        assertEquals(3, deps.sessions.list(id).size)
        val page = a.get(SECURITY_PAGE).bodyAsText()
        assertTrue("This sign-in" in page && "End all other sign-ins" in page)
        assertEquals(SECURITY_PAGE, a.post("/security/signins/end-others", from = SECURITY_PAGE).location())
        assertEquals(1, deps.sessions.list(id).size)
        assertEquals(HttpStatusCode.OK, a.get(SECURITY_PAGE).status)
        assertEquals("/signin", b.get(SECURITY_PAGE).location())
        assertEquals("/signin", c.get(SECURITY_PAGE).location())
        assertTrue(deps.audit.all(20).any { it.action == "SESSION_REVOKE" })
        // Ending the current one signs out; an id of another account is ignored.
        val other = createAccount("bob@example.org")
        val bob = signedIn("bob@example.org")
        val bobSignin = hex(deps.sessions.list(other).single().id.bytes)
        a.post("/security/signins/$bobSignin/end", from = "/")
        assertEquals(1, deps.sessions.list(other).size)
        val mine = hex(deps.sessions.list(id).single().id.bytes)
        assertEquals("/signin", a.post("/security/signins/$mine/end", from = "/").location())
        assertEquals(0, deps.sessions.list(id).size)
        assertEquals(HttpStatusCode.OK, bob.get(SECURITY_PAGE).status)
    }

    @Test fun `the overview shows factors and activity and never a secret`() = accountApp {
        createAccount("ann@example.org")
        val b = signedIn()
        assertTrue("no passkey or authenticator app" in b.get(SECURITY_PAGE).bodyAsText().replace("Your account has no passkey", "no passkey"))
        val (secret, done) = enableTotp(b)
        val page = b.get(SECURITY_PAGE).bodyAsText().replace("⁨", "").replace("⁩", "")
        assertTrue("Authenticator app: on since" in page, page)
        assertTrue("Recovery codes left: 10" in page)
        assertFalse(SECRET_IN_PAGE.containsMatchIn(page))
        assertTrue(RECOVERY_IN_PAGE.findAll(done).none { it.value in page })
        assertFalse(base32Of(secret) in page)
        assertFalse("Your account has no passkey" in page, "the banner goes once there is a second factor")
        assertTrue("sign in" in page)
    }

    private fun base32Of(secret: ByteArray) = net.polarsystems.web.auth.base32(secret)

    @Test fun `an email change completes only after the code from the new address`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = signedIn()
        b.stepUp(EMAIL_PAGE, "password", GOOD_PASSWORD)
        val sent = b.post(EMAIL_PAGE, "email" to "New@Example.org", from = EMAIL_PAGE)
        assertEquals(HttpStatusCode.OK, sent.status)
        assertEquals("ann@example.org", deps.accounts.findById(id)!!.emailNorm)
        val toNew = mailer.sent.single { it.to == "New@example.org" }
        assertTrue(MailKind.EMAIL_CHANGE_NEW in kinds() && MailKind.EMAIL_CHANGE_OLD in kinds())
        assertEquals("ann@example.org", mailer.sent.single { it.subject == deps.tr.t(net.polarsystems.i18n.Locale.EN, "web-mail-email-change-old-subject") }.to)
        // Nothing changes until the confirm; a wrong code changes nothing.
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post(EMAIL_CONFIRM_PAGE, "code" to "00000000", from = EMAIL_CONFIRM_PAGE).status)
        assertEquals("ann@example.org", deps.accounts.findById(id)!!.emailNorm)
        // Another account's session cannot use the code.
        createAccount("eve@example.org")
        val eve = signedIn("eve@example.org")
        assertEquals(HttpStatusCode.UnprocessableEntity, eve.post(EMAIL_CONFIRM_PAGE, "token" to tokenOf(toNew), from = EMAIL_CONFIRM_PAGE).status)
        assertEquals(HttpStatusCode.OK, b.post(EMAIL_CONFIRM_PAGE, "code" to codeOf(toNew), from = EMAIL_CONFIRM_PAGE).status)
        val row = deps.accounts.findById(id)!!
        assertEquals("new@example.org", row.emailNorm)
        assertEquals("New@example.org", row.emailDisplay, "the local part keeps the case that was typed")
        assertNotNull(deps.accounts.findByEmail("new@example.org"))
        assertEquals(null, deps.accounts.findByEmail("ann@example.org"))
        // The code is used up.
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post(EMAIL_CONFIRM_PAGE, "code" to codeOf(toNew), from = EMAIL_CONFIRM_PAGE).status)
    }

    @Test fun `a taken address gets the same page and cannot be confirmed`() = accountApp {
        createAccount("ann@example.org")
        val bobId = createAccount("bob@example.org")
        val b = signedIn()
        b.stepUp(EMAIL_PAGE, "password", GOOD_PASSWORD)
        mailer.sent.clear()
        val taken = b.post(EMAIL_PAGE, "email" to "bob@example.org", from = EMAIL_PAGE).bodyAsText().withoutCsrf()
        val sentBefore = mailer.sent.size
        val free = b.post(EMAIL_PAGE, "email" to "free@example.org", from = EMAIL_PAGE).bodyAsText().withoutCsrf()
        assertEquals(taken, free)
        assertEquals(0, sentBefore, "nothing is mailed for a taken address")
        // The address is taken between request and confirm: the confirm refuses.
        val toFree = mailer.sent.single { it.to == "free@example.org" }
        createAccount("free@example.org")
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post(EMAIL_CONFIRM_PAGE, "code" to codeOf(toFree), from = EMAIL_CONFIRM_PAGE).status)
        assertEquals("bob@example.org", deps.accounts.findById(bobId)!!.emailNorm)
    }

    @Test fun `a reset code mailed before an email or password change stops working`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = signedIn()
        suspend fun resetMail(): net.polarsystems.web.mail.Mail {
            mailer.sent.clear()
            browser().post("/reset", "email" to deps.accounts.findById(id)!!.emailNorm, from = "/reset")
            return mailer.sent.single { it.subject == deps.tr.t(net.polarsystems.i18n.Locale.EN, "web-mail-reset-subject") }
        }
        // Password change.
        var old = resetMail()
        b.stepUp(PASSWORD_PAGE, "password", GOOD_PASSWORD)
        assertEquals(HttpStatusCode.OK, b.post(PASSWORD_PAGE, "password" to GOOD_PASSWORD_2, from = PASSWORD_PAGE).status)
        assertEquals(HttpStatusCode.UnprocessableEntity, browser().post("/reset/confirm", "token" to tokenOf(old), "password" to GOOD_PASSWORD, from = "/reset/confirm").status)
        // Email change: a reset code for the old address, issued before.
        old = resetMail()
        b.stepUp(EMAIL_PAGE, "password", GOOD_PASSWORD_2)
        b.post(EMAIL_PAGE, "email" to "new@example.org", from = EMAIL_PAGE)
        val toNew = mailer.sent.single { it.to == "new@example.org" }
        assertEquals(HttpStatusCode.OK, b.post(EMAIL_CONFIRM_PAGE, "code" to codeOf(toNew), from = EMAIL_CONFIRM_PAGE).status)
        assertEquals(HttpStatusCode.UnprocessableEntity, browser().post("/reset/confirm", "token" to tokenOf(old), "password" to GOOD_PASSWORD, from = "/reset/confirm").status)
    }

    @Test fun `the current sign-in has no end button`() = accountApp {
        val id = createAccount("ann@example.org")
        val a = signedIn()
        assertFalse("/end\"" in a.get(SECURITY_PAGE).bodyAsText())
        signedIn()
        val page = a.get(SECURITY_PAGE).bodyAsText()
        assertEquals(1, Regex("/security/signins/[0-9a-f]{32}/end").findAll(page).count())
        assertEquals(2, deps.sessions.list(id).size)
    }

    @Test fun `a recovered owner without a factor is refused by an ADMIN route until a factor is added`() = accountApp(adminProbe) {
        val id = createAccount("ann@example.org")
        deps.accounts.setOwner(id)
        val b = signedIn()
        b.stepUp("/security/admin-probe", "password", GOOD_PASSWORD)
        assertTrue(b.get("/security/admin-probe").location()!!.startsWith("/step-up"))
        val (secret, _) = enableTotp(b)
        b.stepUp("/security/admin-probe", "totp", codeFor(secret.also { now += 30_000 }))
        assertEquals(HttpStatusCode.OK, b.get("/security/admin-probe").status)
    }

    private val adminProbe: io.ktor.server.routing.Route.() -> Unit = {
        requireStepUp(StepUpKind.ADMIN) { get("/security/admin-probe") { call.respondText("ok") } }
    }
}
