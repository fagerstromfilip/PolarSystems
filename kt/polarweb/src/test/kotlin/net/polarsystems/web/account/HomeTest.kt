package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeTest {
    private suspend fun AccountEnv.signedIn(email: String = "ann@example.org"): Browser = browser().also { it.signIn(email) }

    @Test fun `home is four cards that lead to their pages, with the theme links`() = accountApp {
        createAccount("ann@example.org")
        val page = signedIn().get("/").bodyAsText()
        for (href in listOf("/security", "/link", "/data", "/theme?set=light&amp;next=/", "/theme?set=dark&amp;next=/", "/theme?set=system&amp;next=/")) assertContains(page, "href=\"$href\"")
        assertEquals(4, Regex("class=\"card\"").findAll(page).count())
        assertContains(page, "Appearance")
        assertFalse("<details" in page, "nothing advanced on the start page")
        assertContains(page, "no passkey") // the banner stays while there is no second step
    }

    @Test fun `the security card counts what is set up`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = signedIn()
        assertContains(b.get("/").bodyAsText(), "1 of 4 set up")
        enableTotp(b) // the authenticator app, and with it recovery codes
        assertContains(b.get("/").bodyAsText(), "3 of 4 set up")
        deps.factors.addPasskey(ByteArray(16) { 5 }, id, ByteArray(8) { 1 }, byteArrayOf(1), 0, ByteArray(16), "Key", now)
        assertContains(b.get("/").bodyAsText(), "4 of 4 set up")
        deps.factors.replaceRecovery(id, emptyList())
        assertContains(b.get("/").bodyAsText(), "3 of 4 set up")
    }

    @Test fun `on the security page the sign-in list and the activity log sit in a closed advanced section`() = accountApp {
        createAccount("ann@example.org")
        val page = signedIn().get(SECURITY_PAGE).bodyAsText()
        val open = page.indexOf("<details")
        assertTrue(open > 0)
        assertFalse(Regex("<details[^>]*open").containsMatchIn(page), "closed by default")
        assertContains(page.substring(open), "<summary>Advanced</summary>")
        assertTrue(page.indexOf("Where you are signed in") > open && page.indexOf("Recent activity") > open)
        assertTrue(page.indexOf("Change your password") in 0 until open, "everyday actions stay outside")
    }
}
