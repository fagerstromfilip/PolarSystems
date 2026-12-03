package net.polarsystems.web.account

import io.ktor.server.application.ApplicationCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import io.ktor.http.HttpHeaders
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.deviceLabel
import net.polarsystems.web.LogField
import net.polarsystems.web.WebLog
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.DEVICE_COOKIE
import net.polarsystems.web.limit.Buckets
import net.polarsystems.web.limit.Decision
import net.polarsystems.web.limit.Rule
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.http.displayIp
import net.polarsystems.web.http.rateKey
import net.polarsystems.web.http.resolveClientIp
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.mail.MailTemplates
import java.net.InetAddress
import java.text.Normalizer
import java.util.Locale

private const val MAX_EMAIL = 254
private const val MAX_RAW = 1_000
private const val MAX_NAME_CODEPOINTS = 64

/** Bidi controls, zero-width characters and the word joiner: invisible, so they could make two addresses look equal. */
private fun Char.invisible(): Boolean =
    this in '\u202A'..'\u202E' || this in '\u2066'..'\u2069' || this == '\u200E' || this == '\u200F' || this == '\u061C' ||
        this in '\u200B'..'\u200D' || this == '\uFEFF' || this == '\u2060'

private const val ADDRESS_SPECIALS = "<>(),;:\"\\[]"

private fun nfkc(raw: String) = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC).trim()

private fun validAddress(s: String): Boolean {
    if (s.isEmpty() || s.length > MAX_EMAIL) return false
    if (s.any { it.invisible() || Character.isISOControl(it) || Character.isWhitespace(it) || Character.isSpaceChar(it) || it in ADDRESS_SPECIALS }) return false
    val at = s.indexOf('@')
    return at > 0 && at == s.lastIndexOf('@') && at < s.length - 1
}

/**
 * The key an address is unique by (`email_norm`): trimmed, NFKC, lowercased. Null for an address over 254 characters,
 * without exactly one `@`, or with control, bidi, zero-width or whitespace characters. (The same mailbox cannot be
 * registered twice by changing the case of the local part.)
 */
fun normaliseEmail(raw: String): String? {
    if (raw.length > MAX_RAW) return null
    val s = nfkc(raw)
    return if (validAddress(s)) s.lowercase(Locale.ROOT) else null
}

/** What is shown and mailed to: NFKC with the domain lowercased, the local part's case kept. Call only after [normaliseEmail] accepted [raw]. */
fun displayEmail(raw: String): String {
    val s = nfkc(raw)
    val at = s.indexOf('@')
    return s.substring(0, at + 1) + s.substring(at + 1).lowercase(Locale.ROOT)
}

/** Strips bidi, zero-width and control characters, collapses whitespace; null unless 1 to 64 code points remain. */
fun cleanDisplayName(raw: String): String? {
    if (raw.length > MAX_RAW) return null
    val kept = raw.map { c ->
        when {
            c.invisible() -> null
            Character.isISOControl(c) -> if (Character.isWhitespace(c)) ' ' else null
            else -> c
        }
    }.filterNotNull().joinToString("")
    val name = kept.replace(Regex("\\s+"), " ").trim()
    val points = name.codePointCount(0, name.length)
    return if (points in 1..MAX_NAME_CODEPOINTS) name else null
}

/** The client address from the peer (via [Deps.peerAddress]) and the proxy's `X-Real-IP`, as [resolveClientIp] decides. */
internal fun Deps.ip(call: ApplicationCall): InetAddress = resolveClientIp(peerAddress(call), call.request.headers["X-Real-IP"])

internal fun Deps.rateIp(call: ApplicationCall): String = rateKey(ip(call))

internal fun Deps.shownIp(call: ApplicationCall): String = displayIp(ip(call))

/** Where mails are sent from: off the request path, and one failing send cannot stop the others. Lives as long as the process. */
private val mailScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Builds the mail and hands it to a background coroutine, then returns at once: how long the SMTP server takes (or
 * whether there is a mail at all) cannot show in the response time. A failure is only logged (and gives the [quota] back), so the page cannot differ.
 */
