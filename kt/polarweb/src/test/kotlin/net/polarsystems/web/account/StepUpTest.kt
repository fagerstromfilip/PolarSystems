package net.polarsystems.web.account

import net.polarsystems.web.dash.interstitialUrl
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.FakeFactor
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StepUpTest {
    @Volatile private var ran = 0

    private val probes: io.ktor.server.routing.Route.() -> Unit = {
        requireStepUp(StepUpKind.ACCOUNT) { get("/security/account-probe") { ran++; call.respondText("account ok") } }
        requireStepUp(StepUpKind.ADMIN) { get("/security/admin-probe") { ran++; call.respondText("admin ok") } }
    }

    private suspend fun AccountEnv.signedIn(email: String = "ann@example.org"): Browser {
        val b = browser()
        assertEquals("/", b.post("/signin", "email" to email, "password" to GOOD_PASSWORD, from = "/signin").headers[HttpHeaders.Location])
        return b
    }

    @Test fun `without a session the guarded page goes to sign-in`() = accountApp(probes) {
        assertEquals("/signin", browser().get("/security/account-probe").headers[HttpHeaders.Location])
    }

    @Test fun `a password only account passes ACCOUNT step-up with its password`() = accountApp(probes) {
        createAccount("ann@example.org")
        val b = signedIn()
        val r = b.get("/security/account-probe")
        assertEquals("/step-up?next=%2Fsecurity%2Faccount-probe&kind=account", r.headers[HttpHeaders.Location])
        assertEquals(0, ran, "the handler must not run on a redirect")
        val page = b.get(r.headers[HttpHeaders.Location]!!).bodyAsText()
        assertTrue("name=\"password\"" in page && "autocomplete=\"current-password\"" in page)

        val before = b.cookies.getValue("__Host-ps_account")
        val wrong = b.post("/step-up", "password" to "wrong", "next" to "/security/account-probe", from = "/step-up")
        assertEquals(HttpStatusCode.UnprocessableEntity, wrong.status)
        assertEquals(HttpStatusCode.Found, b.get("/security/account-probe").status)

        val ok = b.post("/step-up", "password" to GOOD_PASSWORD, "next" to "/security/account-probe", from = "/step-up")
        assertEquals("/security/account-probe", ok.headers[HttpHeaders.Location])
        assertNotEquals(before, b.cookies.getValue("__Host-ps_account"), "the session token rotates")
        assertEquals("account ok", b.get("/security/account-probe").bodyAsText())
        assertTrue(deps.audit.all(20).any { it.action == "STEP_UP" && it.result == "OK" })
    }

    @Test fun `ADMIN step-up offers a password only account no way through and says what is needed`() = accountApp(probes) {
        createAccount("ann@example.org")
        val b = signedIn()
        val location = b.get("/security/admin-probe").headers[HttpHeaders.Location]!!
        assertEquals("/step-up?next=%2Fsecurity%2Fadmin-probe&kind=admin", location)
        val page = b.get(location).bodyAsText()
        assertTrue("passkey or an authenticator app" in page)
        assertFalse("name=\"password\"" in page)
        assertEquals(0, ran)
    }

    @Test fun `no form values make a password only account pass an ADMIN route`() = accountApp(probes) {
        createAccount("ann@example.org")
        val b = signedIn()
        // The client no longer chooses the strength: a field called kind is refused outright ...
        val withKind = b.post("/step-up", "password" to GOOD_PASSWORD, "next" to "/security/admin-probe", "kind" to "account", from = "/step-up")
        assertEquals(HttpStatusCode.BadRequest, withKind.status)
        // ... and the password, the only proof this account has, counts as an ACCOUNT step-up only.
        val r = b.post("/step-up", "password" to GOOD_PASSWORD, "next" to "/security/admin-probe", from = "/step-up")
        assertEquals("/security/admin-probe", r.headers[HttpHeaders.Location])
        assertEquals(HttpStatusCode.Found, b.get("/security/admin-probe").status)
        assertEquals("account ok", b.get("/security/account-probe").bodyAsText())
        for (field in listOf("totp", "recovery")) {
            b.post("/step-up", field to "123456", "next" to "/security/admin-probe", from = "/step-up")
            assertEquals(HttpStatusCode.Found, b.get("/security/admin-probe").status, field)
        }
        assertEquals(1, ran) // only the one ACCOUNT probe ran
    }

    @Test fun `a step-up older than 10 minutes redirects again`() = accountApp(probes) {
        createAccount("ann@example.org")
        val b = signedIn()
        b.post("/step-up", "password" to GOOD_PASSWORD, "next" to "/security/account-probe", from = "/step-up")
        now += STEP_UP_WINDOW_MS
        assertEquals(HttpStatusCode.OK, b.get("/security/account-probe").status)
        now += 1
        assertEquals(HttpStatusCode.Found, b.get("/security/account-probe").status)
    }

    @Test fun `with an authenticator app the password does not count but the app passes both kinds`() = accountApp(probes) {
        val id = createAccount("ann@example.org")
        FakeFactor(FactorKind.TOTP).also { it.enable(id); deps.secondSteps.register(it) }
        val b = browser()
        b.post("/signin", "email" to "ann@example.org", "password" to GOOD_PASSWORD, from = "/signin")
        b.post("/signin/second-step", "totp" to "123456", from = "/signin/second-step")
        val page = b.get("/step-up?next=%2Fsecurity%2Faccount-probe&kind=account").bodyAsText()
        assertTrue("name=\"totp\"" in page && "name=\"password\"" !in page)
        val bad = b.post("/step-up", "password" to GOOD_PASSWORD, "next" to "/security/account-probe", from = "/step-up")
        assertEquals(HttpStatusCode.UnprocessableEntity, bad.status)
        val ok = b.post("/step-up", "totp" to "123456", "next" to "/security/admin-probe", from = "/step-up")
        assertEquals("/security/admin-probe", ok.headers[HttpHeaders.Location])
        assertEquals("admin ok", b.get("/security/admin-probe").bodyAsText())
        assertEquals("account ok", b.get("/security/account-probe").bodyAsText())
    }

    @Test fun `next outside the allowed pages is replaced by the home page`() = accountApp(probes) {
        createAccount("ann@example.org")
        val b = signedIn()
        val r = b.post("/step-up", "password" to GOOD_PASSWORD, "next" to "https://evil.example/", from = "/step-up")
        assertEquals("/", r.headers[HttpHeaders.Location])
    }

    @Test fun `a step-up that leads on to the dash host answers with a link page, not a redirect`() = accountApp(probes) {
        createAccount("ann@example.org")
        val b = signedIn()
        val next = "/link/return?to=%2Fservers%2F1"
        val r = b.post("/step-up", "password" to GOOD_PASSWORD, "next" to next, from = "/step-up")
        assertEquals(next, r.interstitialUrl())
        assertTrue("Continue to Dashboard" in r.bodyAsText())
    }
}
