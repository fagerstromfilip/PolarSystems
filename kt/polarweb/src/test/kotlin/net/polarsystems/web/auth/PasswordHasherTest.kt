package net.polarsystems.web.auth

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordHasherTest {
    private val pepper = ByteArray(32) { 1 }
    private val small = PasswordHasher(pepper, memoryKib = 8 * 1024)

    @Test fun `a hash verifies and a wrong password does not`() = runBlocking {
        val h = small.hash("correct horse")
        assertTrue(small.verify("correct horse", h))
        assertFalse(small.verify("correct horsf", h))
        assertNotEquals(h, small.hash("correct horse")) // random salt
    }

    @Test fun `the default parameters are m=65536 t=3 p=1`() = runBlocking {
        val h = PasswordHasher(pepper).hash("x")
        assertTrue(h.startsWith("\$argon2id\$v=19\$m=65536,t=3,p=1\$"), h)
        assertEquals(6, h.split('$').size)
    }

    @Test fun `a different pepper does not verify`() = runBlocking {
        val h = small.hash("pw")
        assertFalse(PasswordHasher(ByteArray(32) { 2 }, memoryKib = 8 * 1024).verify("pw", h))
    }

    @Test fun `malformed or out-of-bounds hashes are refused, not run`() = runBlocking {
        assertFalse(small.verify("pw", ""))
        assertFalse(small.verify("pw", "\$argon2id\$v=19\$m=4194304,t=3,p=1\$c2FsdHNhbHRzYWx0\$AAAA"))
        assertFalse(small.verify("pw", "\$argon2i\$v=19\$m=8192,t=3,p=1\$c2FsdHNhbHRzYWx0\$AAAA"))
    }

    @Test fun `an absent or malformed hash is false, through the same work as a real one`() = runBlocking {
        assertFalse(small.verify("pw", null))
        assertFalse(small.verify("pw", "not a hash"))
        // A real hash is still checked normally afterwards (the dummy path leaves no state behind).
        assertTrue(small.verify("pw", small.hash("pw")))
    }

    @Test fun `dummyVerify runs`() = runBlocking { small.dummyVerify() }

    @Test fun `a full queue throws Busy`() = runBlocking {
        val h = PasswordHasher(pepper, threads = 1, queue = 1, memoryKib = 64 * 1024)
        val jobs = (1..6).map { async(kotlinx.coroutines.Dispatchers.Default) { runCatching { h.hash("p$it") } } }
        val results = jobs.map { it.await() }
        assertTrue(results.any { it.exceptionOrNull() is Busy }, "no Busy")
        assertTrue(results.any { it.isSuccess })
        assertFailsWith<IllegalArgumentException> { PasswordHasher(ByteArray(31)) }
    }
}
