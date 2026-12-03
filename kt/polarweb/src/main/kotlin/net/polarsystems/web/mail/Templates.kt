package net.polarsystems.web.mail

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.config.MailConfig
import net.polarsystems.webui.SOURCE_URL

enum class MailKind(val key: String, val security: Boolean) {
    VERIFY("verify", false),
    RESET("reset", true),
    EMAIL_CHANGE_NEW("email-change-new", false),
    EMAIL_CHANGE_OLD("email-change-old", true),
    NEW_DEVICE("new-device", true),
    PASSWORD_CHANGED("password-changed", true),
    FACTOR_CHANGED("factor-changed", true),
    RECOVERY_USED("recovery-used", true),
    RECOVERY_REGENERATED("recovery-regenerated", true),
    ACCOUNT_DELETED("account-deleted", true),
    LOCKED("locked", true),
    SIGNUP_EXISTING("signup-existing", false),
}

/**
 * Builds mails from the `web-mail.ftl` keys `web-mail-<kind>-subject` and `-body`. Variables: `code` and `token` for
 * VERIFY, RESET and EMAIL_CHANGE_NEW; `device` and `ip` for NEW_DEVICE. A variable a kind needs but did not get fails
 * the render. `device` and `ip` come from the request, so they are cleaned first (see [clean]). Every link starts with
 * `accountBaseUrl`; the only other URL is the source-code link in the footer. Security kinds come from `fromSecurity`, the
 * rest from `fromNoreply`.
 */
class MailTemplates(private val tr: Translator, private val cfg: MailConfig) {
    private val base = cfg.accountBaseUrl.trimEnd('/')

    fun mailFor(kind: MailKind, to: String, vars: Map<String, String> = emptyMap()): Mail {
        val link = when (kind) {
            MailKind.VERIFY -> "$base/verify?token=${need(vars, "token")}"
            MailKind.RESET -> "$base/reset?token=${need(vars, "token")}"
            MailKind.EMAIL_CHANGE_NEW -> "$base/email-change?token=${need(vars, "token")}"
            MailKind.SIGNUP_EXISTING -> "$base/signin"
            else -> "$base/security"
        }
        val args = HashMap<String, Any>()
        when (kind) {
            MailKind.VERIFY, MailKind.RESET, MailKind.EMAIL_CHANGE_NEW -> args["code"] = need(vars, "code")
            MailKind.NEW_DEVICE -> { args["device"] = clean(need(vars, "device")); args["ip"] = clean(need(vars, "ip")) }
            else -> Unit
        }
        args["link"] = link
        val subject = tr.t(Locale.EN, "web-mail-${kind.key}-subject")
        val why = tr.t(Locale.EN, "web-mail-${kind.key}-body", args) + "\n\n" + tr.t(Locale.EN, "web-mail-footer")
        val text = why + "\n\n" + tr.t(Locale.EN, "web-common-brand") + " - " + tr.t(Locale.EN, "web-common-footer-source") + ": " + SOURCE_URL
        return Mail(if (kind.security) cfg.fromSecurity else cfg.fromNoreply, to, subject, text, html(why, link))
    }

    private fun need(vars: Map<String, String>, key: String) = requireNotNull(vars[key]) { "missing mail variable $key" }

    /**
     * A value that came from the request: no control, format or line-separator characters (so no line breaks), at most 80
     * characters, and no word that looks like a link (`://` or `www.`), so a mail cannot carry an attacker's URL.
     */
    private fun clean(raw: String): String {
        val dropped = setOf(Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR).map { it.toInt() }
        val plain = raw.filter { c -> !Character.isISOControl(c) && Character.getType(c) !in dropped }
        val kept = plain.split(' ').filter { w -> w.isNotEmpty() && !w.contains("://") && !w.contains("www.", ignoreCase = true) }
        return kept.joinToString(" ").take(80).trim().ifEmpty { "-" }
    }

    /**
     * Paragraphs of escaped text, the link as a button-like anchor, a footer with the site name and the source link. Mail
     * clients load no stylesheet, so the Paper Classic colours and serif font are inline styles. No images, no remote content.
     */
    private fun html(text: String, link: String): String {
        val p = "margin:0 0 1em"
        val button = "display:inline-block;padding:.4em .8em;background:#1f4e79;color:#ffffff;border-radius:3px;text-decoration:none;word-break:break-all"
        val body = text.split("\n\n").joinToString("") { para -> "<p style=\"$p\">" + esc(para).replace("\n", "<br>") + "</p>" }
        val escLink = esc(link)
        val footer = "<p style=\"margin:1.5em 0 0;padding-top:1em;border-top:1px solid #e4e0d6;color:#6b6760;font-size:.9em\">" +
            esc(tr.t(Locale.EN, "web-common-brand")) + " &middot; <a href=\"$SOURCE_URL\" style=\"color:#1f4e79\">" +
            esc(tr.t(Locale.EN, "web-common-footer-source")) + "</a></p>"
        return "<!doctype html><html><body style=\"margin:0;padding:1em;background:#f7f5f0\">" +
            "<div style=\"max-width:36em;margin:0 auto;padding:1.5em;background:#ffffff;color:#22211f;font-family:Georgia,'Times New Roman',serif;font-size:16px;line-height:1.6\">" +
            body.replace(escLink, "<a href=\"$escLink\" style=\"$button\">$escLink</a>") + footer + "</div></body></html>"
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
