package net.polarsystems.browser

import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import net.polarsystems.web.auth.Totp

const val PASSWORD = "Vx8#kQ2!mZr7@bTn4"

fun accountUrl(path: String) = "https://$ACCOUNT$path"
fun dashUrl(path: String) = "https://$DASH$path"

/** The sign-up, sign-in, authenticator-app and step-up flows as a person clicks through them; they work with JavaScript off. */
object Flow {
    private fun Page.submit(form: String) = locator("$form button[type=submit], $form button:not([type])").first().click()

    /** Sign up and verify with the code from the mail; ends signed in on the welcome page. Returns the account id. */
    fun signUp(page: Page, email: String, name: String): ByteArray {
        page.navigate(accountUrl("/signup"))
        page.fill("[name=display_name]", name)
        page.fill("[name=email]", email)
        page.check("[name=terms]")
        page.submit("form[action='/signup']")
        page.waitForSelector("[name=code]")
        val code = Regex("""\b(\d{8})\b""").find(Env.mail(email).text)!!.groupValues[1]
        page.fill("[name=code]", code)
        page.fill("[name=password]", PASSWORD)
        page.submit("form[action='/verify']")
        page.waitForURL("**/welcome/second-step")
        return Env.deps.accounts.findByEmail(email)!!.id
    }

    fun signIn(page: Page, email: String) {
        page.navigate(accountUrl("/signin"))
        page.fill("[name=email]", email)
        page.fill("[name=password]", PASSWORD)
        page.submit("form[action='/signin']")
    }

    /** The second step after [signIn], for an account with an authenticator app. */
    fun secondStep(page: Page, secret: ByteArray) {
        page.fill("[name=totp]", nextCode(secret))
        page.submit("form[action='/signin/second-step']")
    }

    fun signOut(page: Page) {
        page.navigate(accountUrl("/"))
        page.submit("form[action='/signout']")
        assertThat(page.locator("form[action='/signin']")).isVisible()
    }

    /** Adds an authenticator app (stepping up with the password first); returns its secret, shown once on the setup page. */
    fun addTotp(page: Page): ByteArray {
        page.navigate(accountUrl("/security/totp/setup"))
        if (page.url().contains("/step-up")) { // a sign-in a moment ago still counts as a step-up
            page.fill("[name=password]", PASSWORD)
            page.submit("form[action='/step-up']")
        }
        page.submit("form[action='/security/totp/setup']")
        val text = page.locator("code").first().innerText()
        val secret = fromBase32(text)
        page.fill("[name=totp]", nextCode(secret))
        page.submit("form[action='/security/totp/confirm']")
        assertThat(page.locator("h1")).hasText("Authenticator app is on")
        return secret
    }

    /**
     * Submits the dashboard form [button] and, when the dashboard sends you to the step-up page, steps up and lands back on [back].
     * Finding F2: both cross-host redirects of this round trip (dash to account's step-up, account's step-up back through the
     * handoff to the dash) follow a form POST, and Chromium blocks them with `form-action 'self'` (the page stays put). There
     * the next page is opened by hand, as the redirect would have.
     */
    fun submitWithStepUp(page: Page, button: String, secret: ByteArray, back: String) {
        val blocked = java.util.concurrent.atomic.AtomicInteger()
        page.onConsoleMessage { if (it.text().contains("form-action")) blocked.incrementAndGet() }
        page.locator(button).first().click()
        page.waitForCondition { blocked.get() > 0 || page.url().contains("/step-up") }
        if (blocked.get() > 0) {
            System.err.println("F2: a redirect after a form POST was blocked by form-action 'self'")
            page.navigate(accountUrl("/step-up?kind=admin&next=" + java.net.URLEncoder.encode("/link/return?to=" + java.net.URLEncoder.encode(back, "UTF-8"), "UTF-8")))
        }
        val seen = blocked.get()
        stepUp(page, secret)
        page.waitForCondition { blocked.get() > seen || page.url().startsWith("https://$DASH") }
        if (blocked.get() > seen) page.navigate(accountUrl("/handoff?next=$back"))
        page.waitForURL("https://$DASH$back")
    }

    /** A step-up page with an authenticator app. */
    fun stepUp(page: Page, secret: ByteArray) {
        page.fill("[name=totp]", nextCode(secret))
        page.submit("form[action='/step-up']")
    }

    /** The code of the next 30 second step; polarweb's clock moves with it so a code is never used twice. */
    fun nextCode(secret: ByteArray): String {
        val now = Env.clock.addAndGet(Totp.STEP_MS)
        return Totp.code(secret, now / Totp.STEP_MS)
    }

    private fun fromBase32(s: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var buffer = 0
        var bits = 0
        val out = ArrayList<Byte>()
        for (ch in s.filter { it != ' ' }) {
            buffer = (buffer shl 5) or alphabet.indexOf(ch)
            bits += 5
            if (bits >= 8) { out += (buffer shr (bits - 8)).toByte(); bits -= 8; buffer = buffer and ((1 shl bits) - 1) }
        }
        return out.toByteArray()
    }

    /**
     * Signs [email] up through the pages, gives it a Discord link and a game-admin grant, adds an authenticator app and
     * visits the dash once (the handoff sets its cookie). Returns the browser state to reuse and the secret.
     */
    fun prepare(page: Page, email: String): Pair<ByteArray, String> {
        val id = signUp(page, email, "Browser Tester")
        Env.linkAndGrant(id)
        val secret = addTotp(page)
        page.navigate(accountUrl("/handoff?next=/"))
        page.waitForURL("https://$DASH/")
        return secret to page.context().storageState()
    }
}
