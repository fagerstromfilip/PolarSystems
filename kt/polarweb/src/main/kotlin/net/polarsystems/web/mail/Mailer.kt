package net.polarsystems.web.mail

import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import net.polarsystems.web.WebLog
import net.polarsystems.web.config.MailConfig
import java.util.Properties

/** One email: a plain-text part and a simple HTML part. */
class Mail(val from: String, val to: String, val subject: String, val text: String, val html: String) {
    override fun toString() = "Mail(redacted)"
}

interface Mailer {
    fun send(msg: Mail)
}

/**
 * Sends through the SMTP server in [MailConfig] (loopback, no authentication, no STARTTLS requirement) with 10 s
 * timeouts. A failure is logged as `mail-failed` without address or body and then rethrown to the caller, which runs
 * in the background (the page answers the same whether or not the address exists) and refunds the send quota.
 */
class SmtpMailer(cfg: MailConfig) : Mailer {
    private val session: Session = Session.getInstance(
        Properties().apply {
            put("mail.smtp.host", cfg.smtpHost)
            put("mail.smtp.port", cfg.smtpPort.toString())
            put("mail.smtp.connectiontimeout", "10000")
            put("mail.smtp.timeout", "10000")
            put("mail.smtp.writetimeout", "10000")
            put("mail.smtp.localhost", "localhost")
            put("mail.smtp.starttls.enable", "false")
            put("mail.smtp.auth", "false")
        },
    )

    override fun send(msg: Mail) {
        try {
            val m = MimeMessage(session)
            m.setFrom(InternetAddress(msg.from, true))
            m.setRecipient(Message.RecipientType.TO, InternetAddress(msg.to, true))
            m.setSubject(msg.subject, "UTF-8")
            val alt = MimeMultipart("alternative")
            alt.addBodyPart(MimeBodyPart().apply { setText(msg.text, "UTF-8", "plain") })
            alt.addBodyPart(MimeBodyPart().apply { setText(msg.html, "UTF-8", "html") })
            m.setContent(alt)
            Transport.send(m)
        } catch (e: Exception) {
            WebLog.error("mail-failed")
            throw e // Deps.sendMail catches it in the background and gives the send quota back; nothing else is logged
        }
    }
}
