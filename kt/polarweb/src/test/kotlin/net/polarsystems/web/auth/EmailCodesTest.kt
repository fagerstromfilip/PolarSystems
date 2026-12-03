package net.polarsystems.web.auth

import net.polarsystems.web.db.Accounts
import net.polarsystems.web.db.Codes
import net.polarsystems.web.db.Store
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmailCodesTest {
    private val store = Store.open(Files.createTempDirectory("polarweb-codes").resolve("polarweb.db"))
    private var now = 1_000_000_000L
    private val codes = EmailCodes(Codes(store), ByteArray(32) { 5 }, { now })
    private val acct = ByteArray(16) { 1 }
    private val other = ByteArray(16) { 2 }

    init {
        Accounts(store).insert(acct, "a@example", "a@example", "A", now)
        Accounts(store).insert(other, "b@example", "b@example", "B", now)
    }

    @AfterTest fun close() = store.close()

    @Test fun `code and token have the right shape`() {
        val i = codes.issue(acct, CodePurpose.VERIFY)
        assertTrue(Regex("[0-9]{8}").matches(i.code8))
        assertEquals(43, i.linkToken.length)
    }

    @Test fun `a code is single use and a link works without the account`() {
        val i = codes.issue(acct, CodePurpose.RESET)
        assertNotNull(codes.consume(acct, CodePurpose.RESET, i.code8))
        assertNull(codes.consume(acct, CodePurpose.RESET, i.code8))
        val j = codes.issue(acct, CodePurpose.RESET)
        val c = assertNotNull(codes.consume(null, CodePurpose.RESET, j.linkToken))
        assertTrue(c.accountId.contentEquals(acct))
    }

    @Test fun `using the code also closes the link of the same issue`() {
        val i = codes.issue(acct, CodePurpose.RESET)
        assertNotNull(codes.consume(acct, CodePurpose.RESET, i.code8))
        assertNull(codes.consume(null, CodePurpose.RESET, i.linkToken))
    }

    @Test fun `the 4th issue invalidates the 1st`() {
        val first = codes.issue(acct, CodePurpose.VERIFY)
        val rest = (1..3).map { codes.issue(acct, CodePurpose.VERIFY) }
        assertNull(codes.consume(acct, CodePurpose.VERIFY, first.code8))
        assertNull(codes.consume(null, CodePurpose.VERIFY, first.linkToken))
        assertNotNull(codes.consume(acct, CodePurpose.VERIFY, rest[0].code8))
    }

    @Test fun `purposes and accounts are counted separately`() {
        val a = codes.issue(acct, CodePurpose.VERIFY)
        repeat(4) { codes.issue(acct, CodePurpose.RESET); codes.issue(other, CodePurpose.VERIFY) }
        assertNotNull(codes.consume(acct, CodePurpose.VERIFY, a.code8))
    }

    @Test fun `expiry is 15 minutes`() {
        val i = codes.issue(acct, CodePurpose.VERIFY)
        val j = codes.issue(acct, CodePurpose.VERIFY)
        now += EMAIL_CODE_TTL_MS + 1
        assertNull(codes.consume(acct, CodePurpose.VERIFY, i.code8))
        assertNull(codes.consume(null, CodePurpose.VERIFY, j.linkToken))
    }

    @Test fun `just before expiry still works`() {
        val i = codes.issue(acct, CodePurpose.VERIFY)
        now += EMAIL_CODE_TTL_MS - 1
        assertNotNull(codes.consume(acct, CodePurpose.VERIFY, i.code8))
    }

    @Test fun `a wrong purpose or account gives null`() {
        val i = codes.issue(acct, CodePurpose.VERIFY)
        assertNull(codes.consume(acct, CodePurpose.RESET, i.code8))
        assertNull(codes.consume(other, CodePurpose.VERIFY, i.code8))
        assertNull(codes.consume(null, CodePurpose.RESET, i.linkToken))
        assertNull(codes.consume(null, CodePurpose.VERIFY, i.code8)) // a code needs its account
        assertNull(codes.consume(acct, CodePurpose.VERIFY, "00000000"))
        assertNull(codes.consume(acct, CodePurpose.VERIFY, ""))
        assertNotNull(codes.consume(acct, CodePurpose.VERIFY, i.code8))
    }

    @Test fun `the new email travels with the code`() {
        val i = codes.issue(acct, CodePurpose.EMAIL_CHANGE, "new@example")
        assertEquals("new@example", codes.consume(acct, CodePurpose.EMAIL_CHANGE, i.code8)?.newEmailNorm)
    }

    @Test fun `two concurrent consumes give exactly one winner`() {
        repeat(20) {
            val i = codes.issue(acct, CodePurpose.RESET)
            val pool = Executors.newFixedThreadPool(2)
            val go = CountDownLatch(1)
            val results = (1..2).map { pool.submit<Consumed?> { go.await(); codes.consume(acct, CodePurpose.RESET, i.code8) } }
            go.countDown()
            val won = results.map { it.get() }.count { it != null }
            pool.shutdown()
            assertEquals(1, won)
        }
    }
}
