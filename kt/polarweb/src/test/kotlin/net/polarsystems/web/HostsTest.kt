package net.polarsystems.web

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.web.config.parseConfig
import net.polarsystems.web.db.Store
import net.polarsystems.web.http.hostRoute
import net.polarsystems.webui.Site
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class HostsTest {
    private val config = parseConfig(
        """
        [hosts]
        account = "account.example"
        dash = "dash.example"
        [mail]
        from_noreply = "a@example"
        from_security = "s@example"
        account_base_url = "https://account.example"
        """.trimIndent(),
    )

    @TempDir lateinit var dir: Path
    private val store by lazy { Store.open(dir.resolve("polarweb.db")) }

    @AfterTest fun closeStore() { store.close() }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            polarweb(Deps(config, { 0L }, Translator(Resources.NAMES + Resources.WEB_NAMES), store, Keys(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32) { 3 }, ByteArray(32) { 4 }, ByteArray(32) { 5 })))
            routing {
                hostRoute(Site.ACCOUNT) { get("/who") { call.respondText("account") } }
                hostRoute(Site.DASH) { get("/who") { call.respondText("dash") } }
            }
        }
        block()
    }

    @Test fun `unknown host gets 421 with plain body`() = app {
        val r = client.get("/healthz") { header(HttpHeaders.Host, "evil.example") }
        assertEquals(HttpStatusCode(421, "Misdirected Request"), r.status)
        assertEquals("Misdirected request", r.bodyAsText())
        assertEquals(ContentType.Text.Plain, ContentType.parse(r.headers[HttpHeaders.ContentType]!!).withoutParameters())
    }

    @Test fun `malformed or non-matching hosts get 421`() = app {
        for (h in listOf("account.example:garbage", "account.example.", "[::1]:8790", "account.example:")) {
            assertEquals(421, client.get("/healthz") { header(HttpHeaders.Host, h) }.status.value, h)
        }
        assertEquals(421, client.get("/healthz") { headers.remove(HttpHeaders.Host) }.status.value)
    }

    @Test fun `host is compared lowercase with port stripped`() = app {
        val r = client.get("/who") { header(HttpHeaders.Host, "ACCOUNT.example:8443") }
        assertEquals("account", r.bodyAsText())
        assertEquals(HttpStatusCode(421, "Misdirected Request"), client.get("/who") { header(HttpHeaders.Host, "xaccount.example") }.status)
    }

    @Test fun `account route on dash host is 404 and each host reaches its own`() = app {
        assertEquals("dash", client.get("/who") { header(HttpHeaders.Host, "dash.example") }.bodyAsText())
        val r = client.get("/only-account") { header(HttpHeaders.Host, "dash.example") }
        assertEquals(HttpStatusCode.NotFound, r.status)
    }

    @Test fun `healthz returns ok on every configured host`() = app {
        for (h in listOf("account.example", "dash.example")) {
            val r = client.get("/healthz") { header(HttpHeaders.Host, h) }
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("ok", r.bodyAsText())
        }
    }
}
