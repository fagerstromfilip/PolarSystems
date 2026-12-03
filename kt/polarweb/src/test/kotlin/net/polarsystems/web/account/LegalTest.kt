package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.dash.FakeBot
import net.polarsystems.web.dash.dashPerson
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegalTest {
    @Test fun `sign-up without the box is refused and creates nothing, with it the version is stored`() = accountApp {
        val b = browser()
        val form = b.get("/signup").bodyAsText()
        assertTrue("name=\"terms\"" in form && "required" in form && "checked" !in form.substringAfter("name=\"terms\"").substringBefore(">"), form)
        assertTrue("https://polarsystems.net/privacy" in form && "https://polarsystems.net/terms" in form)

        val refused = b.post("/signup", "display_name" to "Ann", "email" to "ann@example.org", from = "/signup")
        assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
        assertTrue("Tick the box" in refused.bodyAsText())
        assertNull(deps.accounts.findByEmail("ann@example.org"))
        assertTrue(mailer.sent.isEmpty())

        b.post("/signup", "display_name" to "Ann", "email" to "ann@example.org", "terms" to "1", from = "/signup")
        assertEquals(TERMS_VERSION, deps.accounts.termsVersion(deps.accounts.findByEmail("ann@example.org")!!.id))
    }

    @Test fun `an older accepted version sends account pages to accept-terms and accepting returns to the page`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        assertEquals(HttpStatusCode.OK, b.get("/security").status)

        deps.accounts.acceptTerms(id, "2020-01-01", now)
        assertEquals("/accept-terms?next=%2Fsecurity", b.get("/security").location())
        assertEquals(HttpStatusCode.OK, b.get("/static/polar.css").status)
        val page = b.get("/accept-terms?next=/security")
        assertEquals(HttpStatusCode.OK, page.status)
        assertTrue("name=\"terms\"" in page.bodyAsText())

        assertEquals(HttpStatusCode.UnprocessableEntity, b.post("/accept-terms", "next" to "/security", from = "/accept-terms").status)
        assertEquals("2020-01-01", deps.accounts.termsVersion(id))
        val ok = b.post("/accept-terms", "terms" to "1", "next" to "https://evil.example/", from = "/accept-terms")
        assertEquals("/", ok.location())
        assertEquals(TERMS_VERSION, deps.accounts.termsVersion(id))
        assertEquals(HttpStatusCode.OK, b.get("/security").status)
    }

    @Test fun `an account with no acceptance row is asked too`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        deps.db.tx { c -> c.prepareStatement("DELETE FROM terms_acceptance").use { it.executeUpdate() } }
        assertNull(deps.accounts.termsVersion(id))
        assertNotNull(b.get("/").location())
    }

    @Test fun `the dash host sends the person to accept-terms on the account host`() = accountApp(botApi = FakeBot()) {
        val p = dashPerson("ann@example.org")
        assertEquals(HttpStatusCode.OK, p.dash.get("/").status)
        deps.accounts.acceptTerms(p.accountId, "2020-01-01", now)
        val to = p.dash.get("/").location()!!
        assertTrue(to.startsWith("https://") && to.endsWith("/accept-terms"), to)
    }
}
