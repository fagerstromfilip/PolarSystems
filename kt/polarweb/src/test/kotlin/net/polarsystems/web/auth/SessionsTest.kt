package net.polarsystems.web.auth

import net.polarsystems.web.db.Accounts
import net.polarsystems.web.db.Sessions
import net.polarsystems.web.db.Store
import net.polarsystems.webui.Site
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionsTest {
    private val store = Store.open(Files.createTempDirectory("polarweb-sessions").resolve("polarweb.db"))
    var now = 1_000_000_000L
    val sessions = SessionService(Sessions(store), { now })
    val acct = ByteArray(16) { 1 }

    init {
        Accounts(store).insert(acct, "a@example", "a@example", "A", now)
    }

    @AfterTest fun close() = store.close()

    private fun start(site: Site = Site.ACCOUNT) = sessions.startSignin(acct, "Firefox on Linux", "203.0.113.0", site)

    @Test fun `idle at 12 h is fine, at 12 h + 1 ms is not`() {
        val s = start()
        now += IDLE_MS
        assertNotNull(sessions.resolve(s.token, Site.ACCOUNT))
        now += IDLE_MS + 1 // last-seen was refreshed at +12 h
        assertNull(sessions.resolve(s.token, Site.ACCOUNT))
    }

    @Test fun `idle limit counts from the last use`() {
        val s = start()
        val t0 = now
        now = t0 + IDLE_MS + 1
        assertNull(sessions.resolve(s.token, Site.ACCOUNT))
    }

    @Test fun `total 30 days plus 1 ms ends a busy session`() {
        val s = start()
        val t0 = now
        while (now < t0 + TOTAL_MS) {
            now = minOf(now + 6 * 3_600_000L, t0 + TOTAL_MS)
            assertNotNull(sessions.resolve(s.token, Site.ACCOUNT))
        }
        now = t0 + TOTAL_MS + 1
        assertNull(sessions.resolve(s.token, Site.ACCOUNT))
    }

    @Test fun `rotating does not extend the 30 day cap`() {
        val s = start()
        val t0 = now
        var token = s.token
        while (now < t0 + 20 * 86_400_000L) {
            now += 6 * 3_600_000L
            val p = assertNotNull(sessions.resolve(token, Site.ACCOUNT))
            token = sessions.rotate(p, Site.ACCOUNT)
        }
        assertNull(sessions.resolve(s.token, Site.ACCOUNT))
        while (now < t0 + TOTAL_MS) {
            now = minOf(now + 6 * 3_600_000L, t0 + TOTAL_MS)
            assertNotNull(sessions.resolve(token, Site.ACCOUNT))
        }
        now = t0 + TOTAL_MS + 1
        assertNull(sessions.resolve(token, Site.ACCOUNT))
    }

    @Test fun `last-seen is written at most once a minute`() {
        val s = start()
        val t0 = now
        now = t0 + 30_000
        sessions.resolve(s.token, Site.ACCOUNT)
        assertEquals(t0, sessions.list(acct).single().lastSeenAt)
        now = t0 + 60_000
        sessions.resolve(s.token, Site.ACCOUNT)
        assertEquals(t0 + 60_000, sessions.list(acct).single().lastSeenAt)
    }

    @Test fun `endAllExcept keeps exactly one sign-in`() {
        val a = start()
        val b = start()
        val c = start()
        sessions.endAllExcept(acct, b.signinId)
        assertEquals(listOf(b.signinId), sessions.list(acct).map { it.id })
        assertNull(sessions.resolve(a.token, Site.ACCOUNT))
        assertNull(sessions.resolve(c.token, Site.ACCOUNT))
        assertNotNull(sessions.resolve(b.token, Site.ACCOUNT))
    }

    @Test fun `ending a sign-in kills its account and dash sessions`() {
        val s = start()
        val dash = assertNotNull(sessions.attach(s.signinId, Site.DASH))
        assertNotNull(sessions.resolve(dash, Site.DASH))
        sessions.end(s.signinId)
        assertNull(sessions.resolve(s.token, Site.ACCOUNT))
        assertNull(sessions.resolve(dash, Site.DASH))
        assertNull(sessions.attach(s.signinId, Site.DASH))
        assertTrue(sessions.list(acct).isEmpty())
    }

    @Test fun `a token for one site does not resolve for the other`() {
        val s = start()
        assertNull(sessions.resolve(s.token, Site.DASH))
        val dash = assertNotNull(sessions.attach(s.signinId, Site.DASH))
        assertNull(sessions.resolve(dash, Site.ACCOUNT))
    }

    @Test fun `only the hash is stored and junk tokens do not resolve`() {
        val s = start()
        val raw = store.read { c ->
            c.prepareStatement("SELECT token_hash FROM sessions").use { it.executeQuery().use { rs -> rs.next(); rs.getBytes(1) } }
        }
        assertTrue(raw.contentEquals(sha256(s.token)))
        assertNull(sessions.resolve(null, Site.ACCOUNT))
        assertNull(sessions.resolve("x".repeat(500), Site.ACCOUNT))
    }

    @Test fun `step-up is recorded and the owner flag read`() {
        val s = start()
        val p = assertNotNull(sessions.resolve(s.token, Site.ACCOUNT))
        assertNull(p.stepUpAt)
        assertEquals(false, p.isOwner)
        sessions.markStepUp(p, strong = true)
        assertEquals(now, sessions.resolve(s.token, Site.ACCOUNT)!!.stepUpAt)
    }

    @Test fun `device labels`() {
        assertEquals("Firefox on Linux", deviceLabel("Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0"))
        assertEquals("Safari on iPhone", deviceLabel("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"))
        assertEquals("Chrome on Windows", deviceLabel("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"))
        assertEquals("Edge on Windows", deviceLabel("Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/120.0 Safari/537.36 Edg/120.0"))
        assertEquals("Unknown browser", deviceLabel(null))
        assertEquals("Unknown browser", deviceLabel("curl/8.0"))
    }
}
