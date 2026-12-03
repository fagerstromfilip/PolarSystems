package net.polarsystems.web.auth

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM with a random 12-byte nonce in front of the ciphertext. The AES key is HMAC-SHA-256(key, a fixed label),
 * so any key of 32 bytes or more works and the raw credential is never used as an AES key itself. [aad] (the account
 * id) is authenticated, so a sealed value cannot be moved to another account.
 */
class SecretBox(key: ByteArray, private val rng: SecureRandom = SecureRandom()) {
    private val aes = SecretKeySpec(
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal("polarweb secretbox v1".toByteArray()),
        "AES",
    )

    fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE).also(rng::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, aes, GCMParameterSpec(TAG_BITS, nonce))
        c.updateAAD(aad)
        return nonce + c.doFinal(plain)
    }

    /** Throws [GeneralSecurityException] for a tampered value, a wrong [aad] or a wrong key. */
    fun open(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < NONCE + TAG_BITS / 8) throw GeneralSecurityException("sealed value too short")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, aes, GCMParameterSpec(TAG_BITS, sealed, 0, NONCE))
        c.updateAAD(aad)
        return c.doFinal(sealed, NONCE, sealed.size - NONCE)
    }

    private companion object {
        const val NONCE = 12
        const val TAG_BITS = 128
    }
}
