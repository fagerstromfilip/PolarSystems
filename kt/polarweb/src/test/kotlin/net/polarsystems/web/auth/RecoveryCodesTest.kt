package net.polarsystems.web.auth

import net.polarsystems.web.db.Accounts
import net.polarsystems.web.db.Factors
import net.polarsystems.web.db.Store
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecoveryCodesTest {
    private val store = Store.open(Files.createTempDirectory("polarweb-recovery").resolve("polarweb.db"))
    private val id = ByteArray(16) { 3 }
    private val factors = Factors(store)
    private val codes = RecoveryCodes(factors, ByteArray(32) { 7 }, { 1_700_000_000_000L })

    init {
        Accounts(store).insert(id, "a@example.org", "a@example.org", "A", 0)
    }

    @Test fun `ten unique codes in the XXXXX-XXXXX Crockford format`() {
        val c = codes.generate(id)
        assertEquals(10, c.size)
        assertEquals(10, c.toSet().size)
        assertTrue(c.all { Regex("[0-9A-HJKMNP-TV-Z]{5}-[0-9A-HJKMNP-TV-Z]{5}").matches(it) }, c.toString())
        assertEquals(10, codes.remaining(id))
    }

    @Test fun `a code works once, in any case, without the dash`() {
        val c = codes.generate(id)
        assertTrue(codes.consume(id, c[0].lowercase().replace("-", " ")))
        assertFalse(codes.consume(id, c[0]))
        assertEquals(9, codes.remaining(id))
        assertFalse(codes.consume(id, "not a code"))
        assertFalse(codes.consume(ByteArray(16) { 4 }, c[1]), "a code belongs to its account")
    }

    @Test fun `only the HMAC is stored`() {
        val c = codes.generate(id)
        val plain = c[0].replace("-", "")
        val stored = store.read { con ->
            con.prepareStatement("SELECT code_hash FROM recovery_codes").use { st -> st.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getBytes(1) else null }.toList() } }
        }
        assertTrue(stored.all { it.size == 32 && String(it, Charsets.ISO_8859_1) != plain })
    }

    @Test fun `generating again invalidates every old code`() {
        val old = codes.generate(id)
        val fresh = codes.generate(id)
        assertTrue(old.none { codes.consume(id, it) })
        assertTrue(codes.consume(id, fresh[0]))
        assertEquals(9, codes.remaining(id))
    }

    @Test fun `of many concurrent consumes of one code exactly one wins`() {
        val code = codes.generate(id)[0]
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val wins = AtomicInteger()
        val tasks = (1..8).map { pool.submit { start.await(); if (codes.consume(id, code)) wins.incrementAndGet() } }
        start.countDown()
        tasks.forEach { it.get() }
        pool.shutdown()
        assertEquals(1, wins.get())
    }
}
