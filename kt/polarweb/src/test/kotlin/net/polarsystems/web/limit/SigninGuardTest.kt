package net.polarsystems.web.limit

import net.polarsystems.web.db.Accounts
import net.polarsystems.web.db.Store
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SigninGuardTest {
    private val path: Path = Files.createTempDirectory("polarweb-limit").resolve("polarweb.db")
    private val store = Store.open(path)
    private var now = 1_000_000_000L
    private val key = ByteArray(32) { 5 }
    private val guard = SigninGuard(store, { now }, key)
    private val a = ByteArray(16) { 1 }
    private val b = ByteArray(16) { 2 }

    init {
        val accounts = Accounts(store)
        accounts.insert(a, "a@example", "a@example", "A", now)
        accounts.insert(b, "b@example", "b@example", "B", now)
    }

    @AfterTest fun close() = store.close()

    private fun failUntrusted(n: Int, g: SigninGuard = guard) = repeat(n) { g.recordFailure(a, null) }
    private fun trustedCookie(account: ByteArray = a) = guard.recordSuccess(account, null)
    private fun trusted(cookie: String, account: ByteArray = a) =
        (guard.check(account, cookie) as GuardDecision.Proceed).trustedDevice

    @Test fun `5 untrusted failures lock for 60 s, then 120, capped at 3600`() {
        failUntrusted(4)
        assertEquals(GuardDecision.Proceed(null), guard.check(a, null))
        failUntrusted(1)
        assertEquals(GuardDecision.Refuse(60), guard.check(a, null))
        now += 60_000
        assertEquals(GuardDecision.Proceed(null), guard.check(a, null))
        failUntrusted(1)
        assertEquals(GuardDecision.Refuse(120), guard.check(a, null))
        now += 120_000
        failUntrusted(1)
        assertEquals(GuardDecision.Refuse(240), guard.check(a, null))
        repeat(10) { now += 4_000_000; failUntrusted(1) }
        assertEquals(GuardDecision.Refuse(3600), guard.check(a, null))
        now += 1_000
        assertEquals(GuardDecision.Refuse(3599), guard.check(a, null))
    }

    @Test fun `a valid device cookie still proceeds while the untrusted path is locked`() {
        val cookie = trustedCookie()
        failUntrusted(5)
        assertEquals(GuardDecision.Refuse(60), guard.check(a, null))
        val d = trusted(cookie)
        assertNotNull(d)
        // a success on the untrusted path does not reset the counter; a trusted one does
        now += 60_000
        guard.recordSuccess(a, null)
        failUntrusted(1)
        assertEquals(GuardDecision.Refuse(120), guard.check(a, null))
        guard.recordSuccess(a, d)
        assertEquals(GuardDecision.Proceed(null), guard.check(a, null))
    }

    @Test fun `the untrusted counter resets after 24 hours without failures`() {
        failUntrusted(4)
        now += 24 * 3_600_000L + 1
        failUntrusted(1)
        assertEquals(GuardDecision.Proceed(null), guard.check(a, null))
        failUntrusted(4)
        assertEquals(GuardDecision.Refuse(60), guard.check(a, null))
    }

    @Test fun `a device cookie for account A gives no trust for account B`() {
        val cookie = trustedCookie(a)
        assertNotNull(trusted(cookie, a))
        assertEquals(null, trusted(cookie, b))
    }

    @Test fun `a forged MAC or malformed cookie is treated as no cookie`() {
        val raw = Base64.getUrlDecoder().decode(trustedCookie())
        raw[39] = (raw[39].toInt() xor 1).toByte()
        val forged = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        assertEquals(null, trusted(forged))
        assertEquals(null, trusted("not base64 !!"))
        assertEquals(null, trusted(""))
        // same id and tag, but signed with another key
        val other = SigninGuard(store, { now }, ByteArray(32) { 6 })
        assertEquals(null, (other.check(a, trustedCookie()) as GuardDecision.Proceed).trustedDevice)
    }

    @Test fun `a valid MAC for an unknown device is not trusted`() {
        val cookie = trustedCookie()
        store.tx { it.createStatement().executeUpdate("DELETE FROM devices") }
        assertEquals(null, trusted(cookie))
        assertEquals(GuardDecision.Proceed(null), guard.check(a, cookie)) // a deleted device is the untrusted path, no exception
    }

    @Test fun `device failures are forgotten 24 hours after the last one`() {
        val c = trustedCookie(); val d = trusted(c)
        repeat(9) { guard.recordFailure(a, d) }
        now += 23 * 3_600_000L
        guard.recordFailure(a, d) // 10th within 24 h of the previous one: locks
        assertEquals(GuardDecision.Refuse(900), guard.check(a, c))
        now += 901_000 + 24 * 3_600_000L
        guard.recordFailure(a, d) // everything older than 24 h was forgotten: this is failure 1
        assertEquals(d, trusted(c))
        repeat(8) { guard.recordFailure(a, d) }
        assertEquals(d, trusted(c))
        guard.recordFailure(a, d)
        assertEquals(GuardDecision.Refuse(900), guard.check(a, c))
    }

    @Test fun `at most 20 devices per account, the least recently used is dropped`() {
        val first = trustedCookie()
        repeat(24) { now += 1_000; trustedCookie() }
        assertEquals(20, store.read { c -> c.createStatement().executeQuery("SELECT count(*) FROM devices WHERE account_id = x'01010101010101010101010101010101'").use { it.next(); it.getInt(1) } })
        assertEquals(null, trusted(first))
    }

    @Test fun `10 failures on device D lock D only for 15 minutes`() {
        val c1 = trustedCookie(); val c2 = trustedCookie()
        val d1 = trusted(c1)
        repeat(9) { guard.recordFailure(a, d1) }
        assertEquals(d1, trusted(c1))
        guard.recordFailure(a, d1)
        assertEquals(GuardDecision.Refuse(900), guard.check(a, c1))
        assertNotNull(trusted(c2))
        assertEquals(GuardDecision.Proceed(null), guard.check(a, null)) // untrusted counter untouched
        now += 900_000
        assertEquals(d1, trusted(c1))
        guard.recordSuccess(a, d1)
        repeat(9) { guard.recordFailure(a, d1) }
        assertEquals(d1, trusted(c1))
    }

    @Test fun `locks survive rebuilding the guard on the same store`() {
        val c = trustedCookie()
        val d = trusted(c)
        failUntrusted(5)
        repeat(10) { guard.recordFailure(a, d) }
        val again = SigninGuard(store, { now }, key)
        assertEquals(GuardDecision.Refuse(60), again.check(a, null))
        assertEquals(GuardDecision.Refuse(900), again.check(a, c))
    }

    @Test fun `concurrent failures are not undercounted`() {
        val threads = (1..8).map { Thread { repeat(5) { guard.recordFailure(a, null) } } }
        threads.forEach(Thread::start); threads.forEach(Thread::join)
        // 40 failures: 5 free, then 35 doublings, so the cap is reached
        assertEquals(GuardDecision.Refuse(3600), guard.check(a, null))
    }

    @Test fun `lock mail is due at most once an hour`() {
        assertTrue(guard.lockMailDue(a))
        assertFalse(guard.lockMailDue(a))
        now += 3_599_000
        assertFalse(guard.lockMailDue(a))
        now += 1_000
        assertTrue(guard.lockMailDue(a))
        assertTrue(guard.lockMailDue(b))
    }
}
