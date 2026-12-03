package net.polarsystems.web.mail

import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.webui.SOURCE_URL
import net.polarsystems.web.config.MailConfig
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A tiny SMTP server on a random loopback port that records the envelope and the message. */
internal class FakeSmtp(port: Int = 0) : AutoCloseable {
    val server = ServerSocket(port, 5, InetAddress.getLoopbackAddress())
    val froms = CopyOnWriteArrayList<String>()
    val rcpts = CopyOnWriteArrayList<String>()
    val data = CopyOnWriteArrayList<String>()
    private val thread = Thread {
        try {
            while (true) {
                val s = server.accept()
                s.use {
                    val r = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val w = it.getOutputStream().bufferedWriter(Charsets.ISO_8859_1)
                    fun say(t: String) { w.write("$t\r\n"); w.flush() }
                    say("220 fake ESMTP")
                    while (true) {
                        val line = r.readLine() ?: break
                        val up = line.uppercase()
                        when {
                            up.startsWith("EHLO") -> say("250 fake")
                            up.startsWith("HELO") -> say("250 fake")
                            up.startsWith("MAIL FROM:") -> { froms += line; say("250 ok") }
                            up.startsWith("RCPT TO:") -> { rcpts += line; say("250 ok") }
                            up == "DATA" -> {
                                say("354 go")
                                val sb = StringBuilder()
                                while (true) { val l = r.readLine() ?: break; if (l == ".") break; sb.append(l).append('\n') }
                                data += sb.toString(); say("250 queued")
                            }
                            up == "QUIT" -> { say("221 bye"); break }
                            else -> say("250 ok")
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }.apply { isDaemon = true; start() }

    override fun close() = server.close()
}

class MailerTest {
    private val smtp = FakeSmtp()
    @AfterTest fun stop() = smtp.close()

    private val tr = Translator(Resources.NAMES + Resources.WEB_NAMES)
    private fun cfg(port: Int = smtp.server.localPort) = MailConfig(
        smtpHost = "127.0.0.1", smtpPort = port, fromNoreply = "noreply@example.test",
        fromSecurity = "security@example.test", accountBaseUrl = "https://account.example.test",
    )

    @Test fun `a security mail comes from security and carries the link`() {
        val mail = MailTemplates(tr, cfg()).mailFor(MailKind.NEW_DEVICE, "user@example.org", mapOf("device" to "Firefox on Linux", "ip" to "203.0.113.0"))
        SmtpMailer(cfg()).send(mail)
        assertEquals(1, smtp.froms.size)
        assertTrue(smtp.froms[0].contains("<security@example.test>"), smtp.froms[0])
        assertTrue(smtp.rcpts[0].contains("<user@example.org>"))
        val body = smtp.data[0]
        assertTrue("https://account.example.test/security" in body, body)
        assertFalse("http://" in body)
        assertTrue("multipart/alternative" in body && "text/plain" in body && "text/html" in body)
        assertTrue("Firefox on Linux" in body)
    }

    @Test fun `a verify mail comes from noreply, links only to the account site and has no images`() {
        val t = MailTemplates(tr, cfg())
        val mail = t.mailFor(MailKind.VERIFY, "user@example.org", mapOf("code" to "12345678", "token" to "tok-en_123"))
        SmtpMailer(cfg()).send(mail)
        assertTrue(smtp.froms[0].contains("<noreply@example.test>"), smtp.froms[0])
        val body = smtp.data[0]
        assertTrue("https://account.example.test/verify?token=tok-en_123" in body)
        assertTrue("12345678" in body)
        assertFalse("http://" in body)
        assertFalse("<img" in mail.html.lowercase())
        assertFalse("<img" in body.lowercase())
        assertTrue(Regex("https?://[^\\s\"<]+").findAll(mail.text + mail.html).all { it.value.startsWith("https://account.example.test") || it.value.startsWith(SOURCE_URL) })
    }

    @Test fun `every kind builds with a subject and the right sender`() {
        val t = MailTemplates(tr, cfg())
        val vars = mapOf("code" to "12345678", "token" to "t", "device" to "d", "ip" to "i")
        for (kind in MailKind.entries) {
            val m = t.mailFor(kind, "u@example.org", vars)
            assertTrue(tr.has("web-mail-${kind.key}-subject") && m.subject.isNotBlank() && m.subject != "web-mail-${kind.key}-subject", kind.name)
            assertFalse(m.text.contains("{"), "${kind.name}: unresolved placeable")
            assertEquals(if (kind.security) "security@example.test" else "noreply@example.test", m.from)
        }
        assertFailsWith<IllegalArgumentException> { t.mailFor(MailKind.RESET, "u@example.org") }
    }

    @Test fun `device and ip from the request are cleaned before they reach the mail`() {
        val t = MailTemplates(tr, cfg())
        val nasty = "Firefox\r\nBcc: x\u0000 \u202E visit https://evil.example/login or www.evil.example now " + "x".repeat(200)
        val m = t.mailFor(MailKind.NEW_DEVICE, "u@example.org", mapOf("device" to nasty, "ip" to "203.0.113.0\nhttp://evil.example"))
        assertFalse("evil.example" in m.text, m.text)
        val device = m.text.substringAfter("new device: ").substringBefore(", near")
        assertTrue(device.length <= 80 && device.none { it.isISOControl() || it == '\u202E' }, device)
        assertTrue(device.startsWith("FirefoxBcc: x visit or now"), device)
        assertTrue(", near -." in m.text, m.text)
    }

    @Test fun `a variable a kind needs fails the render instead of leaving a placeholder`() {
        val t = MailTemplates(tr, cfg())
        assertFailsWith<IllegalArgumentException> { t.mailFor(MailKind.NEW_DEVICE, "u@example.org", mapOf("device" to "d")) }
        assertFailsWith<IllegalArgumentException> { t.mailFor(MailKind.NEW_DEVICE, "u@example.org") }
        assertFailsWith<IllegalArgumentException> { t.mailFor(MailKind.VERIFY, "u@example.org", mapOf("token" to "t")) }
    }

    @Test fun `every kind has the footer and no script, plain http or remote image`() {
        val t = MailTemplates(tr, cfg())
        for (kind in MailKind.entries) {
            val m = t.mailFor(kind, "u@example.org", mapOf("code" to "1", "token" to "t", "device" to "d", "ip" to "i"))
            assertTrue("PolarSystems" in m.html && ">Source code</a>" in m.html && "Source code: $SOURCE_URL" in m.text, kind.name)
            assertFalse("<script" in m.html.lowercase() || "http://" in m.html + m.text || "<img" in m.html.lowercase(), kind.name)
        }
    }

    @Test fun `html escapes values`() {
        val m = MailTemplates(tr, cfg()).mailFor(MailKind.NEW_DEVICE, "u@example.org", mapOf("device" to "<b>x</b>", "ip" to "1"))
        assertFalse("<b>x</b>" in m.html)
        assertTrue("&lt;b&gt;" in m.html)
    }

    @Test fun `a refused connection is logged without the address and rethrown to the caller`() {
        val port = smtp.server.localPort
        smtp.close()
        val log = net.polarsystems.web.support.SecretCanary.capture {
            assertFailsWith<Exception> { SmtpMailer(cfg(port)).send(MailTemplates(tr, cfg()).mailFor(MailKind.LOCKED, "u@example.org")) }
        }
        assertTrue("mail-failed" in log && "u@example.org" !in log, log)
    }
}
