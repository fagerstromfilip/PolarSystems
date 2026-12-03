package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.web.db.Roles
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.manager.FakeManager
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.accountApp
import net.polarsystems.web.auth.CodePurpose
import kotlinx.coroutines.async
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeleteAccountTest {
    private val mc = "069a79f4-44e9-4726-a5be-fca90e38aaf5"
    private val mc2 = "11111111-2222-4333-8444-555555555555"

    private suspend fun AccountEnv.person(email: String = "ann@example.org", discord: Long? = null): Pair<ByteArray, Browser> {
        val id = createAccount(email)
        discord?.let { deps.discordLinks.link(id, it, now) }
        val b = browser()
        b.signIn(email)
        b.stepUp("/data/delete", "password", GOOD_PASSWORD)
        return id to b
    }

    private suspend fun Browser.delete(email: String, unlink: Boolean = false) =
        post(*listOfNotNull("email" to email, ("unlink" to "1").takeIf { unlink }).toTypedArray(), path = "/data/delete")

    private suspend fun Browser.post(vararg fields: Pair<String, String>, path: String) = post(path, *fields, from = path)

    private fun AccountEnv.count(table: String): Long = deps.db.read { c ->
        c.createStatement().use { s -> s.executeQuery("SELECT count(*) FROM $table").use { it.next(); it.getLong(1) } }
    }

    @Test fun `the delete page needs a fresh step-up and a typed email`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val r = b.get("/data/delete")
        assertTrue(r.location()!!.startsWith("/step-up?next="), r.location())
        b.stepUp("/data/delete", "password", GOOD_PASSWORD)
        assertEquals(HttpStatusCode.OK, b.get("/data/delete").status)
        val bad = b.delete("someone-else@example.org")
        assertEquals(HttpStatusCode.UnprocessableEntity, bad.status)
        assertContains(bad.bodyAsText(), "not the email address of this account")
        assertNotNull(deps.accounts.findByEmail("ann@example.org"))
    }

    @Test fun `deleting removes every row of the account, keeps the audit chain valid and mails the old address`() = accountApp {
        val (id, b) = person(discord = 77)
        val other = createAccount("bob@example.org")
        for (who in listOf(id, other)) {
            deps.factors.addPasskey(ByteArray(16) { (who[0] + 9).toByte() }, who, ByteArray(8) { (who[0] + 1).toByte() }, byteArrayOf(1), 0, ByteArray(16), "key", now)
            deps.emailCodes.issue(who, CodePurpose.RESET)
            Roles(deps.db).grantGameAdmin(who, "mc1", now, requireFactor = false)
        }
        deps.audit.record(other, net.polarsystems.web.audit.AuditAction.SIGNIN, null, net.polarsystems.web.audit.AuditResult.OK, "x", "y")
        mailerClear()
        strongStepUp(b) // the account has a passkey now: the password step-up from before no longer counts

        val r = b.delete("ANN@example.org")
        assertEquals(HttpStatusCode.OK, r.status)
        assertContains(r.bodyAsText(), "Your account was deleted")
        assertFalse(b.has("__Host-ps_account"), "the cookie is cleared")

        assertNull(deps.accounts.findById(id))
        for (t in listOf("passkeys", "recovery_codes", "email_codes", "discord_links", "role_grants")) {
            val mine = deps.db.read { c ->
                c.prepareStatement("SELECT count(*) FROM $t WHERE account_id = ?").use { st ->
                    st.setBytes(1, id)
                    st.executeQuery().use { it.next(); it.getLong(1) }
                }
            }
            assertEquals(0L, mine, t)
        }
        assertEquals(0L, count("signins"), "bob never signed in, ann's sign-ins are gone")
        assertEquals(0L, count("sessions"))
        assertNotNull(deps.accounts.findById(other))
        assertEquals(1L, count("passkeys"))
        assertEquals(1L, count("role_grants"))

        // The audit rows stay with a pseudonymous reference, and the chain still verifies.
        val refs = deps.db.read { c -> c.createStatement().use { s -> s.executeQuery("SELECT account_ref, action FROM audit").use { rs -> generateSequence { if (rs.next()) rs.getBytes(1) to rs.getString(2) else null }.toList() } } }
        assertTrue(refs.none { (ref, _) -> ref != null && ref.contentEquals(id) })
        assertTrue(refs.any { (ref, action) -> action == "ACCOUNT_DELETE" && ref != null && ref.contentEquals(deps.audit.pseudonym(id)) })
        assertTrue(deps.audit.verify().ok)

        assertEquals(listOf(MailKind.ACCOUNT_DELETED), kinds())
        assertEquals("ann@example.org", mailer.sent.single().to)
        assertEquals(HttpStatusCode.Found, b.get("/security").status)
        assertEquals("/signin", b.get("/security").location())
    }

    private fun AccountEnv.mailerClear() = mailer.sent.clear()

    @Test fun `an owner cannot delete the account on the web`() = accountApp {
        val (id, b) = person()
        deps.accounts.setOwner(id)
        val r = b.delete("ann@example.org")
        assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
        assertContains(r.bodyAsText(), "Owner accounts cannot be deleted here")
        assertNotNull(deps.accounts.findById(id))
        assertTrue(deps.audit.forAccount(id, 10).any { it.action == "ACCOUNT_DELETE" && it.result == "DENIED" })
    }

    @Test fun `the box is ticked by default and linkRemove runs once per game account`() = FakeManager().use { fake ->
        fake.link(77, LinkPlatform.MINECRAFT, mc)
        fake.link(77, LinkPlatform.STORMWORKS, "76561198000000001")
        fake.link(88, LinkPlatform.MINECRAFT, mc2)
        accountApp(manager = fake) {
            val (id, b) = person(discord = 77)
            val form = b.get("/data/delete").bodyAsText()
            assertContains(form, "Also unlink my game accounts")
            assertTrue(Regex("""<input[^>]*name="unlink"[^>]*checked""").containsMatchIn(form) || Regex("""<input[^>]*checked[^>]*name="unlink"""").containsMatchIn(form), form)

            val r = b.delete("ann@example.org", unlink = true)
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals(2, fake.removals.size)
            assertEquals(setOf(mc, "76561198000000001"), fake.removals.map { it.third }.toSet())
            assertTrue(fake.removals.all { it.first == 77L })
            assertEquals(1, fake.links[88L]!!.size, "someone else's links are untouched")
            assertNull(deps.accounts.findById(id))
        }
    }

    @Test fun `a refused unlink aborts the deletion, and unticking the box deletes anyway and keeps the links`() = FakeManager().use { fake ->
        fake.link(77, LinkPlatform.MINECRAFT, mc)
        fake.link(77, LinkPlatform.STORMWORKS, "76561198000000001")
        fake.sanctioned += "76561198000000001"
        accountApp(manager = fake) {
            val (id, b) = person(discord = 77)
            val refused = b.delete("ann@example.org", unlink = true)
            assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
            assertContains(refused.bodyAsText(), "A moderation action is active on one of your game accounts")
            assertContains(refused.bodyAsText(), "Untick")
            assertNotNull(deps.accounts.findById(id))
            assertFalse(MailKind.ACCOUNT_DELETED in kinds())
            assertTrue(deps.audit.forAccount(id, 10).any { it.action == "ACCOUNT_DELETE" && it.result == "FAILED" && it.target.startsWith("unlink:") })

            fake.removals.clear()
            val kept = b.delete("ann@example.org", unlink = false)
            assertEquals(HttpStatusCode.OK, kept.status)
            assertTrue(fake.removals.isEmpty(), "no link was touched")
            assertNull(deps.accounts.findById(id))
            assertTrue(fake.links[77L]!!.isNotEmpty())
        }
    }

    @Test fun `an unreachable manager also aborts a deletion that wants to unlink`() = FakeManager().use { fake ->
        fake.silent = true
        accountApp(manager = fake, controlTimeoutMs = 500) {
            val (id, b) = person(discord = 77)
            val r = b.delete("ann@example.org", unlink = true)
            assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
            assertContains(r.bodyAsText(), "You can try again")
            assertNotNull(deps.accounts.findById(id))
        }
    }

    @Test fun `a double submit deletes once, mails once and leaves no raw account id in the audit log`() = accountApp {
        val (id, b) = person()
        val token = b.csrf("/data/delete")
        mailer.sent.clear()
        val results = kotlinx.coroutines.coroutineScope { val scope = this
            (1..2).map { scope.async { b.postWith("/data/delete", token, listOf("email" to "ann@example.org")).status } }.map { it.await() }
        }
        assertTrue(results.all { it == HttpStatusCode.OK || it == HttpStatusCode.Found }, results.toString())
        assertEquals(1, mailer.sent.count { it.to == "ann@example.org" && MailKind.ACCOUNT_DELETED in kinds() })
        val raw = deps.db.read { c -> c.prepareStatement("SELECT count(*) FROM audit WHERE account_ref = ?").use { st -> st.setBytes(1, id); st.executeQuery().use { it.next(); it.getLong(1) } } }
        assertEquals(0L, raw)
        assertEquals(1, deps.audit.all(100).count { it.action == "ACCOUNT_DELETE" && it.result == "OK" })
        assertTrue(deps.audit.verify().ok)
    }
}
