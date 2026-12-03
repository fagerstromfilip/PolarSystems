package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecoveryPagesTest {
    @Test fun `the page shows a count and never a code, and regenerating shows the new set once`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val (secret, done) = enableTotp(b)
        val first = RECOVERY_IN_PAGE.findAll(done).map { it.value }.toList()
        assertEquals(10, first.size)

        val page = b.get("/security/recovery").bodyAsText()
        assertTrue("Recovery codes left: 10" in page.replace("⁨", "").replace("⁩", ""), page)
        assertTrue(RECOVERY_IN_PAGE.findAll(page).none())

        // Regenerating needs a fresh step-up.
        now += 11 * 60_000
        assertTrue(b.post("/security/recovery/regenerate", from = "/security/recovery").location()!!.startsWith("/step-up"))
        b.stepUp("/security/recovery/regenerate", "totp", codeFor(secret))
        val r = b.post("/security/recovery/regenerate", from = "/security/recovery")
        assertEquals(HttpStatusCode.OK, r.status)
        val text = r.bodyAsText()
        assertTrue("Your old codes stopped working just now. These are shown only once." in text)
        val fresh = RECOVERY_IN_PAGE.findAll(text).map { it.value }.toList()
        assertEquals(10, fresh.size)
        assertTrue(first.none { it in fresh })
        assertTrue(first.none { deps.recovery.consume(id, it) })
        assertTrue(deps.audit.all(20).any { it.action == "RECOVERY_REGENERATE" })
        assertTrue(MailKind.RECOVERY_REGENERATED in kinds())

        val again = b.get("/security/recovery").bodyAsText()
        assertTrue(fresh.none { it in again })
    }

    @Test fun `a recovery code signs in once, mails and is audited`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val (_, done) = enableTotp(b)
        val code = RECOVERY_IN_PAGE.find(done)!!.value
        val s1 = browser()
        s1.signIn("ann@example.org")
        assertEquals("/", s1.post("/signin/second-step", "recovery" to code.lowercase(), from = "/signin/second-step").location())
        assertTrue(MailKind.RECOVERY_USED in kinds())
        assertTrue(deps.audit.all(30).any { it.action == "RECOVERY_USED" })
        val s2 = browser()
        s2.signIn("ann@example.org")
        assertEquals(HttpStatusCode.UnprocessableEntity, s2.post("/signin/second-step", "recovery" to code, from = "/signin/second-step").status)
    }

    @Test fun `an account without a second factor cannot make recovery codes`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        assertFalse("name=\"_csrf\"" in b.get("/security/recovery").bodyAsText(), "no generate button without a factor")
        b.stepUp("/security/recovery/regenerate", "password", "Vx8#kQ2!mZr7@bTn4")
        assertEquals(HttpStatusCode.Conflict, b.post("/security/recovery/regenerate", from = "/security/totp/setup").status)
        assertEquals(0, deps.recovery.remaining(id))
    }
}
