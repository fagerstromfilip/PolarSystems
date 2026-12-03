package net.polarsystems.web.account

import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import net.polarsystems.web.http.appendCookie
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.ACCOUNT_COOKIE
import net.polarsystems.web.auth.Busy
import net.polarsystems.web.auth.Passkeys
import net.polarsystems.web.auth.deviceLabel
import net.polarsystems.web.auth.setSessionCookie
import net.polarsystems.web.db.AccountRow
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.ensurePreSession
import net.polarsystems.web.http.formParams
import net.polarsystems.web.http.hostRoute
import net.polarsystems.web.http.passkeyPage
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.DEVICE_COOKIE
import net.polarsystems.web.limit.DEVICE_COOKIE_MAX_AGE_SECS
import net.polarsystems.web.limit.DeviceId
import net.polarsystems.web.limit.GuardDecision
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.link.discordRoutes
import net.polarsystems.web.link.gameLinkRoutes
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.Site

/** All account-site routes: sign up, verify, sign in, second step, step-up, sign out, home. Called once, from `polarweb`. */
fun Route.accountRoutes(deps: Deps) {
    application.attributes.put(AccountDepsKey, deps)
    hostRoute(Site.ACCOUNT) {
        signupRoutes(deps)
        signinRoutes(deps)
        stepUpRoutes(deps)
        deps.secondSteps.register(TotpVerifier(deps))
        deps.secondSteps.register(RecoveryVerifier(deps))
        deps.secondSteps.register(PasskeyVerifier(deps))
        totpRoutes(deps)
        recoveryRoutes(deps)
        securityRoutes(deps)
        resetRoutes(deps)
        val host = deps.config.hosts.account
        passkeyRoutes(deps, Passkeys(deps.factors, host, "https://$host", deps.clock))
        discordRoutes(deps)
        gameLinkRoutes(deps)
        dataRoutes(deps)
        themeRoutes(deps)
        termsRoutes(deps)
        staticRoutes()
    }
}

internal val SECOND_STEP_KINDS = setOf(FactorKind.PASSKEY, FactorKind.TOTP, FactorKind.RECOVERY)

/**
 * Completes a sign-in: device cookie, a new sign-in with an account session, the audit entry, and `NEW_DEVICE` mail when
 * [notify] and the device was not [trusted]. Passkey sign-in (Task 20) calls this too. The caller redirects.
 */
internal suspend fun Deps.finishSignin(call: ApplicationCall, account: AccountRow, trusted: DeviceId?, notify: Boolean = true) {
    setDeviceCookie(call, account.id, trusted)
    val label = deviceLabel(call.request.headers[HttpHeaders.UserAgent])
    val ip = shownIp(call)
    call.setSessionCookie(Site.ACCOUNT, sessions.startSignin(account.id, label, ip, Site.ACCOUNT).token)
    call.pendingCookie()?.let { pending.drop(it); call.clearCookie(PENDING_COOKIE) }
    auditCall(call, account.id, AuditAction.SIGNIN, AuditResult.OK)
    if (trusted == null && notify) sendMail(MailKind.NEW_DEVICE, account.emailDisplay, mapOf("device" to label, "ip" to ip))
}

/** Records a success and sets the device cookie: [trusted] is refreshed, otherwise this is a new trusted device. */
internal fun Deps.setDeviceCookie(call: ApplicationCall, accountId: ByteArray, trusted: DeviceId?) {
    call.appendCookie(
        Cookie(
            name = DEVICE_COOKIE, value = signinGuard.recordSuccess(accountId, trusted), path = "/", secure = true, httpOnly = true,
            maxAge = DEVICE_COOKIE_MAX_AGE_SECS.toInt(), encoding = CookieEncoding.RAW, extensions = mapOf("SameSite" to "Lax"),
        ),
    )
}

/**
 * A wrong password or code: counts against the untrusted path (or the device) and sends the lock mail once the lock
 * starts. A wrong second-step or step-up proof ([alsoUntrusted]) counts toward the untrusted counter even on a trusted device.
 */
internal suspend fun Deps.afterFailure(
    info: CallInfo, account: AccountRow, trusted: DeviceId?,
    action: AuditAction = AuditAction.SIGNIN_FAILED, alsoUntrusted: Boolean = false,
) {
    signinGuard.recordFailure(account.id, trusted)
    if (alsoUntrusted && trusted != null) signinGuard.recordFailure(account.id, null)
    auditWith(info, account.id, action, AuditResult.FAILED)
    val cookie = if (trusted != null && !alsoUntrusted) info.deviceCookie else null // which lock this failure may have started
    if (signinGuard.check(account.id, cookie) is GuardDecision.Refuse && signinGuard.lockMailDue(account.id)) {
        sendMail(MailKind.LOCKED, account.emailDisplay)
    }
}

