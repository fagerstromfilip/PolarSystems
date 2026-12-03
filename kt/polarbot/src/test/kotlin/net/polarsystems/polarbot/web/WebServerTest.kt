package net.polarsystems.polarbot.web

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.config.WebConfig
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.visibility.FakeOAuthHttp
import net.polarsystems.polarbot.visibility.TEST_KEY
import net.polarsystems.polarbot.visibility.VisibilityService
import net.polarsystems.polarbot.visibility.testVisibility
import net.polarsystems.polarbot.visibility.tokens
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebServerTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = Translator()
    private val now = 1_800_000_000L

    private fun signed(guild: Long, expiresAt: Long, key: ByteArray = TEST_KEY) = signState(key, OAuthState(guild, 77, expiresAt))

    private class Env(val vis: VisibilityService, val oauth: OAuthRepo, val handler: CallbackHandler, val synced: MutableSet<Long>)

    private fun env(http: FakeOAuthHttp = FakeOAuthHttp(), secrets: Boolean = true): Env {
        val oauth = OAuthRepo(openTempDb(tmp))
        val synced = ConcurrentHashMap.newKeySet<Long>()
        val vis = testVisibility(secrets = if (secrets) net.polarsystems.polarbot.visibility.testSecrets() else null, http = http) {
            synced += it
            true
        }
        return Env(vis, oauth, CallbackHandler(vis, oauth, tr, 1, now = { now }), synced)
    }

    @Test
    fun callbackRejectsBadStateWithoutNetwork() = runBlocking {
        val http = FakeOAuthHttp()
        val e = env(http)
        val fresh = signed(500, now + 300)
        val expired = signed(500, now - 1)
        val tampered = signed(501, now + 300).replaceFirst("501", "500")
        val otherKey = signed(500, now + 300, ByteArray(32) { 9 })
        val cases = listOf(
            null, "", "code=abc",
            "code=abc&state=%3Cscript%3Ealert(1)%3C%2Fscript%3E",
            "code=abc&state=$expired", "code=abc&state=$tampered", "code=abc&state=$otherKey",
            // Valid state, but no code / a malformed code / a repeated parameter.
            "state=$fresh", "code=%3Cb%3E&state=$fresh", "code=a&code=b&state=$fresh",
            // The user pressed Cancel on Discord's page.
            "error=access_denied&state=$fresh",
        )
        for (q in cases) {
            val r = e.handler.handle(q)
            assertEquals(400, r.status, q)
            assertTrue(r.body.startsWith("<!DOCTYPE html>"), r.body)
            // Nothing from the request is reflected.
            for (needle in listOf("<script", "alert", "abc", "access_denied", "<b>", "500")) {
                assertFalse(needle in r.body, "$q reflected $needle: ${r.body}")
            }
        }
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "visibility-web-cancelled-title"),
            Regex("<h1>(.*)</h1>").find(e.handler.handle("error=access_denied&state=$fresh").body)!!.groupValues[1])
        assertTrue(e.oauth.authorizedGuilds().isEmpty())
        assertTrue(http.calls.isEmpty())

        // A state that was already used is refused before any network call.
        assertTrue(e.vis.consumeState(fresh.substringAfterLast('.'), now + 300, now))
        assertEquals(400, e.handler.handle("code=abc&state=$fresh").status)
        assertTrue(http.calls.isEmpty())

        // OAuth not configured: unavailable, no detail.
        val off = env(secrets = false).handler.handle("code=abc&state=$fresh")
        assertEquals(503, off.status)
        assertFalse("secret" in off.body || "oauth_key" in off.body, off.body)
    }

    @Test
    fun successfulCallbackStoresTheTokenOnceAndQueuesASync() = runBlocking {
        val http = FakeOAuthHttp(tokens(refresh = "refresh-from-discord"))
        val e = env(http)
        e.vis.markRevoked(500)
        val state = signed(500, now + 300)
        val r = e.handler.handle("code=Ab-c_1.~&state=$state")
        assertEquals(200, r.status, r.body)
        assertEquals(listOf("exchange:Ab-c_1.~"), http.calls)
        val row = e.oauth.guildOAuth(500)!!
        assertEquals(77, row.authorizedBy)
        assertEquals(now, row.updatedAt)
        assertEquals(SCOPE, row.scope)
        assertEquals("refresh-from-discord", decryptRefreshToken(TEST_KEY, 500, row.encryptedRefreshToken, row.nonce))
        assertFalse(e.vis.isRevoked(500))
        kotlinx.coroutines.withTimeout(2_000) { while (500L !in e.synced) delay(5) }
        // Replayed: refused, no second exchange.
        assertEquals(400, e.handler.handle("code=Ab-c_1.~&state=$state").status)
        assertEquals(1, http.calls.size)
    }

    @Test
    fun missingScopeAndExchangeFailureStoreNothing() = runBlocking {
        val e = env(FakeOAuthHttp(tokens(scope = "identify"), OAuthException.Http("HTTP 400: invalid_request")))
        assertEquals(400, e.handler.handle("code=a&state=${signed(500, now + 300)}").status)
        val failed = e.handler.handle("code=b&state=${signed(500, now + 200)}")
        assertEquals(502, failed.status)
        assertFalse("invalid_request" in failed.body)
        assertNull(e.oauth.guildOAuth(500))
    }

    @Test
    fun paramsParseAndRejectDuplicates() {
        assertEquals(CallbackParams(code = "a", state = "b"), parseParams("code=a&state=b&x=1"))
        assertNull(parseParams("state=a&state=b"))
        assertEquals(CallbackParams(), parseParams(""))
        assertEquals(CallbackParams(state = "a b/é"), parseParams("state=a+b%2F%C3%A9"))
        assertEquals(CallbackParams(code = "%zz%"), parseParams("code=%zz%"))
        assertTrue(validCode("AbC123_-.~"))
        assertFalse(validCode(""))
        assertFalse(validCode("a b"))
        assertFalse(validCode("a".repeat(MAX_CODE_LEN + 1)))
    }

    @Test
    fun htmlIsEscaped() {
        assertEquals("&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;", htmlEscape("""<a href="x">'&'</a>"""))
    }

    @Test
    fun everyPageIsTranslated() {
        for (name in PAGES) for (part in listOf("title", "body")) assertTrue(tr.has("visibility-web-$name-$part"), "$name-$part")
    }

    @Test
    fun serverServesOnlyTwoGetRoutesWithHeaders() {
        val e = env()
        val server = WebServer(e.handler)
        server.start(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        try {
            val base = "http://127.0.0.1:${server.address!!.port}"
            val client = HttpClient.newHttpClient()
            fun send(method: String, path: String, origin: Boolean = false): HttpResponse<String> {
                val b = HttpRequest.newBuilder(URI.create("$base$path")).method(method, HttpRequest.BodyPublishers.noBody())
                if (origin) b.header("Origin", "https://evil.example")
                return client.send(b.build(), HttpResponse.BodyHandlers.ofString())
            }

            val health = send("GET", "/healthz")
            assertEquals(200, health.statusCode())
            val h = health.headers()
            assertEquals("nosniff", h.firstValue("x-content-type-options").get())
            assertEquals("no-referrer", h.firstValue("referrer-policy").get())
            assertEquals("no-store", h.firstValue("cache-control").get())
            assertTrue("default-src 'none'" in h.firstValue("content-security-policy").get())
            assertTrue(h.firstValue("access-control-allow-origin").isEmpty)
            assertEquals("ok", health.body())

            val cb = send("GET", "/oauth/callback?state=x", origin = true)
            assertEquals(400, cb.statusCode())
            assertTrue(cb.headers().firstValue("access-control-allow-origin").isEmpty)
            assertTrue(cb.headers().firstValue("content-type").get().startsWith("text/html"))

            for (path in listOf("/", "/admin", "/oauth", "/oauth/callback/x", "/healthz/")) {
                assertEquals(404, send("GET", path).statusCode(), path)
            }
            // HEAD must not reach the callback handler (it would consume the state and exchange the code).
            val head = send("HEAD", "/oauth/callback?code=a&state=${signed(500, now + 300)}")
            assertEquals(405, head.statusCode())
            assertEquals("GET", head.headers().firstValue("allow").get())
            assertEquals(200, send("HEAD", "/healthz").statusCode())
            for (path in listOf("/healthz", "/oauth/callback")) {
                val r = send("POST", path)
                assertEquals(405, r.statusCode(), path)
                assertEquals("DENY", r.headers().firstValue("x-frame-options").get())
            }
        } finally {
            server.stop()
        }
    }

    private val sharedCsp = "default-src 'none'; style-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
    private val sourceLink = "<a href=\"https://github.com/fagerstromfilip/PolarSystems\">Source code</a>"

    @Test
    fun themeCookieSetsDataThemeAndAccountBaseFollowsTheBotHost() = runBlocking {
        val server = WebServer(env().handler, status = { snapshot }, now = { now })
        assertTrue("<html lang=\"en\" data-theme=\"dark\">" in server.respond("GET", "/status", null, "a=b; ps_theme=dark").body)
        assertTrue("aria-current=\"true\">Dark<" in server.respond("GET", "/nope", null, "ps_theme=dark").body)
        assertFalse("data-theme" in server.respond("GET", "/status", null, "ps_theme=evil\"><script>").body)
        assertEquals("https://account-testing.example.net", accountBaseOf("https://bot-testing.example.net/"))
        assertNull(accountBaseOf("https://example.org"))
        assertNull(accountBaseOf("http://bot.polarsystems.net"))
    }

    @Test
    fun cssIsServedFromTheClasspathWithDayLongCachingAndPagesUseTheSharedLook() {
        val e = env()
        val server = WebServer(e.handler, status = { snapshot }, now = { now })
        server.start(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        try {
            val base = "http://127.0.0.1:${server.address!!.port}"
            val client = HttpClient.newHttpClient()
            fun send(method: String, path: String): HttpResponse<String> =
                client.send(HttpRequest.newBuilder(URI.create("$base$path")).method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())

            val css = send("GET", "/static/polar.css")
            assertEquals(200, css.statusCode())
            assertTrue(css.headers().firstValue("content-type").get().startsWith("text/css"))
            assertEquals("public, max-age=86400", css.headers().firstValue("cache-control").get())
            assertTrue(css.body().contains(".site-header"))
            assertEquals(sharedCsp, css.headers().firstValue("content-security-policy").get())
            assertEquals(200, send("HEAD", "/static/polar.css").statusCode())
            assertEquals(405, send("POST", "/static/polar.css").statusCode())
            assertEquals(404, send("GET", "/static/other.css").statusCode())

            for (path in listOf("/status", "/oauth/callback?state=x", "/nope")) {
                val r = send("GET", path)
                assertEquals(sharedCsp, r.headers().firstValue("content-security-policy").get(), path)
                assertTrue("<link href=\"/static/polar.css\" rel=\"stylesheet\">" in r.body(), path)
                for (v in listOf("light", "dark", "system")) assertTrue("https://account.polarsystems.net/theme?set=$v&amp;next=https%3A%2F%2Fbot.polarsystems.net%2Fstatus\"" in r.body(), "$path $v")
                assertFalse("data-theme" in r.body(), path)
                assertTrue(sourceLink in r.body(), path)
                for (p in listOf("privacy", "terms", "cookies")) assertTrue("<a href=\"https://polarsystems.net/$p\">" in r.body(), "$path $p")
                assertTrue("<main id=\"main\">" in r.body() && "skip-link" in r.body(), path)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun slowCallbackTimesOut() = runBlocking {
        val e = env()
        val slow = object : OAuthHttp {
            override suspend fun exchangeCode(clientId: Long, clientSecret: String, publicUrl: String, code: String): TokenResponse {
                delay(5_000)
                error("unreachable")
            }
            override suspend fun refresh(clientId: Long, clientSecret: String, refreshToken: String) = error("unused")
        }
        val vis = testVisibility(http = slow)
        val server = WebServer(CallbackHandler(vis, e.oauth, tr, 1, now = { now }), timeoutMs = 100)
        val r = server.respond("GET", "/oauth/callback", "code=a&state=${signed(500, now + 300)}")
        assertEquals(504, r.status)
    }

    // ---- /status ----

    private val snapshot = StatusSnapshot("0.6.0-dev", "testing", startedAt = now - 3 * 86_400 - 4 * 3_600 - 5, guilds = 7, gatewayPingMs = 42)

    @Test
    fun statusJsonAndPageShowOnlyTheFixedFields() {
        val json = Json.parseToJsonElement(statusJson(snapshot, now)).jsonObject
        assertEquals(setOf("version", "channel", "uptimeSecs", "guilds", "gatewayPingMs", "startedAt"), json.keys)
        assertEquals("0.6.0-dev", json["version"]!!.jsonPrimitive.content)
        assertEquals("testing", json["channel"]!!.jsonPrimitive.content)
        assertEquals(3L * 86_400 + 4 * 3_600 + 5, json["uptimeSecs"]!!.jsonPrimitive.long)
        assertEquals(7, json["guilds"]!!.jsonPrimitive.int)
        assertEquals(42, json["gatewayPingMs"]!!.jsonPrimitive.int)
        assertEquals(java.time.Instant.ofEpochSecond(snapshot.startedAt).toString(), json["startedAt"]!!.jsonPrimitive.content)
        // No ping measured yet: null, not -1; an odd version is escaped.
        val odd = Json.parseToJsonElement(statusJson(snapshot.copy(version = "a\"b\\c\n", gatewayPingMs = null), now)).jsonObject
        assertEquals("a\"b\\c\n", odd["version"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, odd["gatewayPingMs"])
        val html = statusHtml(snapshot, now)
        assertTrue(html.startsWith("<!DOCTYPE html>") && "PolarBot status" in html && "3 d 4 h" in html && "0.6.0-dev" in html && ">7<" in html && "42 ms" in html, html)
        assertFalse("<script" in html || "style=" in html || "onclick" in html, "no script and no style: the CSP forbids them")
        assertEquals("0 s", humanUptime(-5))
        assertEquals("7 s", humanUptime(7))
        assertEquals("5 min 2 s", humanUptime(302))
        assertEquals("1 d", humanUptime(86_400))
    }

    @Test
    fun statusIsServedOnAnEphemeralPortWithTheSameHeadersAndShortCaching() {
        val e = env(secrets = false) // no OAuth credentials: /status still works, the callback answers 503
        val server = WebServer(e.handler, status = { snapshot }, now = { now })
        server.start(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        try {
            val base = "http://127.0.0.1:${server.address!!.port}"
            val client = HttpClient.newHttpClient()
            fun send(method: String, path: String): HttpResponse<String> =
                client.send(HttpRequest.newBuilder(URI.create("$base$path")).method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())

            for (path in listOf("/status", "/status.json")) {
                val r = send("GET", path)
                assertEquals(200, r.statusCode(), path)
                val h = r.headers()
                assertEquals("max-age=30", h.firstValue("cache-control").get(), path)
                assertEquals("nosniff", h.firstValue("x-content-type-options").get())
                assertEquals("DENY", h.firstValue("x-frame-options").get())
                assertEquals("no-referrer", h.firstValue("referrer-policy").get())
                assertTrue("default-src 'none'" in h.firstValue("content-security-policy").get())
                assertTrue(h.firstValue("access-control-allow-origin").isEmpty)
                // HEAD: the same headers, no body, no side effects.
                val head = send("HEAD", path)
                assertEquals(200, head.statusCode(), path)
                assertEquals("", head.body())
                assertEquals("max-age=30", head.headers().firstValue("cache-control").get())
                assertEquals(h.firstValue("content-type").get(), head.headers().firstValue("content-type").get())
                // Other methods and sub-paths.
                val post = send("POST", path)
                assertEquals(405, post.statusCode(), path)
                assertEquals("GET,HEAD", post.headers().firstValue("allow").get())
                assertEquals(404, send("GET", "$path/").statusCode())
            }
            val page = send("GET", "/status")
            assertTrue(page.headers().firstValue("content-type").get().startsWith("text/html"))
            val json = send("GET", "/status.json")
            assertTrue(json.headers().firstValue("content-type").get().startsWith("application/json"))
            assertEquals(7, Json.parseToJsonElement(json.body()).jsonObject["guilds"]!!.jsonPrimitive.int)
            // Nothing personal or named: no guild name, user id or token-like text in anything served.
            for (body in listOf(page.body(), json.body())) {
                for (needle in listOf("Lounge", "token", "secret", "oauth", "@", "http://", "snowflake")) assertFalse(needle in body, "$needle in $body")
            }
            // The other routes are as before: healthz, and the callback is unavailable without credentials (503, nothing reflected).
            assertEquals("ok", send("GET", "/healthz").body())
            val cb = send("GET", "/oauth/callback?code=abc&state=zzz")
            assertEquals(503, cb.statusCode())
            assertFalse("abc" in cb.body() || "zzz" in cb.body())
            assertEquals("no-store", cb.headers().firstValue("cache-control").get())
        } finally {
            server.stop()
        }
    }

    @Test
    fun withoutAStatusSourceTheStatusPathsAreNotFoundAndAFailingSourceToo() = runBlocking {
        val e = env()
        assertEquals(404, WebServer(e.handler).respond("GET", "/status", null).status)
        assertEquals(404, WebServer(e.handler).respond("GET", "/status.json", null).status)
        assertEquals(404, WebServer(e.handler, status = { error("jda gone") }).respond("GET", "/status.json", null).status)
        // Status requests ignore the query string and never reach the callback.
        assertEquals(200, WebServer(e.handler, status = { snapshot }, now = { now }).respond("GET", "/status", "code=a&state=b").status)
    }

    @Test
    fun theWebServerRunsWithOAuthCredentialsOrAWebSection() {
        assertTrue(webServerWanted(true, WebConfig()))
        assertTrue(webServerWanted(false, WebConfig(configured = true)))
        assertFalse(webServerWanted(false, WebConfig()))
    }
}
