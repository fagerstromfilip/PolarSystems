package net.polarsystems.browser

import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals

class NoJsTest {
    @Test fun `the whole account flow works with JavaScript off`() {
        Env.context("chromium", js = false).use { ctx ->
            // Only the passkey pages (the sign-in form here) may carry a script tag; everything else must be free of it.
            val scripts = CopyOnWriteArrayList<String>()
            ctx.onResponse { r ->
                val path = java.net.URI(r.url()).path
                if (r.headers()["content-type"]?.startsWith("text/html") == true && path != "/signin" && r.text().contains("<script")) scripts += r.url()
            }
            val page = ctx.newPage()
            try {
                val email = "nojs@example.test"
                val id = Flow.signUp(page, email, "No Js")
                Env.linkAndGrant(id)
                Flow.signOut(page)
                Flow.signIn(page, email)
                val secret = Flow.addTotp(page)
                Flow.signOut(page)
                Flow.signIn(page, email)
                Flow.secondStep(page, secret)
                page.navigate(accountUrl("/handoff?next=/servers/1"))
                page.waitForURL("https://$DASH/servers/1")
                // Eleven minutes later the sign-in's step-up is stale: the dashboard asks for a new one before it takes a change.
                Env.clock.addAndGet(11 * 60_000)
                page.check("[name='scanner.enabled']")
                Flow.submitWithStepUp(page, "main form button[type=submit]", secret, "/servers/1")
                page.check("[name='scanner.enabled']")
                page.locator("main form button[type=submit]").first().click()
                page.waitForCondition { Env.bot.applied.isNotEmpty() }
                assertEquals(listOf("scanner.enabled"), Env.bot.applied.last().third.map { it.key })
                Flow.signOut(page)
            } catch (e: Throwable) {
                throw AssertionError("stopped at ${page.url()}: ${page.innerText("body").take(400)}", e)
            }
            assertEquals(emptyList<String>(), scripts, "pages with a <script> tag")
        }
    }
}
