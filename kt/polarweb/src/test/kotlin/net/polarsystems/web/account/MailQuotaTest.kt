package net.polarsystems.web.account

import net.polarsystems.web.mail.Mail
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.RecordingMailer
import net.polarsystems.web.support.SecretCanary
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A mail server that is down for the first [failures] mails. */
private class DownMailer(private var failures: Int) : RecordingMailer() {
    override fun send(msg: Mail) {
        if (failures-- > 0) throw java.io.IOException("connection refused")
        super.send(msg)
    }
}

class MailQuotaTest {
    private suspend fun net.polarsystems.web.support.Browser.signup(email: String) =
        post("/signup", "display_name" to "Ann", "email" to email, "terms" to "1", from = "/signup")

    private val clients = listOf("203.0.113.5", "203.0.113.6", "203.0.113.7", "203.0.113.8")

    @Test fun `mails that failed to send do not use up the quota`() = accountApp(mailer = DownMailer(12)) {
        // 12 failing sends over 3 clients: more than the 10 an hour for one address, were they counted.
        for (ip in clients.take(3)) browser(ip).let { b -> repeat(4) { b.signup("ann@example.org") } }
        assertTrue(mailer.sent.isEmpty())
        browser(clients[3]).signup("ann@example.org")
        assertEquals(listOf(MailKind.VERIFY), kinds()) // the server is back: this one goes out
    }

    @Test fun `a mail skipped by the quota is logged without the address, and the page stays the same`() {
        val log = SecretCanary.capture {
            accountApp {
                val statuses = clients.take(3).flatMap { ip -> browser(ip).let { b -> (0 until 4).map { b.signup("ann@example.org").status } } }
                assertEquals(1, statuses.toSet().size)
                assertEquals(10, mailer.sent.size) // 10 an hour for one address; the last 2 of 12 were skipped
                now += 6 * 60_000L // one token comes back
                browser(clients[3]).signup("ann@example.org")
                assertEquals(11, mailer.sent.size)
            }
        }
        assertTrue("event=mail-skipped result=rate-limit" in log, log)
        assertFalse("ann@example.org" in log)
    }

    @Test fun `one client cannot use up the address's quota for everyone else`() = accountApp {
        val attacker = browser("203.0.113.5")
        repeat(8) { attacker.signup("ann@example.org") }
        val owner = browser("198.51.100.9")
        owner.signup("ann@example.org")
        assertEquals(6, mailer.sent.size) // 5 for the attacker's client, the owner's own client still gets its mail
    }

    @Test fun `a repeat sign-up for an unverified address sends a fresh code`() = accountApp {
        val b = browser()
        b.signup("ann@example.org")
        b.signup("ann@example.org")
        assertEquals(listOf(MailKind.VERIFY, MailKind.VERIFY), kinds())
        assertNotEquals(codeOf(mailer.sent[0]), codeOf(mailer.sent[1]))
    }

    @Test fun `with a real SMTP mailer, sends refused by a down server are refunded and the mail goes once it is up`() {
        val port = java.net.ServerSocket(0).use { it.localPort } // nothing listens on it yet
        val cfg = net.polarsystems.web.config.MailConfig(
            smtpHost = "127.0.0.1", smtpPort = port, fromNoreply = "noreply@example.test",
            fromSecurity = "security@example.test", accountBaseUrl = "https://account.example.test",
        )
        val real = net.polarsystems.web.mail.SmtpMailer(cfg)
        val viaSmtp = object : RecordingMailer() { override fun send(msg: Mail) = real.send(msg) }
        accountApp(mailer = viaSmtp) {
            // 12 refused sends over 3 clients: more than the 10 an hour for one address, were they counted.
            for (ip in clients.take(3)) browser(ip).let { b -> repeat(4) { b.signup("ann@example.org") } }
            net.polarsystems.web.mail.FakeSmtp(port).use { smtp ->
                assertEquals(200, browser(clients[3]).signup("ann@example.org").status.value)
                var waited = 0
                while (smtp.data.isEmpty() && waited++ < 100) Thread.sleep(50)
                assertEquals(1, smtp.data.size, "the quota was given back, so this mail is sent")
            }
        }
    }
}
