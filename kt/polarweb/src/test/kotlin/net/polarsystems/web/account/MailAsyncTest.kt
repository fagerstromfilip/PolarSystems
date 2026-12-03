package net.polarsystems.web.account

import io.ktor.http.HttpStatusCode
import net.polarsystems.web.mail.Mail
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.RecordingMailer
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A mail server that takes its time. */
private class SlowMailer(private val ms: Long) : RecordingMailer() {
    override fun send(msg: Mail) {
        Thread.sleep(ms)
        super.send(msg)
    }
}

class MailAsyncTest {
    @Test fun `a slow mail server does not slow the response, for a new or an existing address`() = accountApp(mailer = SlowMailer(3_000)) {
        createAccount("old@example.org")
        val b = browser(waitForMail = false)
        b.get("/signup") // warm up
        for (email in listOf("new@example.org", "old@example.org")) {
            val started = System.nanoTime()
            val r = b.post("/signup", "display_name" to "Ann", "email" to email, "terms" to "1", from = "/signup")
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue(r.status == HttpStatusCode.OK || r.status == HttpStatusCode.UnprocessableEntity, "$email: ${r.status}")
            assertTrue(ms < 2_000, "$email took $ms ms with a 3 s mail server")
        }
        awaitMails()
        assertEquals(listOf(MailKind.VERIFY, MailKind.SIGNUP_EXISTING), kinds()) // the mails still went out
    }
}
