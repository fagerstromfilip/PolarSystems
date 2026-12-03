package net.polarsystems.web.http

import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.client.statement.bodyAsText
import io.ktor.server.application.ApplicationCall
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CsrfTest {
    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.session(): Pair<String, String> {
        val r = client.get("/form") { asHost() }
        return r.bodyAsText() to "$PRE_SESSION_COOKIE=${r.cookie(PRE_SESSION_COOKIE)}"
    }

    @Test fun `pre-session cookie is hardened`() = Fixture().run {
        val r = client.get("/form") { asHost() }
        val line = r.headers.getAll("Set-Cookie")!!.single { it.startsWith("$PRE_SESSION_COOKIE=") }
        for (a in listOf("Secure", "HttpOnly", "Path=/", "SameSite=Lax")) assertContains(line, a)
    }

    @Test fun `valid token and origin passes`() = Fixture().run {
        val (t, c) = session()
        val r = client.form("/submit", "_csrf=$t&email=a%40b.c&name=Ann+B", c)
        assertEquals(200, r.status.value)
        assertEquals("{email=a@b.c, name=Ann B}", r.bodyAsText())
    }

    @Test fun `missing token, bad Sec-Fetch-Site, bad or missing Origin are 403`() = Fixture().run {
        val (t, c) = session()
        assertEquals(403, client.form("/submit", "email=a", c).status.value)
        assertEquals(403, client.form("/submit", "_csrf=$t", c) { header("Sec-Fetch-Site", "cross-site") }.status.value)
        assertEquals(403, client.form("/submit", "_csrf=$t", c, origin = "https://evil.example").status.value)
        assertEquals(403, client.form("/submit", "_csrf=$t", c, origin = null).status.value)
        assertEquals(403, client.form("/submit", "_csrf=$t", c, origin = "https://$HOST.evil.example").status.value)
        assertEquals(200, client.form("/submit", "_csrf=$t", c) { header("Sec-Fetch-Site", "same-origin") }.status.value)
    }

    @Test fun `expired token gets the form expired page without echoing fields`() = Fixture().run {
        val (_, c) = session()
        val r = client.form("/submit", "_csrf=stale&email=hunter2%40example.org", c)
        val body = r.bodyAsText()
        assertEquals(403, r.status.value)
        assertContains(body, "This form expired. Go back, reload the page and try again.")
        assertFalse("hunter2" in body)
            }

    @Test fun `token without any cookie is refused, and a token for session A fails for B`() = Fixture().run {
        val (tA, cA) = session()
        val (_, cB) = session()
        assertTrue(cA != cB)
        assertEquals(403, client.form("/submit", "_csrf=$tA", cB).status.value)
        assertEquals(403, client.form("/submit", "_csrf=$tA", null).status.value)
        assertEquals(200, client.form("/submit", "_csrf=$tA", cA).status.value)
    }

    @Test fun `malformed pre-session cookie is ignored`() = Fixture().run {
        val (t, _) = session()
        assertEquals(403, client.form("/submit", "_csrf=$t", "$PRE_SESSION_COOKIE=short").status.value)
    }

    @Test fun `GET and HEAD never need a token`() = Fixture().run {
        assertEquals(200, client.get("/form") { asHost() }.status.value)
        assertEquals(405, client.head("/form") { asHost() }.status.value)
    }

    @Test fun `X-CSRF-Token header wins over the form field`() = Fixture().run {
        val (t, c) = session()
        assertEquals(200, client.form("/submit", "_csrf=stale", c) { header(CSRF_HEADER, t) }.status.value)
        assertEquals(403, client.form("/submit", "_csrf=$t", c) { header(CSRF_HEADER, "stale") }.status.value)
    }

    @Test fun `Origin null is refused even when same-origin is claimed`() = Fixture().run {
        val (t, c) = session()
        assertEquals(403, client.form("/submit", "_csrf=$t", c, origin = "null") { header("Sec-Fetch-Site", "same-origin") }.status.value)
        assertEquals(403, client.form("/submit", "_csrf=$t", c, origin = "null").status.value)
    }

    @Test fun `cookies are raw encoded and hardened`() = Fixture().run {
        val line = client.get("/form") { asHost() }.headers.getAll("Set-Cookie")!!.single()
        assertFalse("x-enc" in line, line)
        for (a in listOf("__Host-ps_pre=", "Secure", "HttpOnly", "Path=/", "SameSite=Lax")) assertContains(line, a)
        assertFalse("Domain" in line, line)
    }

    @Test fun `favicon is 204`() = Fixture().run {
        assertEquals(204, client.get("/favicon.ico") { asHost() }.status.value)
    }

    @Test fun `malformed Content-Type is 400`() = Fixture().run {
        val (t, c) = session()
        val r = client.post("/submit") {
            asHost()
            header(HttpHeaders.Origin, "https://$HOST")
            header(HttpHeaders.Cookie, c)
            header(CSRF_HEADER, t)
            setBody(object : io.ktor.http.content.OutgoingContent.ByteArrayContent() {
                override fun bytes() = "a=1".toByteArray()
                override val headers get() = io.ktor.http.headersOf(HttpHeaders.ContentType, "bad/")
            })
        }
        assertEquals(400, r.status.value)
    }

    @Test fun `a 403 is answered before the handler runs and unknown hosts stay 421`() {
        val f = Fixture()
        f.run {
            client.form("/submit", "email=a", null)
            assertFalse(f.handlerRan)
            assertEquals(421, client.form("/submit", "x=1") { header("Host", "evil.example") }.status.value)
            assertFalse(f.handlerRan)
        }
    }

    @Test fun `unknown, duplicate and over-long fields are 400`() = Fixture().run {
        val (t, c) = session()
        assertEquals(400, client.form("/submit", "_csrf=$t&admin=1", c).status.value)
        assertEquals(400, client.form("/submit", "_csrf=$t&email=a&email=b", c).status.value)
        assertEquals(400, client.form("/submit", "_csrf=$t&name=" + "x".repeat(11), c).status.value)
        assertEquals(400, client.form("/submit", "_csrf=$t&name=%zz", c).status.value)
        assertEquals(403, client.form("/submit", "_csrf=$t&_csrf=$t", c).status.value)
    }

    @Test fun `a session binding replaces the pre-session cookie`() {
        val binding = CsrfBinding { call: ApplicationCall -> call.request.headers["X-Test-Session"]?.toByteArray() }
        Fixture(binding).run {
            val a = client.get("/form") { asHost(); header("X-Test-Session", "aaa") }.bodyAsText()
            val b = client.get("/form") { asHost(); header("X-Test-Session", "bbb") }.bodyAsText()
            assertTrue(a != b)
            assertEquals(200, client.form("/submit", "_csrf=$a") { header("X-Test-Session", "aaa") }.status.value)
            assertEquals(403, client.form("/submit", "_csrf=$a") { header("X-Test-Session", "bbb") }.status.value)
        }
    }
}
