package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.FakeFactor
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.GOOD_PASSWORD_2
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fixes from the final review of sign-in, step-up and reset. */
class ReviewFixesTest {
    private val probes: io.ktor.server.routing.Route.() -> Unit = {
        requireStepUp(StepUpKind.ACCOUNT) { get("/security/account-probe") { call.respondText("account ok") } }
    }

    @Test fun `strangers cannot drain the per-address or hashing buckets against a trusted device`() = accountApp {
        createAccount("ann@example.org")
        val home = browser("198.51.100.1")
        home.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin")
        home.post("/signout", from = "/")
        val device = home.cookies.getValue("__Host-ps_device")
        // 40 bogus tries from 40 clients with the clock still: the per-address bucket (30) and the shared hashing bucket (8) run dry.
        for (i in 0 until 40) browser("203.0.113.${i + 1}").post("/signin", "email" to "ann@example.org", "password" to "wrong-$i", from = "/signin")
        val stranger = browser("203.0.113.200").post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin")
        assertEquals(HttpStatusCode.TooManyRequests, stranger.status)
        val trusted = browser("198.51.100.1").apply { cookies["__Host-ps_device"] = device }
        assertEquals("/", trusted.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin").location())
    }

    @Test fun `five wrong step-up codes end the sign-in and count toward the untrusted lock`() = accountApp(probes) {
        val id = createAccount("ann@example.org")
        FakeFactor(FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        val b = browser()
        b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin")
        b.post("/signin/second-step", "totp" to "123456", from = "/signin/second-step")
        assertEquals(HttpStatusCode.OK, b.get("/").status)
        repeat(4) {
            assertEquals(HttpStatusCode.UnprocessableEntity, b.post("/step-up", "totp" to "00000$it", "next" to "/", from = "/step-up").status)
            now += 3_000
        }
        assertEquals("/signin", b.post("/step-up", "totp" to "000009", "next" to "/", from = "/step-up").location())
        assertEquals("/signin", b.get("/").location(), "the sign-in is over")
        // Those five also counted against the untrusted path, which is now paused (the right password from elsewhere is refused).
        val other = browser("192.0.2.9").post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin")
        assertEquals(HttpStatusCode.OK, other.status)
        assertTrue("don't match an account" in other.bodyAsText())
        assertTrue(MailKind.LOCKED in kinds())
    }

    @Test fun `wrong second-step codes from a trusted device count toward the untrusted lock too`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin") // gets the device cookie
        b.post("/signout", from = "/")
        FakeFactor(FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        now += 60_000
        assertEquals("/signin/second-step", b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin").location())
        repeat(5) { b.post("/signin/second-step", "totp" to "00000$it", from = "/signin/second-step"); now += 3_000 }
        val other = browser("192.0.2.9").post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin")
        assertTrue("don't match an account" in other.bodyAsText())
    }

    @Test fun `with a second factor a password step-up from before it no longer counts`() = accountApp(probes) {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin")
        b.post("/step-up", "password" to GOOD_PASSWORD, "next" to "/security/account-probe", from = "/step-up")
        assertEquals("account ok", b.get("/security/account-probe").bodyAsText())
        FakeFactor(FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        assertEquals(HttpStatusCode.Found, b.get("/security/account-probe").status)
        b.post("/step-up", "totp" to "123456", "next" to "/security/account-probe", from = "/step-up")
        assertEquals("account ok", b.get("/security/account-probe").bodyAsText())
    }

    @Test fun `a confirmed reset makes the browser a trusted device, so a locked-out user can sign in`() = accountApp {
        createAccount("ann@example.org")
        val attacker = browser("192.0.2.50")
        repeat(5) { attacker.post("/signin", "email" to "ann@example.org", "password" to "wrong-$it", from = "/signin"); now += 2_000 }
        val b = browser("192.0.2.51")
        assertTrue("don't match" in b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin").bodyAsText())
        b.post("/reset", "email" to "ann@example.org", from = "/reset")
        val code = codeOf(mailer.sent.last { it.subject.contains("Reset") })
        b.post("/reset/confirm", "email" to "ann@example.org", "code" to code, "password" to GOOD_PASSWORD_2, from = "/reset/confirm")
        assertTrue(b.has("__Host-ps_device"))
        assertEquals("/", b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD_2, from = "/signin").location())
        assertFalse(attacker.has("__Host-ps_device"))
    }

    @Test fun `the request path writes nothing that only some branches write`() = accountApp {
        val id = createAccount("ann@example.org")
        createAccount("fresh@example.org", verified = false)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        backgroundGate.set(gate) // background work waits: what is visible now is what the request path did itself
        val auditBefore = deps.audit.all(1000).size
        try {
            val b = browser(waitForMail = false)
            suspend fun signup(email: String) = b.post("/signup", "display_name" to "Ann", "email" to email, "terms" to "1", from = "/signup")
            signup("new@example.org"); signup("ann@example.org"); signup("fresh@example.org")
            for (email in listOf("ann@example.org", "nobody@example.org", "fresh@example.org")) b.post("/reset", "email" to email, from = "/reset")
            repeat(5) { browser("192.0.2.${it + 1}", waitForMail = false).post("/signin", "email" to "ann@example.org", "password" to "wrong-$it", from = "/signin") }
            assertNull(deps.accounts.findByEmail("new@example.org"), "no account row yet")
            assertEquals(auditBefore, deps.audit.all(1000).size, "no audit entry yet")
            assertTrue(mailer.sent.isEmpty())
            assertTrue(deps.signinGuard.check(id, null) is net.polarsystems.web.limit.GuardDecision.Proceed, "no failure counted yet")
        } finally {
            backgroundGate.set(null)
            gate.complete(Unit)
        }
        awaitMails()
        assertTrue(deps.accounts.findByEmail("new@example.org") != null)
        assertTrue(deps.audit.all(1000).size > auditBefore)
        assertTrue(deps.signinGuard.check(id, null) is net.polarsystems.web.limit.GuardDecision.Refuse, "the five failures count once the work runs")
        assertTrue(MailKind.VERIFY in kinds() && MailKind.SIGNUP_EXISTING in kinds() && MailKind.RESET in kinds())
    }

    @Test fun `new recovery codes are only written while the account still has a factor`() = accountApp {
        val id = createAccount("ann@example.org")
        assertNull(deps.recovery.generateIfFactor(id))
        assertEquals(0, deps.recovery.remaining(id))
        val key = ByteArray(16) { 5 }
        deps.factors.addPasskey(key, id, ByteArray(8) { 1 }, byteArrayOf(1), 0, ByteArray(16), "key", now)
        assertEquals(10, deps.recovery.generateIfFactor(id)!!.size)
        assertEquals(10, deps.recovery.remaining(id))
        deps.factors.removePasskey(id, key)
        assertEquals(0, deps.recovery.remaining(id), "the last factor takes the codes with it")
        assertNull(deps.recovery.generateIfFactor(id))
        assertEquals(0, deps.recovery.remaining(id), "and nothing writes them back")
    }
}
