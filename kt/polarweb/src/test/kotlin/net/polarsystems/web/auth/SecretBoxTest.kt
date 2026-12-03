package net.polarsystems.web.auth

import java.security.GeneralSecurityException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class SecretBoxTest {
    private val box = SecretBox(ByteArray(32) { 1 })
    private val aad = ByteArray(16) { 9 }
    private val plain = "12345678901234567890".toByteArray()

    @Test fun `seals and opens`() {
        val sealed = box.seal(plain, aad)
        assertContentEquals(plain, box.open(sealed, aad))
        assertFalse(sealed.toList().windowed(plain.size).any { it == plain.toList() }, "plaintext must not appear in the sealed value")
    }

    @Test fun `two seals of one value differ because the nonce is random`() {
        assertNotEquals(box.seal(plain, aad).toList(), box.seal(plain, aad).toList())
    }

    @Test fun `a tampered ciphertext throws`() {
        val sealed = box.seal(plain, aad)
        for (i in listOf(0, 11, 12, sealed.size - 1)) {
            val bad = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertFailsWith<GeneralSecurityException> { box.open(bad, aad) }
        }
    }

    @Test fun `a wrong AAD, a wrong key and a short value throw`() {
        val sealed = box.seal(plain, aad)
        assertFailsWith<GeneralSecurityException> { box.open(sealed, ByteArray(16) { 8 }) }
        assertFailsWith<GeneralSecurityException> { SecretBox(ByteArray(32) { 2 }).open(sealed, aad) }
        assertFailsWith<GeneralSecurityException> { box.open(ByteArray(5), aad) }
    }
}
