package net.polarsystems.web.account

import net.polarsystems.web.config.WEB_TUNING
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.request.uri
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RouteSelectorEvaluation
import io.ktor.server.routing.RoutingResolveContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.util.AttributeKey
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.ACCOUNT_COOKIE
import net.polarsystems.web.auth.Busy
import net.polarsystems.web.auth.PasswordHasher
import net.polarsystems.web.auth.Principal
import net.polarsystems.web.auth.sessionCookie
import net.polarsystems.web.auth.setSessionCookie
import net.polarsystems.web.db.Accounts
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.http.passkeyPage
import net.polarsystems.web.http.safeNext
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rule
import net.polarsystems.web.limit.Rules
import net.polarsystems.webui.Site
import java.util.concurrent.CopyOnWriteArrayList

/** What a person proves with. `field` is the form field a typed factor is entered in; a passkey has none (it uses `fetch`). */
enum class FactorKind(val field: String?) { PASSKEY(null), TOTP("totp"), RECOVERY("recovery"), PASSWORD("password") }

/**
 * One way to prove who someone is a second time. Tasks 18 to 20 register TOTP, recovery codes and passkeys; the core
 * registers PASSWORD. A typed factor reads its value with [stepForm]. [enabledFor] is false when the account has not set
 * the factor up.
 */
interface SecondStepVerifier {
    val kind: FactorKind
    fun enabledFor(accountId: ByteArray): Boolean
    suspend fun verify(accountId: ByteArray, call: ApplicationCall): Boolean
}

/** The registered verifiers. Pages and checks work with any subset, including only PASSWORD. */
class SecondSteps {
    private val verifiers = CopyOnWriteArrayList<SecondStepVerifier>()

    fun register(v: SecondStepVerifier) {
        verifiers += v
    }

    fun offered(accountId: ByteArray, kinds: Set<FactorKind>): List<SecondStepVerifier> =
        verifiers.filter { it.kind in kinds && it.enabledFor(accountId) }

    /** Has a passkey, an authenticator app or recovery codes; the password does not count. */
    fun hasSecondFactor(accountId: ByteArray): Boolean = verifiers.any { it.kind != FactorKind.PASSWORD && it.enabledFor(accountId) }
}

/** The password as a way to confirm, for accounts that have no second factor yet. */
class PasswordVerifier(private val accounts: Accounts, private val hasher: PasswordHasher) : SecondStepVerifier {
    override val kind = FactorKind.PASSWORD

    override fun enabledFor(accountId: ByteArray) = accounts.findById(accountId)?.passwordHash != null

    override suspend fun verify(accountId: ByteArray, call: ApplicationCall): Boolean {
        val password = stepForm(call)["password"] ?: return false
        return hasher.verify(password, accounts.findById(accountId)?.passwordHash) // an absent hash still costs one Argon2 run
    }
}

/**
 * What a guarded route needs: ADMIN a fresh and strong step-up (passkey, authenticator app or recovery code); ACCOUNT any
 * fresh one, so also the password for accounts with no second factor. The strength comes from the proof that was given,
 * never from the request.
 */
enum class StepUpKind {
    ADMIN, ACCOUNT;

    /** The proofs a step-up page offers (and `POST /step-up` accepts): the password only for accounts without a second factor. */
    fun kinds(hasSecondFactor: Boolean): Set<FactorKind> = when {
        hasSecondFactor -> SECOND_STEP_KINDS
        this == ADMIN -> emptySet()
        else -> setOf(FactorKind.PASSWORD)
    }

    companion object {
        fun parse(raw: String?) = if (raw == "admin") ADMIN else ACCOUNT
    }
}

val STEP_UP_WINDOW_MS: Long get() = WEB_TUNING["sessions.step_up_minutes"] * 60_000

private val STEP_FIELDS = setOf("totp", "recovery", "password", "next")
private val STEP_MAX = mapOf("totp" to 16, "recovery" to 64, "password" to 8192, "next" to 512)

/** The fields of a second-step or step-up form; verifiers read theirs from this. */
fun stepForm(call: ApplicationCall): Map<String, String> = formParams(call, STEP_FIELDS, STEP_MAX)

/** A typed value that was tried: which factor, and whether it was right. */
internal class Attempt(val kind: FactorKind, val ok: Boolean)

/**
 * Tries the first offered typed verifier that has a value in the form. Null when nothing was entered (not an attempt).
 * A passkey does not come through here.
 */
internal suspend fun Deps.attempt(accountId: ByteArray, kinds: Set<FactorKind>, call: ApplicationCall): Attempt? {
    val form = stepForm(call)
    val verifier = secondSteps.offered(accountId, kinds).firstOrNull { v -> v.kind.field?.let { !form[it].isNullOrEmpty() } == true }
        ?: return null
    return Attempt(verifier.kind, verifier.verify(accountId, call))
}

internal val AccountDepsKey = AttributeKey<Deps>("polarweb.account.deps")

internal fun Deps.principal(call: ApplicationCall): Principal? = sessions.resolve(call.sessionCookie(Site.ACCOUNT), Site.ACCOUNT)