internal fun Deps.sendMail(kind: MailKind, to: String, vars: Map<String, String> = emptyMap(), quota: MailQuota? = null) {
    val mail = MailTemplates(tr, config.mail).mailFor(kind, to, vars)
    mailScope.launch {
        try {
            mailer.send(mail)
        } catch (_: Exception) {
            WebLog.error("mail-failed")
            quota?.refund() // a mail that did not go must not use up the address's budget
        }
    }
}

/** Waits until every mail handed to [sendMail] so far has been sent. For tests. */
internal suspend fun awaitMails() {
    while (true) {
        val running = mailScope.coroutineContext.job.children.filter { it.isActive }.toList()
        if (running.isEmpty()) return
        running.joinAll()
    }
}

internal const val BUSY_RETRY_SECS = 30L

internal fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

/** Takes a token from a bucket; the seconds to wait when it is empty, else null. */
internal fun Deps.limit(cls: ActionClass, key: String, rule: Rule): Long? =
    (buckets.take(cls, key, rule) as? Decision.Limited)?.retryAfterSecs

/** The send tokens one mail took from the buckets; [refund] gives them back when the send failed. */
internal class MailQuota(private val buckets: Buckets, private val taken: List<Pair<String, Rule>>) {
    fun refund() = taken.forEach { (key, rule) -> buckets.refund(ActionClass.EMAIL_SEND, key, rule) }
}

/**
 * Takes the send tokens for a mail to [email]: one bucket per (address, client), so a stranger cannot use up the
 * address's budget from elsewhere, a larger one per address, one for the whole service. Null when one is empty (nothing
 * stays taken; `event=mail-skipped` is logged, without the address) and the caller skips the mail with the page unchanged.
 */
internal fun Deps.takeMailQuota(info: CallInfo, email: String): MailQuota? {
    val taken = ArrayList<Pair<String, Rule>>()
    for ((key, rule) in listOf(
        "send:dest:$email:${info.rateIp}" to Rules.emailSendDestination,
        "send:dest:$email" to Rules.emailSendDestinationAll,
        "send:global" to Rules.emailGlobal,
    )) {
        if (limit(ActionClass.EMAIL_SEND, key, rule) != null) {
            MailQuota(buckets, taken).refund()
            WebLog.event("mail-skipped", LogField.RESULT to "rate-limit")
            return null
        }
        taken += key to rule
    }
    return MailQuota(buckets, taken)
}

/** What background work needs from a request, read while the request is still being served. */
internal class CallInfo(val rateIp: String, val shownIp: String, val deviceLabel: String, val deviceCookie: String?)

internal fun Deps.info(call: ApplicationCall) =
    CallInfo(rateIp(call), shownIp(call), deviceLabel(call.request.headers[HttpHeaders.UserAgent]), call.request.cookies[DEVICE_COOKIE])

internal fun Deps.auditWith(info: CallInfo, accountId: ByteArray?, action: AuditAction, result: AuditResult, target: String? = null) =
    audit.record(accountId, action, target, result, info.shownIp, info.deviceLabel)

internal fun Deps.auditCall(call: ApplicationCall, accountId: ByteArray?, action: AuditAction, result: AuditResult, target: String? = null) =
    auditWith(info(call), accountId, action, result, target)

/** Test seam: while set, background work waits for it, so a test can look at what the request path alone did. */
internal val backgroundGate = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.CompletableDeferred<Unit>?>(null)

/**
 * Runs [block] after the response: for the work only some branches of a request do (issuing a code, an audit entry, a
 * failure count), so how long the response takes cannot tell the branches apart. Failures are logged without detail.
 */
internal fun background(block: suspend () -> Unit) {
    mailScope.launch {
        backgroundGate.get()?.await()
        try {
            block()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            WebLog.error("background-failed")
        }
    }
}
