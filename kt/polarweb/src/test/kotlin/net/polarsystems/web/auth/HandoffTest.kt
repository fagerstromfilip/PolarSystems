package net.polarsystems.web.auth

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.Keys
import net.polarsystems.web.db.Accounts
import net.polarsystems.web.db.Sessions
import net.polarsystems.web.db.Store
import net.polarsystems.web.http.asHost
import net.polarsystems.web.http.cookie
import net.polarsystems.web.http.testConfig
import net.polarsystems.web.polarweb
import net.polarsystems.webui.Site
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val NONCE = "browser-nonce-1"

class HandoffTest {
    private val store = Store.open(Files.createTempDirectory("polarweb-handoff").resolve("polarweb.db"))
    private var now = 1_000_000_000L
    private val sessions = SessionService(Sessions(store), { now })
    private val handoff = Handoff(Sessions(store), { now })
    private val acct = ByteArray(16) { 1 }

    init {
        Accounts(store).insert(acct, "a@example", "a@example", "A", now)
        Accounts(store).acceptTerms(acct, net.polarsystems.web.account.TERMS_VERSION, now)
    }

    @AfterTest fun close() = store.close()

    @Test fun `two concurrent redeems of one code give exactly one result`() {
        val signin = sessions.startSignin(acct, "x", "y", Site.ACCOUNT).signinId
        repeat(20) {
            val code = handoff.issue(signin, sha256(NONCE))
            val latch = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            val results = (1..2).map { pool.submit<SigninId?> { latch.await(); handoff.redeem(code, NONCE) } }
            latch.countDown()
            val got = results.map { it.get(10, TimeUnit.SECONDS) }
            pool.shutdown()
            assertEquals(1, got.count { it != null })
            assertEquals(signin, got.single { it != null })
        }
    }

    @Test fun `an expired code gives null, a code at 60 s still works`() {
        val signin = sessions.startSignin(acct, "x", "y", Site.ACCOUNT).signinId
        val code = handoff.issue(signin, sha256(NONCE))
        now += HANDOFF_TTL_MS
        assertNull(handoff.redeem(code, NONCE))
        val code2 = handoff.issue(signin, sha256(NONCE))
        now += HANDOFF_TTL_MS - 1
        assertEquals(signin, handoff.redeem(code2, NONCE))
        assertNull(handoff.redeem(code2, NONCE))
        assertNull(handoff.redeem(null, NONCE))
        assertNull(handoff.redeem("nope", NONCE))
    }

    @Test fun `a code of an ended sign-in gives null`() {
        val signin = sessions.startSignin(acct, "x", "y", Site.ACCOUNT).signinId
        val code = handoff.issue(signin, sha256(NONCE))
        sessions.end(signin)
        assertNull(handoff.redeem(code, NONCE))
    }

