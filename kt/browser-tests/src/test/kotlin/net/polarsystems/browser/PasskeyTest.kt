package net.polarsystems.browser

import com.google.gson.JsonObject
import com.microsoft.playwright.assertions.LocatorAssertions.HasTextOptions
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test

/** Chromium only: a CDP virtual authenticator stands in for the key. */
class PasskeyTest {
    @Test fun `register a passkey and sign in with it, usernameless`() {
        Env.context("chromium").use { ctx ->
            val page = ctx.newPage()
            val cdp = ctx.newCDPSession(page)
            cdp.send("WebAuthn.enable")
            cdp.send("WebAuthn.addVirtualAuthenticator", JsonObject().apply {
                add("options", JsonObject().apply {
                    addProperty("protocol", "ctap2")
                    addProperty("transport", "internal")
                    addProperty("hasResidentKey", true)
                    addProperty("hasUserVerification", true)
                    addProperty("isUserVerified", true)
                    addProperty("automaticPresenceSimulation", true)
                })
            })
            Flow.signUp(page, "passkey@example.test", "Pass Key")
            page.navigate(accountUrl("/security/passkeys"))
            // An account with only a password steps up with it.
            page.fill("[name=password]", PASSWORD)
            page.locator("form[action='/step-up'] button[type=submit]").click()
            page.locator("form[data-webauthn=create] button").click()
            assertThat(page.locator("h1")).hasText("Passkey added", HasTextOptions().setTimeout(30_000.0))
            Flow.signOut(page)
            page.navigate(accountUrl("/signin"))
            page.locator("form[data-webauthn=get] button").click()
            assertThat(page.locator("form[action='/signout']")).isVisible()
        }
    }
}
