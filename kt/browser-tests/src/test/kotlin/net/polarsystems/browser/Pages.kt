package net.polarsystems.browser

import com.microsoft.playwright.Page
import org.junit.jupiter.params.provider.Arguments
import java.util.stream.Stream

val ENGINES = System.getProperty("browser.engines", "chromium,firefox,webkit").split(',')

/** A page under test; [signedIn] pages need the account that [Session] prepares. */
class SitePage(val name: String, val signedIn: Boolean = false, val url: () -> String) {
    override fun toString() = name
}

val PAGES = listOf(
    SitePage("www-index") { Env.staticUrl("www", "/") },
    SitePage("docs-commands") { Env.staticUrl("docs", "/polarbot/reference/commands.html") }, // a long page with tables
    SitePage("get-index") { Env.staticUrl("get", "/") },
    SitePage("signin") { accountUrl("/signin") },
    SitePage("signup") { accountUrl("/signup") },
    SitePage("security", true) { accountUrl("/security") },
    SitePage("passkeys", true) { accountUrl("/security/passkeys") },
    SitePage("dash-server", true) { dashUrl("/servers/1") },
    SitePage("game", true) { dashUrl("/games/mc1") },
)

/** The signed-in browser state, made once through the pages themselves (cookies are not tied to an engine, so it is shared). */
object Session {
    val secret: ByteArray
    val state: String

    init {
        Env.context("chromium", js = false).use { ctx ->
            val (s, st) = Flow.prepare(ctx.newPage(), "browser@example.test")
            secret = s
            state = st
        }
    }

    /**
     * Opens [p]; pages behind a step-up ask for it once the clock has moved on, so it is given and the page opened again.
     * Returns the console errors of the load (those of header names this Chromium does not know, finding F4, are left out).
     */
    fun open(page: Page, p: SitePage): List<String> {
        val errors = ArrayList<String>()
        page.onConsoleMessage { if (it.type() == "error" && !it.text().startsWith("Error with Permissions-Policy header")) errors += it.text() }
        page.onPageError { errors += "page error: $it" }
        page.navigate(p.url())
        if (p.signedIn && page.url().contains("/step-up")) {
            Flow.stepUp(page, secret)
            page.navigate(p.url())
        }
        page.waitForLoadState()
        return errors
    }
}

/** Every engine x width x page, for the parametrised tests. */
fun cases(widths: List<Int>): Stream<Arguments> =
    ENGINES.flatMap { e -> widths.flatMap { w -> PAGES.map { p -> Arguments.of(e, w, p) } } }.stream()
