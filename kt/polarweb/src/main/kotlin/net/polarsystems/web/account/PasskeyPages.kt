package net.polarsystems.web.account

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.html.ButtonType
import kotlinx.html.FORM
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.article
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.a
import kotlinx.html.p
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.ChallengeId
import net.polarsystems.web.auth.PasskeyException
import net.polarsystems.web.auth.Passkeys
import net.polarsystems.web.auth.passkeyBinding
import net.polarsystems.web.auth.sessionCookie
import net.polarsystems.web.db.RemovePasskey
import net.polarsystems.web.http.PRE_SESSION_COOKIE
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.formParams
import net.polarsystems.web.http.passkeyPage
import net.polarsystems.web.http.safeNext
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.DEVICE_COOKIE
import net.polarsystems.web.limit.GuardDecision
import net.polarsystems.web.limit.Rules
import net.polarsystems.web.mail.MailKind
import net.polarsystems.webui.AlertKind
import net.polarsystems.webui.PageMeta
import net.polarsystems.webui.Site
import net.polarsystems.webui.alert
import net.polarsystems.webui.codeBlock
import net.polarsystems.webui.formCard
import net.polarsystems.webui.dangerButton
import net.polarsystems.webui.primaryButton
import net.polarsystems.webui.secondaryButton
import net.polarsystems.webui.renderPage
import java.time.Instant
import java.time.ZoneOffset

const val PASSKEY_OPTIONS = "/security/passkeys/options"

/** A passkey as a second step. It is only "enabled" so that the rest of the app knows the account has one; it is used through its own routes. */
class PasskeyVerifier(private val deps: Deps) : SecondStepVerifier {
    override val kind = FactorKind.PASSKEY

    override fun enabledFor(accountId: ByteArray) = deps.factors.passkeyCount(accountId) > 0

    override suspend fun verify(accountId: ByteArray, call: ApplicationCall) = false
}

/**
 * A form for the passkey script (`/static/webauthn.js`). Everything the script reveals carries `hidden`, so without
 * JavaScript or passkey support nothing dead is shown. [mode] is `create` or `get`; [nameLabel] adds a name field.
 */
internal fun FlowContent.passkeyForm(
    csrf: String, mode: String, action: String, optionsUrl: String, button: String, error: String,
    extra: List<Pair<String, String>> = emptyList(), nameLabel: String? = null,
) {
    form(action = action, method = FormMethod.post, classes = "formcard card") {
        attributes["data-webauthn"] = mode
        attributes["data-options-url"] = optionsUrl
        attributes["data-error"] = error
        hiddenField("_csrf", csrf)
        hiddenField("challenge_id", "")
        hiddenField("credential", "")
        extra.forEach { hiddenField(it.first, it.second) }
        if (nameLabel != null) {
            div("field") {
                attributes["hidden"] = ""
                label { htmlFor = "f-name"; +nameLabel }
                input(type = InputType.text, name = "name") {
                    id = "f-name"
                    attributes["autocomplete"] = "off"
                    attributes["maxlength"] = "64"
                }
            }
        }
        button(type = ButtonType.submit, classes = "btn btn-primary") {
            attributes["hidden"] = ""
            +button
        }
    }
}

private fun FORM.hiddenField(name: String, value: String) = input(type = InputType.hidden, name = name) { this.value = value }

internal class PasskeyPages(private val tr: Translator) {
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-account-$key", args)

    fun page(title: String, passkey: Boolean = false, body: FlowContent.() -> Unit): String =
        renderPage(PageMeta(Site.ACCOUNT, title, passkeyScript = passkey), tr) {
            article {
                h1 { +title }
                body()
            }
        }

    fun message(title: String, text: String, kind: AlertKind = AlertKind.INFO) = page(t(title)) { alert(kind, t(text)) }

