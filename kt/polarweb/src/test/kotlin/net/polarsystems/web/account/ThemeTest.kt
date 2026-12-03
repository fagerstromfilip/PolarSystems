package net.polarsystems.web.account

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import net.polarsystems.web.config.parseConfig
import net.polarsystems.web.http.Fixture
import net.polarsystems.web.http.HOST
import net.polarsystems.web.http.asHost
import net.polarsystems.web.http.form
import net.polarsystems.web.http.testConfig
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeTest {
    private val hosts = testConfig.hosts
    private val domain = ".example.net"

    @Test fun `next is allowed for own paths, configured hosts and the theme domain, nothing else`() {
        fun t(next: String?) = themeTarget(next, hosts, domain)
        assertEquals("/security/password", t("/security/password"))
        assertEquals("https://dash.example/servers", t("https://dash.example/servers"))
        assertEquals("https://www.example.net/a?b=c", t("https://www.example.net/a?b=c"))
        assertEquals("https://docs-testing.example.net/", t("https://docs-testing.example.net/"))
        assertEquals("https://example.net/", t("https://example.net/"))
        for (bad in listOf(
            null, "https://evil.example/", "https://example.net.evil.example/", "https://evil.example/.example.net",
            "https://example.net@evil.example/", "https://www.example.net:8443/", "http://www.example.net/", "//evil.example",
            "/\\evil.example", "javascript:alert(1)", "https://www.example.net/\r\nSet-Cookie: x=y", "/not-allowed-prefix", "https://notexample.net/",
        )) assertEquals("/", t(bad), "next=$bad")
        assertEquals("/", themeTarget("https://www.example.net/", hosts, null)) // no theme_domain: only the configured hosts
    }

    private fun HttpResponse.setCookie() = headers.getAll(HttpHeaders.SetCookie).orEmpty().firstOrNull { it.startsWith("ps_theme=") }

    @Test fun `set stores the cookie and redirects, system clears it, unknown is a 400`() = accountApp(
        // the default test config has no theme_domain: host-only cookie
    ) {
        val b = browser()
        val dark = b.get("/theme?set=dark&next=https%3A%2F%2Fdash.example%2Fservers")
        assertEquals(303, dark.status.value)
        assertEquals("https://dash.example/servers", dark.headers[HttpHeaders.Location])
        val c = assertNotNull(dark.setCookie())
        assertTrue("ps_theme=dark" in c && "Max-Age=31536000" in c && "Secure" in c && "HttpOnly" in c && "SameSite=Lax" in c, c)
        assertFalse("Domain" in c || "enc" in c.lowercase(), c)
        val sys = b.get("/theme?set=system")
        assertEquals("/", sys.headers[HttpHeaders.Location])
        assertTrue("Max-Age=0" in assertNotNull(sys.setCookie()))
        assertEquals(400, b.get("/theme?set=purple").status.value)
        assertEquals(400, b.get("/theme").status.value)
        assertEquals("/", b.get("/theme?set=light&next=https%3A%2F%2Fevil.example%2F").headers[HttpHeaders.Location])
        assertEquals(404, b.on("dash.example").get("/theme?set=dark").status.value) // account host only
    }

    @Test fun `theme domain is the cookie Domain, and the cookie name has no host prefix`() {
        val withDomain = testConfig.copy(themeDomain = domain)
        assertEquals(domain, withDomain.themeDomain)
        assertEquals("ps_theme", THEME_COOKIE)
        assertNull(testConfig.themeDomain)
        assertEquals(domain, parseConfig(CONFIG).themeDomain)
        assertFailsConfig("theme_domain = \"example.net\"")
        assertFailsConfig("theme_domain = \".\"")
    }

    private val CONFIG = """
        [server]
        theme_domain = ".example.net"
        [hosts]
        account = "account.example.net"
        dash = "dash.example.net"
        [mail]
        from_noreply = "a@example"
        from_security = "s@example"
        account_base_url = "https://account.example.net"
    """.trimIndent()

    private fun assertFailsConfig(line: String) {
        val r = runCatching { parseConfig(CONFIG.replace("theme_domain = \".example.net\"", line)) }
        assertTrue(r.isFailure, line)
    }

    @Test fun `pages read the cookie, link the theme routes and keep the shared chrome, errors included`() = accountApp {
        val b = browser()
        for (path in listOf("/signup", "/signin", "/reset", "/nope")) {
            val html = b.get(path).bodyAsText()
            assertSharedChrome(html, path)
            assertFalse("data-theme" in html, path)
        }
        b.cookies["ps_theme"] = "dark"
        for (path in listOf("/signup", "/nope")) assertContains(b.get(path).bodyAsText(), """<html lang="en" data-theme="dark">""")
        b.cookies["ps_theme"] = "bogus"
        assertFalse("data-theme" in b.get("/signup").bodyAsText())
        // the link returns to this very page, absolute https, without a query string
        assertContains(b.get("/signup?x=secret").bodyAsText(), "/theme?set=light&amp;next=https%3A%2F%2Faccount.example%2Fsignup\"")
    }

    @Test fun `the error pages 403, 404, 429 and 500 keep the shared chrome`() = Fixture().run {
        val pages = listOf(
            client.form("/submit", "email=a"), // 403: no CSRF token
            client.get("/missing") { asHost() },
            client.get("/limited") { asHost() },
            client.get("/boom") { asHost() },
        )
        assertEquals(listOf(403, 404, 429, 500), pages.map { it.status.value })
        pages.forEach { assertSharedChrome(it.bodyAsText(), "status ${it.status.value}") }
        val dark = client.get("/missing") { asHost(); header(HttpHeaders.Cookie, "ps_theme=dark") }.bodyAsText()
        assertContains(dark, """<html lang="en" data-theme="dark">""")
    }

    private fun assertSharedChrome(html: String, what: String) {
        fun has(part: String) = assertTrue(part in html, "$what lacks $part")
        has("""<link href="/static/polar.css" rel="stylesheet">""")
        for (v in listOf("light", "dark", "system")) has("https://$HOST/theme?set=$v&amp;next=")
        has(">Source code<")
    }
}
