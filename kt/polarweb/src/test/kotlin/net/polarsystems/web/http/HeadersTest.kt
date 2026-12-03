package net.polarsystems.web.http

import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeadersTest {
    private fun HttpResponse.assertGlobalHeaders() {
        assertEquals("max-age=63072000; includeSubDomains", headers["Strict-Transport-Security"])
        assertEquals("same-origin", headers["Cross-Origin-Opener-Policy"])
        assertEquals("same-origin", headers["Cross-Origin-Resource-Policy"])
        assertEquals("same-origin", headers["Referrer-Policy"])
        assertEquals("nosniff", headers["X-Content-Type-Options"])
        val pp = headers["Permissions-Policy"]!!
        assertContains(pp, "publickey-credentials-get=(self)")
        assertContains(pp, "publickey-credentials-create=(self)")
        assertContains(pp, "camera=()")
        assertEquals("no-store", headers[HttpHeaders.CacheControl])
        val csp = headers["Content-Security-Policy"]!!
        assertTrue(csp.startsWith("default-src 'none'; style-src 'self'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"))
    }

    @Test fun `every response carries the headers, including 404, 500 and 421`() = Fixture().run {
        for (path in listOf("/healthz", "/form", "/nope", "/boom")) {
            val r = client.get(path) { asHost() }
            r.assertGlobalHeaders()
        }
        client.get("/nope") { asHost() }.also { assertEquals(404, it.status.value); assertContains(it.bodyAsText(), "Page not found") }
        client.get("/boom") { asHost() }.also {
            assertEquals(500, it.status.value)
            val body = it.bodyAsText()
            assertFalse("secret-value-in-message" in body)
            assertContains(body, "Incident ID: ")
        }
        val misdirected = client.get("/healthz") { asHost("evil.example") }
        assertEquals(421, misdirected.status.value)
        misdirected.assertGlobalHeaders()
    }

    @Test fun `403, 413 and 429 carry the headers too`() = Fixture().run {
        val r403 = client.form("/submit", "email=a")
        assertEquals(403, r403.status.value); r403.assertGlobalHeaders()
        val (t, c) = client.get("/form") { asHost() }.let { it.bodyAsText() to "$PRE_SESSION_COOKIE=${it.cookie(PRE_SESSION_COOKIE)}" }
        val r413 = client.form("/submit", "_csrf=$t&" + "x".repeat(20000), c)
        assertEquals(413, r413.status.value); r413.assertGlobalHeaders()
        val r429 = client.get("/limited") { asHost() }
        assertEquals(429, r429.status.value); r429.assertGlobalHeaders()
        assertContains(r429.bodyAsText(), "Too many attempts")
    }

    @Test fun `permissions policy turns the extra features off`() = Fixture().run {
        val pp = client.get("/form") { asHost() }.headers["Permissions-Policy"]!!
        for (f in listOf("fullscreen", "clipboard-read", "clipboard-write", "encrypted-media", "picture-in-picture", "screen-wake-lock", "idle-detection", "xr-spatial-tracking", "browsing-topics")) assertContains(pp, "$f=()")
    }

    @Test fun `only passkey routes get script-src`() = Fixture().run {
        val pk = client.get("/passkey") { asHost() }.headers["Content-Security-Policy"]!!
        assertContains(pk, "script-src 'self'")
        assertContains(pk, "connect-src 'self'")
        assertContains(pk, "require-trusted-types-for 'script'")
        assertFalse("script-src" in client.get("/form") { asHost() }.headers["Content-Security-Policy"]!!)
    }

    @Test fun `500 incident id is logged with the exception class and no message`() {
        var id = ""
        val log = net.polarsystems.web.support.SecretCanary.capture {
            Fixture().run {
                val body = client.get("/boom") { asHost() }.bodyAsText()
                id = Regex("Incident ID: ([0-9a-f]{16})").find(body)!!.groupValues[1]
            }
        }
        assertTrue(log.lines().contains("event=incident incident=$id result=java.lang.IllegalStateException"), log)
        assertFalse("secret-value-in-message" in log)
    }
}
