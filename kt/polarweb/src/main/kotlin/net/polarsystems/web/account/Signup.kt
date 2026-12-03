package net.polarsystems.web.account

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.Busy
import net.polarsystems.web.auth.CodePurpose
import net.polarsystems.web.db.AccountRow
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.auth.PolicyResult
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.mail.MailKind
import java.security.SecureRandom

private val rng = SecureRandom()

/** A fresh code and link for [account]; nothing is issued when the quota says no. */
private fun Deps.mailVerify(info: CallInfo, account: AccountRow, to: String) {
    val quota = takeMailQuota(info, account.emailNorm) ?: return
    val issued = emailCodes.issue(account.id, CodePurpose.VERIFY)
    sendMail(MailKind.VERIFY, to, mapOf("code" to issued.code8, "token" to issued.linkToken), quota)
}

internal fun Route.signupRoutes(deps: Deps) {
    val pages = Pages(deps.tr)

    get("/signup") { call.respondPage(deps.signupPage(csrfToken(call))) }

    post("/signup") {
        val form = formParams(call, setOf("display_name", "email", "terms"), mapOf("display_name" to 256, "email" to 320, "terms" to 8))
        val rawEmail = form["email"].orEmpty()
        val name = cleanDisplayName(form["display_name"].orEmpty())
        val emailNorm = normaliseEmail(rawEmail)
        val termsBad = form["terms"] != "1"
        if (name == null || emailNorm == null || termsBad) {
            return@post call.respondPage(deps.signupPage(csrfToken(call), nameBad = name == null, emailBad = emailNorm == null, termsBad = termsBad), HttpStatusCode.UnprocessableEntity)
        }
        deps.limit(ActionClass.SIGNUP, "signup:ip:${deps.rateIp(call)}", Rules.signupIp)?.let {
            return@post call.respondLimited(pages, it)
        }

        // Everything leads to the same page: a new address, one with an account, one still unverified. The work that
        // differs between them (account row, code, audit, mail) runs after the response, so it cannot show in the timing.
        // No password is taken here: whoever types an address in does not own it, so the password is chosen on /verify.
        val shown = displayEmail(rawEmail)
        val info = deps.info(call)
        background {
            val id = ByteArray(16).also(rng::nextBytes)
            val fresh = deps.accounts.findByEmail(emailNorm) == null &&
                deps.accounts.insertIfNew(id, emailNorm, shown, name, deps.clock())
            val account = if (fresh) deps.accounts.findById(id) else deps.accounts.findByEmail(emailNorm)
            when {
                account == null -> Unit
                fresh -> {
                    deps.accounts.acceptTerms(account.id, TERMS_VERSION, deps.clock())
                    deps.auditWith(info, account.id, AuditAction.SIGNUP, AuditResult.OK)
                    deps.mailVerify(info, account, shown)
                }
                account.verifiedAt == null && account.deletedAt == null -> {
                    // A repeated sign-up changes nothing stored and only mails a fresh code.
                    deps.auditWith(info, account.id, AuditAction.SIGNUP, AuditResult.OK, "again")
                    deps.mailVerify(info, account, shown)
                }
                else -> deps.takeMailQuota(info, emailNorm)?.let { deps.sendMail(MailKind.SIGNUP_EXISTING, account.emailDisplay, quota = it) }
            }
        }
        call.respondPage(pages.inbox(csrfToken(call), shown))
    }

    get("/verify") {
        val token = call.request.queryParameters["token"]
        call.respondPage(
            if (token.isNullOrEmpty()) pages.verifyForm(csrfToken(call)) else pages.verifyLink(csrfToken(call), token.take(128)),
        )
    }

    // The code or link proves the address; the new password in the same request completes the account. Only an account
    // that is still unverified takes it, so nobody can set the password of an account that already has one.
    post("/verify") {
        // Rate limits first: they come before the password check, which may call the breach-list service.
        deps.limit(ActionClass.CODE_VERIFY, "verify:ip:${deps.rateIp(call)}", Rules.codeVerifyIp)?.let {
            return@post call.respondLimited(pages, it)
        }
        val form = formParams(
            call, setOf("email", "code", "token", "password"),
            mapOf("email" to 320, "code" to 32, "token" to 128, "password" to 8192),
        )
        val token = form["token"].orEmpty()
        val code = form["code"].orEmpty().filterNot { it.isWhitespace() }
        val password = form["password"].orEmpty()
        val emailNorm = form["email"]?.let(::normaliseEmail)
        // Which code is being tried: a link token, or an 8-digit code for the account of the typed address.
        var codeAccountId: ByteArray? = null
        val secret = when {
            token.isNotEmpty() -> token
            code.isNotEmpty() && emailNorm != null -> {
                deps.limit(ActionClass.CODE_VERIFY, "verify:acct:$emailNorm", Rules.stepUpAccount)?.let {
                    return@post call.respondLimited(pages, it)
                }
                codeAccountId = deps.accounts.findByEmail(emailNorm)?.id
                code
            }
            else -> ""
        }
        suspend fun invalid() = call.respondPage(
            if (emailNorm != null && token.isEmpty()) pages.inbox(csrfToken(call), emailNorm, bad = true) else pages.verifyForm(csrfToken(call), bad = true),
            HttpStatusCode.UnprocessableEntity,
        )
        // Look first, use up later: a refused password must not cost the person their code.
        val open = when {
            secret.isEmpty() -> null
            token.isNotEmpty() -> deps.emailCodes.peek(null, CodePurpose.VERIFY, secret)
            codeAccountId != null -> deps.emailCodes.peek(codeAccountId, CodePurpose.VERIFY, secret)
            else -> null
        }
        // A verified (or deleted) account answers like a wrong code.
        val account = open?.let { deps.accounts.findById(it.accountId) }?.takeIf { it.verifiedAt == null && it.deletedAt == null }
            ?: return@post invalid()
        val refused = (deps.passwordPolicy.evaluate(password, account.emailNorm, account.displayName) as? PolicyResult.Refused)?.reasons.orEmpty()
        if (refused.isNotEmpty()) {
            val again = if (token.isNotEmpty()) pages.verifyLink(csrfToken(call), token, refused) else pages.inbox(csrfToken(call), account.emailNorm, pwReasons = refused)
            return@post call.respondPage(again, HttpStatusCode.UnprocessableEntity)
        }
        deps.limit(ActionClass.GENERAL, "argon2:global", Rules.argon2Global)?.let {
            return@post call.respondLimited(pages, it)
        }
        val hash = try {
            deps.hasher.hash(password)
        } catch (_: Busy) {
            return@post call.respondLimited(pages, BUSY_RETRY_SECS)
        }
        val used = deps.emailCodes.consume(if (token.isNotEmpty()) null else codeAccountId, CodePurpose.VERIFY, secret)
        if (used == null || !used.accountId.contentEquals(account.id) || !deps.accounts.verifyWithPassword(account.id, hash, deps.clock())) {
            return@post invalid()
        }
        deps.auditCall(call, account.id, AuditAction.VERIFY_EMAIL, AuditResult.OK)
        deps.finishSignin(call, account, trusted = null, notify = false)
        call.redirectSeeOther("/welcome/second-step")
    }

    get("/welcome/second-step") {
        val principal = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val account = deps.accounts.findById(principal.accountId) ?: return@get call.respondRedirect("/signin")
        if (deps.secondSteps.hasSecondFactor(account.id)) return@get call.respondRedirect("/")
        call.respondPage(pages.secondStepPush(csrfToken(call), account.displayName))
    }

    post("/welcome/second-step") {
        if (deps.principal(call) == null) call.respondRedirect("/signin") else call.redirectSeeOther("/")
    }
}