internal fun Deps.stepUpFresh(p: Principal): Boolean = p.stepUpAt?.let { clock() - it in 0..STEP_UP_WINDOW_MS } == true

/** ADMIN, and ACCOUNT for an account with a second factor, need a strong step-up: a password step-up from before the factor existed no longer counts. */
private fun Deps.stepUpEnough(p: Principal, kind: StepUpKind) =
    stepUpFresh(p) && (p.stepUpStrong || (kind == StepUpKind.ACCOUNT && !secondSteps.hasSecondFactor(p.accountId)))

private class StepUpConfig {
    var kind = StepUpKind.ACCOUNT
}

private val StepUpGuard = createRouteScopedPlugin("StepUpGuard", ::StepUpConfig) {
    val kind = pluginConfig.kind
    onCall { call ->
        val deps = call.application.attributes[AccountDepsKey]
        val principal = deps.principal(call)
        val to = when {
            principal == null -> "/signin"
            !deps.stepUpEnough(principal, kind) -> "/step-up?next=${call.request.uri.encodeURLParameter()}&kind=${kind.name.lowercase()}"
            else -> null
        }
        if (to != null) call.respondRedirect(to)
    }
}

/**
 * Routes inside [block] need a step-up from the last 10 minutes (for ADMIN also a strong one). Without a session the
 * request goes to `/signin`; without enough of a step-up to `/step-up?next=<this page>&kind=<kind>` (`kind` only decides
 * which proofs the page offers).
 */
fun Route.requireStepUp(kind: StepUpKind, block: Route.() -> Unit): Route {
    val child = createChild(object : RouteSelector() {
        override suspend fun evaluate(context: RoutingResolveContext, segmentIndex: Int) = RouteSelectorEvaluation.Constant
        override fun toString() = "(step-up ${kind.name.lowercase()})"
    })
    child.install(StepUpGuard) { this.kind = kind }
    child.block()
    return child
}

/** A passed step-up: marks the sign-in ([strong] unless it was the password), swaps the session token and redirects to [next]. Passkey routes call this too. */
internal suspend fun Deps.completeStepUp(call: ApplicationCall, principal: Principal, next: String, strong: Boolean) {
    sessions.markStepUp(principal, strong)
    call.setSessionCookie(Site.ACCOUNT, sessions.rotate(principal, Site.ACCOUNT))
    auditCall(call, principal.accountId, AuditAction.STEP_UP, AuditResult.OK)
    call.redirectSeeOther(next)
}

/**
 * A wrong step-up proof: counts toward the untrusted lock like a wrong second-step code, and the fifth one in a sign-in
 * ends that sign-in. True when it ended (the caller redirects to sign-in).
 */
internal suspend fun Deps.stepUpFailed(call: ApplicationCall, principal: Principal): Boolean {
    accounts.findById(principal.accountId)?.let { afterFailure(info(call), it, null, AuditAction.STEP_UP) }
    if (limit(ActionClass.STEP_UP, "stepfail:${hex(principal.signinId.bytes)}", Rule(PENDING_MAX_ATTEMPTS - 1, 0.0)) == null) return false
    sessions.end(principal.signinId)
    call.clearCookie(ACCOUNT_COOKIE)
    return true
}

internal fun Route.stepUpRoutes(deps: Deps) {
    val pages = Pages(deps.tr)

    get("/step-up") {
        val principal = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val kind = StepUpKind.parse(call.request.queryParameters["kind"])
        val next = safeNext(call.request.queryParameters["next"], Site.ACCOUNT)
        val offered = deps.secondSteps.offered(principal.accountId, kind.kinds(deps.secondSteps.hasSecondFactor(principal.accountId)))
        call.respondPage(pages.stepUp(csrfToken(call), next, offered.map { it.kind }))
    }.passkeyPage()

    post("/step-up") {
        val principal = deps.principal(call) ?: return@post call.respondRedirect("/signin")
        val form = stepForm(call)
        val next = safeNext(form["next"], Site.ACCOUNT)
        deps.limit(ActionClass.STEP_UP, "stepup:acct:${hex(principal.accountId)}", Rules.stepUpAccount)?.let {
            return@post call.respondLimited(pages, it)
        }
        // Any valid proof the account has counts; what the proof was decides how strong the step-up is.
        val kinds = StepUpKind.ACCOUNT.kinds(deps.secondSteps.hasSecondFactor(principal.accountId))
        val tried = try {
            deps.attempt(principal.accountId, kinds, call)
        } catch (_: Busy) {
            return@post call.respondLimited(pages, BUSY_RETRY_SECS)
        }
        if (tried?.ok == true) return@post deps.completeStepUp(call, principal, next, strong = tried.kind != FactorKind.PASSWORD)
        if (tried != null && deps.stepUpFailed(call, principal)) return@post call.redirectSeeOther("/signin")
        val offered = deps.secondSteps.offered(principal.accountId, kinds).map { it.kind }
        call.respondPage(pages.stepUp(csrfToken(call), next, offered, bad = true), HttpStatusCode.UnprocessableEntity)
    }.passkeyPage()
}