    private fun app(block: suspend io.ktor.server.testing.ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            polarweb(Deps(testConfig, { now }, Translator(Resources.NAMES + Resources.WEB_NAMES), store, Keys(ByteArray(32) { 7 }, ByteArray(32) { 8 }, ByteArray(32) { 9 }, ByteArray(32) { 4 }, ByteArray(32) { 5 }), sessions = sessions, handoff = handoff))
        }
        block()
    }

    @Test fun `full flow from dash to account and back sets the dash cookie`() = app {
        val noFollow = createClient { followRedirects = false }
        val s = sessions.startSignin(acct, "x", "y", Site.ACCOUNT)

        val r1 = noFollow.get("/") { asHost("dash.example") }
        assertEquals(HttpStatusCode.Found, r1.status)
        assertEquals("https://account.example/handoff?next=%2F", r1.headers[HttpHeaders.Location])

        // Account bounces a request with no nonce through the dash, which sets the nonce cookie in this browser.
        val bounce = noFollow.get("/handoff?next=/servers") { asHost(); header(HttpHeaders.Cookie, "$ACCOUNT_COOKIE=${s.token}") }
        assertEquals("https://dash.example/handoff/start?next=%2Fservers", bounce.headers[HttpHeaders.Location])
        val start = noFollow.get("/handoff/start?next=/servers") { asHost("dash.example") }
        val nonce = start.cookie(HANDOFF_COOKIE)!!
        val setNonce = start.headers.getAll(HttpHeaders.SetCookie)!!.single()
        for (attr in listOf("Secure", "HttpOnly", "Path=/", "SameSite=Lax", "Max-Age=120")) assertTrue(attr in setNonce, "$attr in $setNonce")
        val back = start.headers[HttpHeaders.Location]!!
        assertTrue(back.startsWith("https://account.example/handoff?next=%2Fservers&h="), back)
        val h = back.substringAfter("&h=")

        val r2 = noFollow.get("/handoff?next=/servers&h=$h") { asHost(); header(HttpHeaders.Cookie, "$ACCOUNT_COOKIE=${s.token}") }
        val loc = r2.headers[HttpHeaders.Location]!!
        assertTrue(loc.startsWith("https://dash.example/handoff/redeem?code="), loc)
        assertTrue(loc.endsWith("&next=%2Fservers"), loc)
        val code = loc.substringAfter("code=").substringBefore("&")

        // Another browser (no nonce cookie, or another one) cannot redeem it, and that does not use the code up.
        val stranger = noFollow.get("/handoff/redeem?code=$code&next=/servers") { asHost("dash.example") }
        assertEquals("/", stranger.headers[HttpHeaders.Location])
        assertNull(stranger.cookie(DASH_COOKIE))
        val other = noFollow.get("/handoff/redeem?code=$code&next=/servers") { asHost("dash.example"); header(HttpHeaders.Cookie, "$HANDOFF_COOKIE=someone-elses-nonce") }
        assertNull(other.cookie(DASH_COOKIE))

        val r3 = noFollow.get("/handoff/redeem?code=$code&next=/servers") { asHost("dash.example"); header(HttpHeaders.Cookie, "$HANDOFF_COOKIE=$nonce") }
        assertEquals("/servers", r3.headers[HttpHeaders.Location])
        val set = r3.headers.getAll(HttpHeaders.SetCookie)!!.first { it.startsWith("$DASH_COOKIE=") }
        assertTrue(set.startsWith("$DASH_COOKIE="), set)
        for (attr in listOf("Secure", "HttpOnly", "Path=/", "SameSite=Lax", "Max-Age=2592000")) assertTrue(attr in set, "$attr in $set")
        assertTrue("x-enc" !in set, set)
        val dashToken = r3.cookie(DASH_COOKIE)!!
        assertNotNull(sessions.resolve(dashToken, Site.DASH))

        // single use
        val again = noFollow.get("/handoff/redeem?code=$code") { asHost("dash.example"); header(HttpHeaders.Cookie, "$HANDOFF_COOKIE=$nonce") }
        assertEquals("/", again.headers[HttpHeaders.Location])
        assertNull(again.cookie(DASH_COOKIE))

        // dash home now works with the cookie
        assertEquals(HttpStatusCode.OK, noFollow.get("/") { asHost("dash.example"); header(HttpHeaders.Cookie, "$DASH_COOKIE=$dashToken") }.status)

        // ending the sign-in ends dash too
        sessions.end(s.signinId)
        assertEquals(HttpStatusCode.Found, noFollow.get("/") { asHost("dash.example"); header(HttpHeaders.Cookie, "$DASH_COOKIE=$dashToken") }.status)
    }

    @Test fun `next with double slash lands on root`() = app {
        val noFollow = createClient { followRedirects = false }
        val s = sessions.startSignin(acct, "x", "y", Site.ACCOUNT)
        val h = b64url.encodeToString(sha256(NONCE))
        val r = noFollow.get("/handoff?next=//evil&h=$h") { asHost(); header(HttpHeaders.Cookie, "$ACCOUNT_COOKIE=${s.token}") }
        val loc = r.headers[HttpHeaders.Location]!!
        assertTrue(loc.endsWith("&next=%2F"), loc)
        val code = loc.substringAfter("code=").substringBefore("&")
        val r2 = noFollow.get("/handoff/redeem?code=$code&next=//evil") { asHost("dash.example"); header(HttpHeaders.Cookie, "$HANDOFF_COOKIE=$NONCE") }
        assertEquals("/", r2.headers[HttpHeaders.Location])
    }

    @Test fun `handoff without an account session issues no code, and a forged Host does not change the target`() = app {
        val noFollow = createClient { followRedirects = false }
        val r = noFollow.get("/handoff?next=/servers") { asHost() }
        assertEquals("/", r.headers[HttpHeaders.Location])
        val r1 = noFollow.get("/") { asHost("dash.example") }
        assertTrue(r1.headers[HttpHeaders.Location]!!.startsWith("https://account.example/"))
        // the dash host does not serve the account route and vice versa
        assertEquals(HttpStatusCode.NotFound, noFollow.get("/handoff") { asHost("dash.example") }.status)
        assertEquals(HttpStatusCode.NotFound, noFollow.get("/handoff/redeem") { asHost() }.status)
    }
}
