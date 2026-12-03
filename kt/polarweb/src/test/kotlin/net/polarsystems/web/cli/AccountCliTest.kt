package net.polarsystems.web.cli

import kotlinx.coroutines.runBlocking
import net.polarsystems.web.Deps
import net.polarsystems.web.account.location
import net.polarsystems.web.account.signIn
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.accountApp
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountCliTest {
    private class Run(val code: Int, val out: String, val err: String)

    private fun Deps.cli(vararg args: String): Run {
        val o = ByteArrayOutputStream(); val e = ByteArrayOutputStream()
        val code = runBlocking { runAccountCli(this@cli, args.toList(), PrintStream(o), PrintStream(e)) }
        return Run(code, o.toString(), e.toString())
    }

    private fun AccountEnv.addTotp(id: ByteArray) {
        val sealed = deps.secretBox.seal(ByteArray(20) { 3 }, id)
        deps.factors.putPending(id, sealed, now)
        deps.factors.confirmPending(id, sealed, 1, now)
    }

    @Test fun `role grant is refused for a password only account`() = accountApp {
        val id = createAccount("ann@example.org")
        val r = deps.cli("role", "grant", "ann@example.org", "game_admin")
        assertEquals(1, r.code)
        assertTrue("needs a passkey or authenticator app" in r.err)
        assertEquals("", r.out)
        assertTrue(deps.audit.all(10).any { it.action == "ROLE_GRANT" && it.result == "DENIED" })
        addTotp(id)
        assertEquals(0, deps.cli("role", "grant", "ann@example.org", "game_admin", "--game", "mc1").code)
        assertEquals("already granted", deps.cli("role", "grant", "ann@example.org", "game_admin", "--game=mc1").err.removePrefix("polarweb: ").trim())
        assertEquals(0, deps.cli("role", "revoke", "ann@example.org", "game_admin", "--game", "mc1").code)
        assertEquals(1, deps.cli("role", "revoke", "ann@example.org", "game_admin", "--game", "mc1").code)
        assertTrue(deps.audit.all(10).any { it.action == "ROLE_REVOKE" })
    }

    @Test fun `make-owner sets the owner flag and prints only done`() = accountApp {
        val id = createAccount("ann@example.org")
        val r = deps.cli("account", "make-owner", "Ann@Example.org")
        assertEquals(0, r.code)
        assertEquals("done", r.out.trim())
        val b = browser()
        b.signIn("ann@example.org")
        assertTrue(deps.sessions.list(id).isNotEmpty())
        assertTrue(deps.audit.all(10).any { it.action == "ROLE_GRANT" && it.target == "owner" })
        assertEquals(1, deps.cli("account", "make-owner", "nobody@example.org").code)
        assertEquals(2, deps.cli("account", "frobnicate", "ann@example.org").code)
    }

    @Test fun `recover ends all sign-ins, removes every factor and the password, and mails a reset link`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        addTotp(id)
        assertTrue(deps.sessions.list(id).isNotEmpty())
        mailer.sent.clear()
        val r = deps.cli("account", "recover", "ann@example.org")
        assertEquals(0, r.code)
        assertEquals("done", r.out.trim())
        assertEquals("", r.err)
        assertTrue(deps.sessions.list(id).isEmpty())
        assertNull(deps.factors.totp(id))
        assertEquals(0, deps.recovery.remaining(id))
        assertNull(deps.accounts.findById(id)!!.passwordHash)
        assertEquals(listOf(MailKind.RESET), kinds())
        assertEquals("ann@example.org", mailer.sent.single().to)
        assertEquals("/signin", b.get("/").location())
        assertTrue(deps.audit.all(10).any { it.action == "ACCOUNT_RECOVER" })
        assertFalse(deps.cli("account", "recover", "ann@example.org").out.contains("@"))
        // The mailed link then sets a new password.
        assertNotNull(tokenOf(mailer.sent.first()))
    }

    @Test fun `demote-owner takes the owner flag away and is audited`() = accountApp {
        val id = createAccount("ann@example.org")
        deps.cli("account", "make-owner", "ann@example.org")
        val r = deps.cli("account", "demote-owner", "ann@example.org")
        assertEquals(0, r.code)
        assertFalse(deps.db.read { c -> c.createStatement().use { s -> s.executeQuery("SELECT is_owner FROM accounts").use { it.next(); it.getInt(1) == 1 } } })
        assertTrue(deps.audit.forAccount(id, 10).any { it.action == "ROLE_REVOKE" && it.target == "owner" })
        val again = deps.cli("account", "demote-owner", "ann@example.org")
        assertEquals(1, again.code)
        assertTrue("not an owner" in again.err)
    }

    @Test fun `a game id the dash would never serve is refused`() = accountApp {
        val id = createAccount("ann@example.org")
        addTotp(id)
        val r = deps.cli("role", "grant", "ann@example.org", "game_admin", "--game", "MC1")
        assertEquals(1, r.code)
        assertTrue("not a valid game id" in r.err)
    }
}
