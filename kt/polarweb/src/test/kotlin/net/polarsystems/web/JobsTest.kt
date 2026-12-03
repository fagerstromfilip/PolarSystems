package net.polarsystems.web

import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditLog
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.db.Accounts
import net.polarsystems.web.db.Store
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JobsTest {
    private val store = Store.open(Files.createTempDirectory("polarweb-jobs").resolve("polarweb.db"))
    private val clock = AtomicLong(1_900_000_000_000L)
    private val audit = AuditLog(store, { clock.get() }, ByteArray(32) { 9 })
    private val accounts = Accounts(store)
    private val jobs = Jobs(store, { clock.get() }, audit)

    @AfterTest fun close() = store.close()

    private fun id(n: Int) = ByteArray(16) { n.toByte() }

    private fun count(table: String): Long = store.read { c -> c.createStatement().use { s -> s.executeQuery("SELECT count(*) FROM $table").use { it.next(); it.getLong(1) } } }

    private fun exec(sql: String, vararg args: Any) = store.tx { c ->
        c.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> when (a) { is ByteArray -> st.setBytes(i + 1, a); is Long -> st.setLong(i + 1, a); else -> st.setString(i + 1, a.toString()) } }
            st.executeUpdate()
        }
    }

    private fun account(n: Int, createdAt: Long, verified: Boolean) {
        accounts.insert(id(n), "a$n@example.org", "a$n@example.org", "A", createdAt)
        if (verified) accounts.markVerified(id(n), createdAt)
    }

    @Test fun `an unverified account goes after 7 days, to the millisecond`() {
        val now = clock.get()
        val week = 7 * DAY_MS
        account(1, now - week - 1, false)
        account(2, now - week + 1, false)
        account(3, now - 30 * DAY_MS, true)
        audit.record(id(1), AuditAction.SIGNUP, null, AuditResult.OK, null, null)
        jobs.runOnce()
        assertNull(accounts.findById(id(1)), "7 days + 1 ms is gone")
        assertNotNull(accounts.findById(id(2)), "7 days - 1 ms stays")
        assertNotNull(accounts.findById(id(3)), "a verified account stays")
        assertTrue(audit.all(10).none { it.accountRef?.contentEquals(id(1)) == true }, "its audit rows are pseudonymised")
        assertTrue(audit.verify().ok)
    }

    @Test fun `ended sign-ins go after 30 days with their sessions`() {
        val now = clock.get()
        account(1, now, true)
        val month = 30 * DAY_MS
        for ((n, ended) in listOf(1 to now - month - 1, 2 to now - month + 1)) {
            exec("INSERT INTO signins (id, account_id, created_at, last_seen_at, device_label, ip_display, ended_at) VALUES (?, ?, 1, ?, 'd', 'ip', ?)", id(n + 10), id(1), now, ended)
            exec("INSERT INTO sessions VALUES (randomblob(32), ?, 'account', 1, 1)", id(n + 10))
        }
        exec("INSERT INTO signins (id, account_id, created_at, last_seen_at, device_label, ip_display) VALUES (?, ?, 1, ?, 'd', 'ip')", id(30), id(1), now) // live
        jobs.runOnce()
        assertEquals(2L, count("signins"))
        assertEquals(1L, count("sessions"))
        assertNull(store.read { c -> c.prepareStatement("SELECT 1 FROM signins WHERE id = ?").use { it.setBytes(1, id(11)); it.executeQuery().use { rs -> if (rs.next()) 1 else null } } })
    }

    @Test fun `expired and used codes, handoffs, oauth states and long unused devices go`() {
        val now = clock.get()
        account(1, now, true)
        exec("INSERT INTO signins (id, account_id, created_at, last_seen_at, device_label, ip_display) VALUES (?, ?, 1, ?, 'd', 'ip')", id(30), id(1), now)
        exec("INSERT INTO email_codes (code_hash, account_id, purpose, new_email_norm, expires_at, used_at, created_at) VALUES (randomblob(32), ?, 'verify', NULL, ?, NULL, 1)", id(1), now - 1)       // expired
        exec("INSERT INTO email_codes (code_hash, account_id, purpose, new_email_norm, expires_at, used_at, created_at) VALUES (randomblob(32), ?, 'verify', NULL, ?, ?, 1)", id(1), now + 9999, now)  // used
        exec("INSERT INTO email_codes (code_hash, account_id, purpose, new_email_norm, expires_at, used_at, created_at) VALUES (randomblob(32), ?, 'verify', NULL, ?, NULL, 1)", id(1), now + 9999)    // open
        exec("INSERT INTO handoff_codes VALUES (randomblob(32), ?, ?, NULL)", id(30), now - 1)
        exec("INSERT INTO handoff_codes VALUES (randomblob(32), ?, ?, NULL)", id(30), now + 9999)
        exec("INSERT INTO oauth_states VALUES (randomblob(32), ?, x'00', ?)", id(30), now - 1)
        exec("INSERT INTO oauth_states VALUES (randomblob(32), ?, x'00', ?)", id(30), now + 9999)
        exec("INSERT INTO devices (id, account_id, created_at, last_used_at) VALUES (?, ?, 1, ?)", id(40), id(1), now - 400 * DAY_MS - 1)
        exec("INSERT INTO devices (id, account_id, created_at, last_used_at) VALUES (?, ?, 1, ?)", id(41), id(1), now - 400 * DAY_MS + 1)
        jobs.runOnce()
        assertEquals(1L, count("email_codes"))
        assertEquals(1L, count("handoff_codes"))
        assertEquals(1L, count("oauth_states"))
        assertEquals(1L, count("devices"))
    }

    private fun recordAt(at: Long, n: Int = 1) {
        clock.set(at)
        audit.record(id(n), AuditAction.SIGNIN, "t$at", AuditResult.OK, "ip", "dev")
    }

    @Test fun `old audit rows go, the chain still verifies from the checkpoint, and new rows continue it`() {
        val now = clock.get()
        val year = 365 * DAY_MS
        recordAt(now - year - 5_000); recordAt(now - year - 4_000); recordAt(now - year + 1_000); recordAt(now - 1_000)
        clock.set(now)
        assertTrue(audit.verify().ok)
        jobs.runOnce()
        assertEquals(listOf(4L, 3L), audit.all(10).map { it.seq }, "the two rows older than a year are gone")
        assertTrue(audit.verify().ok)
        audit.record(id(1), AuditAction.SIGNOUT, null, AuditResult.OK, null, null)
        assertEquals(5L, audit.all(1).single().seq)
        assertTrue(audit.verify().ok)
        assertEquals(1L, count("audit_checkpoint"))

        // Tampering after the checkpoint is still caught, and so is a row cut out of the middle.
        exec("UPDATE audit SET action = 'SIGNOUT' WHERE seq = 4")
        val bad = audit.verify()
        assertFalse(bad.ok)
        assertEquals(4L, bad.firstBadSeq)
    }

    @Test fun `a removed row after the checkpoint is detected`() {
        val now = clock.get()
        recordAt(now - 366 * DAY_MS); recordAt(now - 100); recordAt(now - 50); recordAt(now - 10)
        clock.set(now)
        jobs.runOnce()
        assertTrue(audit.verify().ok)
        exec("DELETE FROM audit WHERE seq = 3")
        assertFalse(audit.verify().ok)
    }

    @Test fun `when every audit row is old the chain continues from the checkpoint`() {
        val now = clock.get()
        recordAt(now - 400 * DAY_MS); recordAt(now - 399 * DAY_MS)
        clock.set(now)
        assertEquals(2, jobs.runOnce().audit)
        assertEquals(0L, count("audit"))
        assertTrue(audit.verify().ok)
        audit.record(null, AuditAction.SIGNIN, null, AuditResult.OK, null, null)
        assertEquals(3L, audit.all(1).single().seq)
        assertTrue(audit.verify().ok)
    }

    @Test fun `a row exactly a year old stays`() {
        val now = clock.get()
        recordAt(now - 365 * DAY_MS)
        clock.set(now)
        assertEquals(0, jobs.runOnce().audit)
    }

    private fun pruned(): Long {
        val now = clock.get()
        recordAt(now - 366 * DAY_MS); recordAt(now - 100); recordAt(now - 50)
        clock.set(now)
        jobs.runOnce()
        assertTrue(audit.verify().ok)
        return 1L
    }

    @Test fun `a tampered checkpoint fails verification`() {
        pruned()
        exec("UPDATE audit_checkpoint SET hash = randomblob(32)")
        assertFalse(audit.verify().ok)
    }

    @Test fun `a checkpoint that is not moved forward after more rows were cut fails verification`() {
        pruned()
        exec("DELETE FROM audit WHERE seq = 2") // leading row gone, checkpoint still says 1
        val r = audit.verify()
        assertFalse(r.ok)
        assertEquals(3L, r.firstBadSeq)
    }

    @Test fun `deleted leading rows without any checkpoint fail verification`() {
        recordAt(clock.get() - 100); recordAt(clock.get() + 1)
        exec("DELETE FROM audit WHERE seq = 1")
        assertFalse(audit.verify().ok)
    }

    @Test fun `an account verified after it was selected survives the delete`() {
        val now = clock.get()
        account(1, now - 8 * DAY_MS, true)
        account(2, now - 8 * DAY_MS, false)
        val data = net.polarsystems.web.db.AccountData(store)
        assertFalse(data.deleteAccount(id(1), audit.pseudonym(id(1)), unverifiedOnly = true))
        assertNotNull(accounts.findById(id(1)))
        accounts.setOwner(id(2))
        assertFalse(data.deleteAccount(id(2), audit.pseudonym(id(2)), unverifiedOnly = true))
        assertNotNull(accounts.findById(id(2)))
    }
}
