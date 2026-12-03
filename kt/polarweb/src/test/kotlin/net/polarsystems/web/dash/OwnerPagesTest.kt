package net.polarsystems.web.dash

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.account.location
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OwnerPagesTest {
    private suspend fun AccountEnv.owner(email: String = "boss@example.test"): DashUserFixture =
        dashPerson(email, discordId = null).also { deps.accounts.setOwner(it.accountId) }

    private fun AccountEnv.addTotp(id: ByteArray) {
        val sealed = deps.secretBox.seal(ByteArray(20) { 3 }, id)
        deps.factors.putPending(id, sealed, now)
        deps.factors.confirmPending(id, sealed, 1, now)
    }

    private fun AccountEnv.grants(id: ByteArray): List<String?> = deps.db.read { c ->
        c.prepareStatement("SELECT game FROM role_grants WHERE account_id = ?").use { st ->
            st.setBytes(1, id)
            st.executeQuery().use { rs -> buildList<String?> { while (rs.next()) add(rs.getString(1)) } }
        }
    }

    @Test fun `a signed-in person who is no owner gets 404, not 403, on every owner route`() = accountApp {
        val p = owner()
        val token = p.dash.csrf("/owner/accounts")
        deps.accounts.clearOwner(p.accountId)
        for (path in listOf("/owner/accounts", "/owner/audit", "/owner/nothing")) assertEquals(HttpStatusCode.NotFound, p.dash.get(path).status, path)
        for (path in listOf("/owner/audit/verify", "/owner/roles/grant", "/owner/roles/revoke")) {
            assertEquals(HttpStatusCode.NotFound, p.dash.postWith(path, token, listOf("email" to "boss@example.test")).status, path)
        }
        assertEquals(p.dash.get("/owner/accounts").bodyAsText(), p.dash.get("/owner/nothing").bodyAsText(), "looks like any missing page")
    }

    @Test fun `an owner without a second factor gets 404 too`() = accountApp {
        val p = dashPerson("boss@example.test", strong = false, discordId = null)
        deps.accounts.setOwner(p.accountId)
        assertEquals(HttpStatusCode.NotFound, p.dash.get("/owner/accounts").status)
    }

    @Test fun `without a session the owner pages are a 404 too`() = accountApp {
        assertEquals(HttpStatusCode.NotFound, browser().on(DASH_HOST).get("/owner/accounts").status)
        assertEquals(HttpStatusCode.NotFound, browser().on(DASH_HOST).get("/owner/audit").status)
    }

    @Test fun `the step-up return route works without bot or manager`() = accountApp {
        val r = browser().get("/link/return?to=%2Fowner%2Faccounts")
        assertEquals("/handoff?next=%2Fowner%2Faccounts", r.location())
    }

    @Test fun `the account list shows factor kinds and roles, never a value, and has no search box`() = accountApp {
        val p = owner()
        val bob = createAccount("bob@example.org")
        addTotp(bob)
        deps.factors.addPasskey(ByteArray(16) { 5 }, bob, ByteArray(8) { 1 }, byteArrayOf(1), 0, ByteArray(16), "Secret key name", now)
        net.polarsystems.web.db.Roles(deps.db).grantGameAdmin(bob, "mc1", now, requireFactor = false)
        createAccount("carl@example.org", verified = false)
        val page = p.dash.get("/owner/accounts").bodyAsText()
        assertContains(page, "bob@example.org")
        assertContains(page, "passkey, authenticator app")
        assertContains(page, "game admin (mc1)")
        assertContains(page, "owner")
        assertContains(page, "carl@example.org")
        assertFalse(page.contains("Secret key name"))
        assertFalse(page.contains("argon2"))
        assertFalse(page.contains("type=\"search\""))
        assertFalse(Regex("<input[^>]*type=\"?(text|search)\"?[^>]*name=\"q\"").containsMatchIn(page))
    }

    @Test fun `the account list is paged`() = accountApp {
        val p = owner()
        repeat(55) { createAccount("user$it@example.org") }
        val first = p.dash.get("/owner/accounts").bodyAsText()
        val more = Regex("""/owner/accounts\?before=(\d+)""").find(first)!!
        assertEquals(50, Regex("@example.org").findAll(first).count(), "50 rows")
        val second = p.dash.get("/owner/accounts?before=${more.groupValues[1]}").bodyAsText()
        assertContains(second, "boss@example.test")
        assertFalse(second.contains("/owner/accounts?before="), "last page")
    }

    @Test fun `granting to a password-only account shows the error and grants nothing`() = accountApp {
        val p = owner()
        val bob = createAccount("bob@example.org")
        val r = p.dash.post("/owner/roles/grant", "email" to "bob@example.org", "game" to "mc1", from = "/owner/accounts")
        assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
        assertContains(r.bodyAsText(), "needs a passkey or authenticator app")
        assertTrue(grants(bob).isEmpty())
        assertTrue(deps.audit.forAccount(bob, 10).any { it.action == "ROLE_GRANT" && it.result == "DENIED" })
    }

    @Test fun `grant and revoke work for an account with an authenticator app and are audited`() = accountApp {
        val p = owner()
        val bob = createAccount("bob@example.org")
        addTotp(bob)
        val g = p.dash.post("/owner/roles/grant", "email" to "Bob@Example.org", "game" to "mc1", from = "/owner/accounts")
        assertEquals(HttpStatusCode.SeeOther, g.status)
        assertEquals("/owner/accounts?done=grant", g.location())
        assertEquals(listOf<String?>("mc1"), grants(bob))
        assertContains(p.dash.get("/owner/accounts?done=grant").bodyAsText(), "The role was given")
        assertEquals(HttpStatusCode.UnprocessableEntity, p.dash.post("/owner/roles/grant", "email" to "bob@example.org", "game" to "mc1", from = "/owner/accounts").status)
        assertEquals(HttpStatusCode.SeeOther, p.dash.post("/owner/roles/grant", "email" to "bob@example.org", "game" to "", from = "/owner/accounts").status)
        assertEquals(2, grants(bob).size)
        assertEquals(HttpStatusCode.SeeOther, p.dash.post("/owner/roles/revoke", "email" to "bob@example.org", "game" to "mc1", from = "/owner/accounts").status)
        assertEquals(listOf<String?>(null), grants(bob))
        assertEquals(HttpStatusCode.UnprocessableEntity, p.dash.post("/owner/roles/revoke", "email" to "bob@example.org", "game" to "mc1", from = "/owner/accounts").status)
        val rows = deps.audit.forAccount(bob, 10).filter { it.action.startsWith("ROLE_") }
        assertEquals(listOf("ROLE_REVOKE", "ROLE_GRANT", "ROLE_GRANT"), rows.map { it.action })
        assertTrue(rows.all { it.result == "OK" })
    }

    @Test fun `bad input is refused with a message`() = accountApp {
        val p = owner()
        val bob = createAccount("bob@example.org")
        addTotp(bob)
        assertContains(p.dash.post("/owner/roles/grant", "email" to "nobody@example.org", "game" to "", from = "/owner/accounts").bodyAsText(), "There is no such account")
        assertContains(p.dash.post("/owner/roles/grant", "email" to "bob@example.org", "game" to "../x", from = "/owner/accounts").bodyAsText(), "not a valid game ID")
        assertContains(p.dash.post("/owner/roles/grant", "email" to "bob@example.org", "game" to "MC1", from = "/owner/accounts").bodyAsText(), "not a valid game ID")
        assertTrue(grants(bob).isEmpty())
    }

    @Test fun `a POST without a fresh strong step-up goes to the step-up page and changes nothing`() = accountApp {
        val p = owner()
        val bob = createAccount("bob@example.org")
        addTotp(bob)
        now += 11 * 60_000
        val r = p.dash.post("/owner/roles/grant", "email" to "bob@example.org", "game" to "", from = "/owner/accounts")
        assertTrue(r.interstitialUrl().startsWith("https://account.example/step-up?kind=admin&next="))
        assertTrue(grants(bob).isEmpty())
        val v = p.dash.post("/owner/audit/verify", from = "/owner/audit")
        assertTrue(v.interstitialUrl().startsWith("https://account.example/step-up?kind=admin"))
    }

    @Test fun `the verify button says ok, then names the first bad entry after a raw edit`() = accountApp {
        val p = owner()
        deps.audit.record(null, AuditAction.SIGNIN, "x", AuditResult.OK, "ip", "dev")
        deps.audit.record(null, AuditAction.SIGNIN, "y", AuditResult.OK, "ip", "dev")
        assertContains(p.dash.get("/owner/audit").bodyAsText(), "Verify chain")
        assertContains(p.dash.post("/owner/audit/verify", from = "/owner/audit").bodyAsText(), "The audit chain is intact")
        val seq = deps.audit.all(1).single().seq - 1
        deps.db.tx { c -> c.createStatement().executeUpdate("UPDATE audit SET action = 'SIGNOUT' WHERE seq = $seq") }
        assertContains(p.dash.post("/owner/audit/verify", from = "/owner/audit").bodyAsText(), "broken at entry $seq")
    }

    @Test fun `the audit log is paged by before`() = accountApp {
        val p = owner()
        repeat(60) { deps.audit.record(null, AuditAction.SIGNIN, "row-$it", AuditResult.OK, "ip", "dev") }
        val first = p.dash.get("/owner/audit").bodyAsText()
        assertContains(first, "row-59")
        assertFalse(first.contains(">row-5<"))
        val before = Regex("""/owner/audit\?before=(\d+)""").find(first)!!.groupValues[1]
        val second = p.dash.get("/owner/audit?before=$before").bodyAsText()
        assertFalse(second.contains("row-59"))
        assertContains(second, "row-0")
        assertEquals(HttpStatusCode.OK, p.dash.get("/owner/audit?before=abc").status)
    }
}