    private fun date(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().toString()

    fun list(csrf: String, rows: List<net.polarsystems.web.db.PasskeyRow>) = page(t("passkey-title"), passkey = true) {
        p { +t("passkey-intro") }
        if (rows.isEmpty()) p { +t("passkey-none") }
        for (row in rows) {
            div {
                h2 { +row.name }
                p { +t("passkey-dates", mapOf("added" to date(row.createdAt), "used" to date(row.lastUsedAt))) }
                formCard("$PASSKEY_PAGE/${hex(row.id)}/rename", csrf) {
                    val inputId = "rename-${hex(row.id)}"
                    div("field") {
                        label { htmlFor = inputId; +t("passkey-rename-label") }
                        input(type = InputType.text, name = "name") {
                            id = inputId
                            attributes["autocomplete"] = "off"
                            attributes["maxlength"] = "64"
                            attributes["required"] = "required"
                        }
                    }
                    secondaryButton(t("passkey-rename-submit"))
                }
                formCard("$PASSKEY_PAGE/${hex(row.id)}/remove", csrf) { dangerButton(t("passkey-remove-submit")) }
            }
        }
        h2 { +t("passkey-add-title") }
        passkeyForm(csrf, "create", "$PASSKEY_PAGE/add", PASSKEY_OPTIONS, t("passkey-add-submit"), t("passkey-error"), nameLabel = t("passkey-add-name"))
        p { +t("passkey-needs-support") }
    }

    fun failed(csrf: String) = page(t("passkey-add-title"), passkey = true) {
        alert(AlertKind.ERROR, t("passkey-add-failed"))
        passkeyForm(csrf, "create", "$PASSKEY_PAGE/add", PASSKEY_OPTIONS, t("passkey-add-submit"), t("passkey-error"), nameLabel = t("passkey-add-name"))
    }

    fun added(codes: List<String>?) = page(t("passkey-done-title")) {
        p { +t("passkey-done-text") }
        if (codes != null) {
            p { +t("recovery-first-text") }
            codeBlock(codes.joinToString("\n"))
            p { +t("recovery-save") }
        }
        p { a(href = SECURITY_PAGE, classes = "btn btn-primary") { +t("continue") } }
    }
}

/** Serves `/static/polar.css` and `/static/webauthn.js` from the classpath. Called inside the host route of each site. */
internal fun Route.staticRoutes() {
    get("/favicon.ico") {
        call.response.header("Cache-Control", "public, max-age=86400")
        call.respond(HttpStatusCode.NoContent)
    }
    for ((name, type) in listOf("polar.css" to ContentType.Text.CSS, "webauthn.js" to ContentType.Text.JavaScript)) {
        val bytes by lazy { PasskeyPages::class.java.getResourceAsStream("/static/$name")!!.use { it.readBytes() } }
        get("/static/$name") {
            call.response.header("Cache-Control", "public, max-age=3600")
            call.respondBytes(bytes, type)
        }
    }
}

/** The session when signed in, else the pre-session cookie: what a challenge is tied to. Null when there is neither. */
private fun Deps.binding(call: ApplicationCall): ByteArray? {
    val session = call.sessionCookie(Site.ACCOUNT)
    if (session != null && principal(call) != null) return passkeyBinding("s", session)
    return call.request.cookies[PRE_SESSION_COOKIE]?.takeIf { it.isNotEmpty() }?.let { passkeyBinding("p", it) }
}

/** What a finish call passes when there is no binding: it matches no challenge, so the response is refused. */
private val NO_BINDING = ByteArray(0)

private suspend fun ApplicationCall.respondOptions(challengeId: ChallengeId, publicKey: String) =
    respondText("""{"challengeId":"${challengeId.value}","publicKey":$publicKey}""", ContentType.Application.Json)

private val CEREMONY_FIELDS = setOf("challenge_id", "credential")
private val CEREMONY_MAX = mapOf("challenge_id" to 64, "credential" to 12_000, "name" to 256, "next" to 512)

private fun parseId(raw: String): ByteArray? =
    if (raw.length == 32 && raw.all { it in '0'..'9' || it in 'a'..'f' }) ByteArray(16) { raw.substring(it * 2, it * 2 + 2).toInt(16).toByte() } else null

internal fun Route.passkeyRoutes(deps: Deps, passkeys: Passkeys) {
    val pages = PasskeyPages(deps.tr)
    val signinPages = Pages(deps.tr)
    val defaultName = pages.t("passkey-default-name")

    // Passkey sign-in: usernameless, and complete by itself. Only the per-IP bucket applies, not the sign-in lock.
    // The options call has its own bucket, so one sign-in attempt (options, then finish) is not charged twice.
    post("/signin/passkey/options") {
        deps.limit(ActionClass.SIGNIN, "passkey:opt:ip:${deps.rateIp(call)}", Rules.signinIp)?.let { return@post call.respondLimited(signinPages, it) }
        val binding = deps.binding(call) ?: return@post call.respond(HttpStatusCode.BadRequest) // no pre-session cookie: the page was never loaded
        val (json, id) = passkeys.authenticationOptions(binding)
        call.respondOptions(id, json)
    }

    post("/signin/passkey") {
        deps.limit(ActionClass.SIGNIN, "signin:ip:${deps.rateIp(call)}", Rules.signinIp)?.let { return@post call.respondLimited(signinPages, it) }
        val form = formParams(call, CEREMONY_FIELDS, CEREMONY_MAX)
        val accountId = passkeys.finishAuthentication(ChallengeId(form["challenge_id"].orEmpty()), form["credential"].orEmpty(), deps.binding(call) ?: NO_BINDING)
        val account = accountId?.let { deps.accounts.findById(it) }?.takeIf { it.canSignIn }
        if (account == null) {
            deps.auditCall(call, null, AuditAction.SIGNIN_FAILED, AuditResult.FAILED, "passkey")
            return@post call.respondPage(signinPages.signin(csrfToken(call), passkeyFailed = true), HttpStatusCode.UnprocessableEntity)
        }
        val trusted = (deps.signinGuard.check(account.id, call.request.cookies[DEVICE_COOKIE]) as? GuardDecision.Proceed)?.trustedDevice
        deps.finishSignin(call, account, trusted)
        call.redirectSeeOther("/")
    }.passkeyPage()

    // Step-up with a passkey: the passkey must belong to the signed-in account.
    post("/step-up/passkey/options") {
        val principal = deps.principal(call) ?: return@post call.respond(HttpStatusCode.Unauthorized)
        deps.limit(ActionClass.STEP_UP, "stepup:acct:${hex(principal.accountId)}", Rules.stepUpAccount)?.let { return@post call.respondLimited(signinPages, it) }
        val binding = deps.binding(call) ?: return@post call.respond(HttpStatusCode.BadRequest)
        val (json, id) = passkeys.authenticationOptions(binding)
        call.respondOptions(id, json)
    }

    post("/step-up/passkey") {
        val principal = deps.principal(call) ?: return@post call.respondRedirect("/signin")
        val form = formParams(call, CEREMONY_FIELDS + "next", CEREMONY_MAX)
        val next = safeNext(form["next"], Site.ACCOUNT)
        deps.limit(ActionClass.STEP_UP, "stepup:acct:${hex(principal.accountId)}", Rules.stepUpAccount)?.let { return@post call.respondLimited(signinPages, it) }
        val who = passkeys.finishAuthentication(ChallengeId(form["challenge_id"].orEmpty()), form["credential"].orEmpty(), deps.binding(call) ?: NO_BINDING)
        if (who != null && who.contentEquals(principal.accountId)) return@post deps.completeStepUp(call, principal, next, strong = true)
        if (deps.stepUpFailed(call, principal)) return@post call.redirectSeeOther("/signin")
        val offered = deps.secondSteps.offered(principal.accountId, StepUpKind.ACCOUNT.kinds(deps.secondSteps.hasSecondFactor(principal.accountId))).map { it.kind }
        call.respondPage(signinPages.stepUp(csrfToken(call), next, offered, bad = true), HttpStatusCode.UnprocessableEntity)
    }.passkeyPage()

    requireStepUp(StepUpKind.ACCOUNT) {
        get(PASSKEY_PAGE) {
            val p = deps.principal(call) ?: return@get call.respondRedirect("/signin")
            call.respondPage(pages.list(csrfToken(call), deps.factors.passkeys(p.accountId)))
        }.passkeyPage()

        post(PASSKEY_OPTIONS) {
            val p = deps.principal(call) ?: return@post call.respond(HttpStatusCode.Unauthorized)
            deps.limit(ActionClass.STEP_UP, "passkey:setup:${hex(p.accountId)}", Rules.stepUpAccount)?.let { return@post call.respondLimited(signinPages, it) }
            val account = deps.accounts.findById(p.accountId) ?: return@post call.respond(HttpStatusCode.Unauthorized)
            val binding = deps.binding(call) ?: return@post call.respond(HttpStatusCode.BadRequest)
            val (json, id) = passkeys.registrationOptions(p.accountId, account.displayName, binding, account.emailDisplay)
            call.respondOptions(id, json)
        }

        post("$PASSKEY_PAGE/add") {
            val p = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            deps.limit(ActionClass.STEP_UP, "passkey:add:${hex(p.accountId)}", Rules.stepUpAccount)?.let { return@post call.respondLimited(signinPages, it) }
            val form = formParams(call, CEREMONY_FIELDS + "name", CEREMONY_MAX)
            val name = cleanDisplayName(form["name"].orEmpty()) ?: defaultName
            val hadSecondFactor = deps.secondSteps.hasSecondFactor(p.accountId)
            try {
                passkeys.finishRegistration(p.accountId, ChallengeId(form["challenge_id"].orEmpty()), form["credential"].orEmpty(), name, deps.binding(call) ?: NO_BINDING)
            } catch (_: PasskeyException) {
                deps.auditCall(call, p.accountId, AuditAction.PASSKEY_ADD, AuditResult.FAILED)
                return@post call.respondPage(pages.failed(csrfToken(call)), HttpStatusCode.UnprocessableEntity)
            }
            deps.auditCall(call, p.accountId, AuditAction.PASSKEY_ADD, AuditResult.OK)
            deps.accounts.findById(p.accountId)?.let { deps.sendMail(MailKind.FACTOR_CHANGED, it.emailDisplay) }
            // The first second factor brings the first recovery codes, shown once in this response.
            val codes = if (hadSecondFactor) null else deps.recovery.generateIfFactor(p.accountId)?.also {
                deps.auditCall(call, p.accountId, AuditAction.RECOVERY_REGENERATE, AuditResult.OK)
            }
            call.respondPage(pages.added(codes))
        }.passkeyPage()

        post("$PASSKEY_PAGE/{id}/rename") {
            val p = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            val id = parseId(call.parameters["id"].orEmpty()) ?: return@post call.redirectSeeOther(PASSKEY_PAGE)
            val name = cleanDisplayName(formParams(call, setOf("name"), CEREMONY_MAX)["name"].orEmpty())
            if (name != null && deps.factors.renamePasskey(p.accountId, id, name)) {
                deps.auditCall(call, p.accountId, AuditAction.SETTINGS_CHANGE, AuditResult.OK, "passkey-rename")
            }
            call.redirectSeeOther(PASSKEY_PAGE)
        }

        post("$PASSKEY_PAGE/{id}/remove") {
            val p = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            val id = parseId(call.parameters["id"].orEmpty()) ?: return@post call.redirectSeeOther(PASSKEY_PAGE)
            when (deps.factors.removePasskey(p.accountId, id)) {
                RemovePasskey.NONE -> call.redirectSeeOther(PASSKEY_PAGE)
                RemovePasskey.LAST_FACTOR -> {
                    deps.auditCall(call, p.accountId, AuditAction.PASSKEY_REMOVE, AuditResult.DENIED)
                    call.respondPage(pages.message("passkey-remove-title", "passkey-last-factor", AlertKind.ERROR), HttpStatusCode.Conflict)
                }
                RemovePasskey.REMOVED -> {
                    deps.auditCall(call, p.accountId, AuditAction.PASSKEY_REMOVE, AuditResult.OK)
                    deps.accounts.findById(p.accountId)?.let { deps.sendMail(MailKind.FACTOR_CHANGED, it.emailDisplay) }
                    call.respondPage(pages.message("passkey-removed-title", "passkey-removed-text"))
                }
            }
        }
    }
}
