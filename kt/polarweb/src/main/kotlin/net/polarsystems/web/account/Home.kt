package net.polarsystems.web.account

import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.h2
import kotlinx.html.p
import net.polarsystems.web.Deps
import net.polarsystems.web.http.csrfToken
import net.polarsystems.webui.formCard
import net.polarsystems.webui.secondaryButton

/** `GET /` when signed in: four cards with one line each. Anything advanced lives on the page a card leads to. */
internal fun Route.homeRoute(deps: Deps) {
    val tr = deps.tr
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.at(key, args)

    get("/") {
        val principal = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val account = deps.accounts.findById(principal.accountId) ?: return@get call.respondRedirect("/signin")
        val id = account.id
        // Password, a passkey, the authenticator app, recovery codes still unused.
        val set = listOf(account.passwordHash != null, deps.factors.passkeys(id).isNotEmpty(), deps.factors.totp(id) != null, deps.recovery.remaining(id) > 0)
        val csrf = csrfToken(call)
        call.respondPage(
            tr.accountPage(t("home-title"), deps.noSecondStepBanner(id)) {
                p { +t("home-text", mapOf("email" to account.emailDisplay)) }
                div("cards") {
                    div("card") { h2 { a(href = SECURITY_PAGE) { +t("home-sec-title") } }; p { +t("home-sec-line", mapOf("done" to set.count { it }, "total" to set.size)) } }
                    div("card") { h2 { a(href = "/link") { +t("home-link") } }; p { +t("home-link-line") } }
                    div("card") { h2 { a(href = "/data") { +t("home-data-title") } }; p { +t("home-data-line") } }
                    div("card") {
                        h2 { +t("home-theme-title") }
                        div("row") { for (set in listOf("light", "dark", "system")) a(href = "/theme?set=$set&next=/") { +t("home-theme-$set") } }
                    }
                }
                formCard("/signout", csrf) { secondaryButton(t("signout")) }
            },
        )
    }
}
