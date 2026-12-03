package net.polarsystems.web.http

import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.header
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.utils.io.writeFully
import kotlin.test.Test
import kotlin.test.assertEquals

class BodyLimitTest {
    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.token(): Pair<String, String> {
        val r = client.get("/form") { asHost() }
        return r.bodyAsText() to "$PRE_SESSION_COOKIE=${r.cookie(PRE_SESSION_COOKIE)}"
    }

    @Test fun `16384 byte form is accepted, 16385 gets 413`() = Fixture().run {
        val (t, c) = token()
        val ok = "_csrf=$t&" + "x".repeat(16384 - "_csrf=$t&".length)
        assertEquals(16384, ok.length)
        // within the limit: reaches the handler and is refused there as an unknown field (400), not 413
        assertEquals(400, client.form("/submit", ok, c).status.value)
        val big = ok + "x"
        assertEquals(413, client.form("/submit", big, c).status.value)
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.streamed(total: Int, t: String, c: String) =
        client.post("/submit") {
            asHost()
            header(HttpHeaders.Origin, "https://$HOST")
            header(HttpHeaders.Cookie, c)
            setBody(object : io.ktor.http.content.OutgoingContent.WriteChannelContent() {
                override val contentType = ContentType.Application.FormUrlEncoded
                override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                    val body = ("_csrf=$t&" + "x".repeat(total)).substring(0, total).toByteArray()
                    body.toList().chunked(1000).forEach { channel.writeFully(it.toByteArray()); channel.flush() }
                }
            })
        }

    @Test fun `streamed body without Content-Length is bounded`() = Fixture().run {
        val (t, c) = token()
        assertEquals(400, streamed(16384, t, c).status.value) // accepted by the limit, then unknown field
        assertEquals(413, streamed(16385, t, c).status.value)
    }

    @Test fun `oversized declared length is refused with 413`() = Fixture().run {
        val (t, c) = token()
        val r = client.form("/submit", "_csrf=$t&" + "x".repeat(20000), c)
        assertEquals(413, r.status.value)
    }

    @Test fun `route override raises and lowers the limit for the handler`() = Fixture().run {
        val (t, c) = token()
        fun post(path: String, n: Int) = suspend {
            client.post(path) {
                asHost()
                header(HttpHeaders.Origin, "https://$HOST")
                header(HttpHeaders.Cookie, c)
                header(CSRF_HEADER, t)
                setBody(TextContent("y".repeat(n), ContentType.Text.Plain))
            }
        }
        assertEquals("40000", post("/api", 40000)().bodyAsText())
        assertEquals(413, post("/api", 64 * 1024 + 1)().status.value)
        assertEquals("yyyyyyyyyy", post("/small", 10)().bodyAsText())
        assertEquals(413, post("/small", 11)().status.value)
    }
}