internal fun Route.signinRoutes(deps: Deps) {
    val pages = Pages(deps.tr)

    homeRoute(deps)

    get("/signin") {
        if (deps.principal(call) != null) return@get call.respondRedirect("/")
        call.respondPage(pages.signin(csrfToken(call)))
    }.passkeyPage()

    post("/signin") {
        deps.limit(ActionClass.SIGNIN, "signin:ip:${deps.rateIp(call)}", Rules.signinIp)?.let {
            return@post call.respondLimited(pages, it)
        }
        val form = formParams(call, setOf("email", "password"), mapOf("email" to 320, "password" to 8192))
        val emailNorm = normaliseEmail(form["email"].orEmpty())
        // Unknown, unverified, locked and wrong-password all do one Argon2 run and end on the same page.
        val account = emailNorm?.let { deps.accounts.findByEmail(it) }?.takeIf { it.canSignIn }
        val deviceCookie = call.request.cookies[DEVICE_COOKIE]
        val decision = deps.signinGuard.check(account?.id, deviceCookie)
        val trusted = (decision as? GuardDecision.Proceed)?.trustedDevice
        // A trusted device skips the per-address bucket (a stranger could drain it to lock the owner out) and has its own
        // hashing bucket (a flood of strangers cannot starve it); it keeps its own per-device failure limit.
        val wait = (if (trusted == null) emailNorm?.let { deps.limit(ActionClass.SIGNIN, "signin:acct:$it", Rules.signinAccount) } else null)
            ?: if (trusted == null) deps.limit(ActionClass.GENERAL, "argon2:global", Rules.argon2Global)
            else deps.limit(ActionClass.GENERAL, "argon2:trusted", Rules.argon2Trusted)
        if (wait != null) return@post call.respondLimited(pages, wait)
        val ok = try {
            if (account != null && decision is GuardDecision.Proceed) deps.hasher.verify(form["password"].orEmpty(), account.passwordHash)
            else deps.hasher.dummyVerify().let { false }
        } catch (_: Busy) {
            return@post call.respondLimited(pages, BUSY_RETRY_SECS)
        }
        if (account == null || !ok) {
            // Counting the failure and the audit entry exist only for a known account: they run after the response.
            val info = deps.info(call)
            background {
                if (account != null && decision is GuardDecision.Proceed) deps.afterFailure(info, account, trusted)
                else if (account != null) deps.auditWith(info, account.id, AuditAction.SIGNIN_FAILED, AuditResult.DENIED)
            }
            return@post call.respondPage(pages.signin(csrfToken(call), failed = true))
        }
        if (deps.secondSteps.hasSecondFactor(account.id)) {
            call.setPendingCookie(deps.pending.create(account.id, trusted))
            return@post call.redirectSeeOther("/signin/second-step")
        }
        deps.finishSignin(call, account, trusted)
        call.redirectSeeOther("/")
    }.passkeyPage()

    get("/signin/second-step") {
        val pending = deps.pending.get(call.pendingCookie()) ?: return@get call.respondPage(pages.startAgain())
        val offered = deps.secondSteps.offered(pending.accountId, SECOND_STEP_KINDS).map { it.kind }
        call.respondPage(pages.secondStep(csrfToken(call), offered))
    }.passkeyPage()

    post("/signin/second-step") {
        val cookie = call.pendingCookie()
        val pending = deps.pending.get(cookie)
        val account = pending?.let { deps.accounts.findById(it.accountId) }?.takeIf { it.canSignIn }
        if (cookie == null || pending == null || account == null) return@post call.respondPage(pages.startAgain())
        deps.limit(ActionClass.STEP_UP, "stepup:acct:${hex(account.id)}", Rules.stepUpAccount)?.let {
            return@post call.respondLimited(pages, it)
        }
        // The lock can start after the password step (other tabs, other devices): a locked account tries no more codes.
        suspend fun startAgain(): Unit {
            deps.pending.drop(cookie)
            call.clearCookie(PENDING_COOKIE)
            call.respondPage(pages.startAgain())
        }
        if (deps.signinGuard.check(account.id, call.request.cookies[DEVICE_COOKIE]) !is GuardDecision.Proceed) return@post startAgain()
        // The try is counted before it is checked and given back when it was no guess (nothing typed, or hashing busy).
        val used = deps.pending.begin(cookie)
        if (used == null) {
            call.clearCookie(PENDING_COOKIE)
            return@post call.respondPage(pages.startAgain())
        }
        val tried = try {
            deps.attempt(account.id, SECOND_STEP_KINDS, call)
        } catch (_: Busy) {
            deps.pending.refund(cookie)
            return@post call.respondLimited(pages, BUSY_RETRY_SECS)
        }
        if (tried?.ok == true) {
            deps.pending.refund(cookie)
            deps.finishSignin(call, account, pending.trusted)
            return@post call.redirectSeeOther("/")
        }
        if (tried == null) {
            deps.pending.refund(cookie)
        } else {
            deps.afterFailure(deps.info(call), account, pending.trusted, alsoUntrusted = true)
            if (used >= PENDING_MAX_ATTEMPTS) return@post startAgain()
        }
        val offered = deps.secondSteps.offered(account.id, SECOND_STEP_KINDS).map { it.kind }
        call.respondPage(pages.secondStep(csrfToken(call), offered, bad = true), HttpStatusCode.UnprocessableEntity)
    }.passkeyPage()

    post("/signout") {
        deps.principal(call)?.let {
            deps.sessions.end(it.signinId)
            deps.auditCall(call, it.accountId, AuditAction.SIGNOUT, AuditResult.OK)
        }
        call.clearCookie(ACCOUNT_COOKIE)
        call.redirectSeeOther("/signin")
    }
}
