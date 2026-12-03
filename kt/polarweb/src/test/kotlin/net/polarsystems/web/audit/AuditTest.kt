package net.polarsystems.web.audit

import net.polarsystems.web.db.Store
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuditTest {
    private val store = Store.open(Files.createTempDirectory("polarweb-audit").resolve("polarweb.db"))
    private val key = ByteArray(32) { 9 }
    private val audit = AuditLog(store, { 1000L }, key)
    private val account = ByteArray(16) { 3 }

    @AfterTest fun close() = store.close()

    private fun three() {
        audit.record(account, AuditAction.SIGNUP, null, AuditResult.OK, "1.2.3.0/24", "Firefox")
        audit.record(account, AuditAction.SIGNIN, "x", AuditResult.OK, null, null)
        audit.record(null, AuditAction.SIGNIN_FAILED, null, AuditResult.DENIED, null, null)
    }

    @Test fun `three records verify`() {
        three()
        val r = audit.verify()
        assertTrue(r.ok); assertNull(r.firstBadSeq)
        assertContentEquals(ByteArray(32), audit.all(10).last().prevHash)
        assertEquals(2, audit.forAccount(account, 10).size)
    }

    @Test fun `changing a row with raw SQL breaks the chain at that row`() {
        three()
        store.tx { it.createStatement().executeUpdate("UPDATE audit SET action = 'SIGNOUT' WHERE seq = 2") }
        val r = audit.verify()
        assertFalse(r.ok); assertEquals(2L, r.firstBadSeq)
    }

    @Test fun `pseudonymising account_ref keeps the chain valid`() {
        three()
        audit.pseudonymise(account)
        assertTrue(audit.verify().ok)
        assertTrue(audit.forAccount(account, 10).isEmpty())
        assertContentEquals(audit.pseudonym(account), audit.forAccount(audit.pseudonym(account), 10).first().accountRef)
    }

    @Test fun `a verifier with another key sees the chain as broken, so the chain cannot be forged without the key`() {
        three()
        assertFalse(AuditLog(store, { 1000L }, ByteArray(32) { 1 }).verify().ok)
        assertTrue(AuditLog(store, { 1000L }, key.copyOf()).verify().ok)
    }

    @Test fun `a row recomputed with a plain SHA-256 chain does not verify`() {
        three()
        val md = java.security.MessageDigest.getInstance("SHA-256")
        store.tx { it.prepareStatement("UPDATE audit SET hash = ? WHERE seq = 1").use { st -> st.setBytes(1, md.digest(ByteArray(32))); st.executeUpdate() } }
        assertEquals(1L, audit.verify().firstBadSeq)
    }

    @Test fun `each append logs seq and a short hash only`() {
        val logged = net.polarsystems.web.support.SecretCanary.capture { three() }
        val h = audit.all(10).last().hash.take(4).joinToString("") { "%02x".format(it) }
        assertTrue(logged.contains("event=audit seq=1 hash=$h"), logged)
        assertFalse(logged.contains("1.2.3.0"), logged)
    }

    @Test fun `forAccount pages by beforeSeq`() {
        three()
        assertEquals(listOf(1L), audit.forAccount(account, 10, beforeSeq = 2).map { it.seq })
        assertEquals(listOf(2L, 1L), audit.all(2, beforeSeq = 3).map { it.seq })
    }

    @Test fun `the CLI exits 0 on an ok chain and 1 on a bad one`() {
        three()
        val out = PrintStream(ByteArrayOutputStream())
        assertEquals(0, auditVerifyExitCode(audit, out))
        store.tx { it.createStatement().executeUpdate("UPDATE audit SET result = 'OK' WHERE seq = 3") }
        assertEquals(1, auditVerifyExitCode(audit, out))
    }

    @Test fun `rows cut off the end of the log are noticed through the MACed head`() {
        three()
        store.tx { it.createStatement().executeUpdate("DELETE FROM audit WHERE seq = 3") }
        val r = audit.verify()
        assertFalse(r.ok); assertEquals(3L, r.firstBadSeq)
        store.tx { it.createStatement().executeUpdate("DELETE FROM audit WHERE seq = 2") }
        assertFalse(audit.verify().ok)
    }

    @Test fun `wiping the log is noticed, with or without the checkpoint`() {
        three()
        store.tx { it.createStatement().executeUpdate("DELETE FROM audit") }
        assertFalse(audit.verify().ok)
        three2()
    }

    private fun three2() {
        store.tx { it.createStatement().executeUpdate("DELETE FROM audit_checkpoint") }
        assertFalse(audit.verify().ok)
    }

    @Test fun `a forged head does not verify and an honest prune keeps the head in step`() {
        three()
        store.tx { it.createStatement().executeUpdate("UPDATE audit_head SET seq = 2") }
        assertFalse(audit.verify().ok)
        store.tx { it.createStatement().executeUpdate("DELETE FROM audit_head") }
        assertTrue(audit.verify().ok, "a log from before the head existed verifies until its next append")
        audit.record(null, AuditAction.SIGNIN, null, AuditResult.OK, null, null)
        assertTrue(audit.verify().ok)
        assertEquals(4L, audit.all(1).single().seq)

        assertEquals(4, AuditLog(store, { 5000L }, key).pruneBefore(2000L))
        assertTrue(audit.verify().ok, "every row pruned: the head matches the checkpoint")
        audit.record(null, AuditAction.SIGNIN, null, AuditResult.OK, null, null)
        assertTrue(audit.verify().ok)
        store.tx { it.createStatement().executeUpdate("DELETE FROM audit") }
        assertFalse(audit.verify().ok)
    }
}
