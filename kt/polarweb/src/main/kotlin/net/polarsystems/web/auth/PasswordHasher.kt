package net.polarsystems.web.auth

import kotlinx.coroutines.future.await
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The hashing queue is full; routes answer 429. */
class Busy : RuntimeException("password hashing is busy")

const val ARGON2_MEMORY_KIB = 65_536
const val ARGON2_ITERATIONS = 3
const val ARGON2_PARALLELISM = 1

/**
 * Argon2id (Bouncy Castle) over `HMAC-SHA-256(pepper, utf8(password))`, as a PHC string
 * `$argon2id$v=19$m=65536,t=3,p=1$<salt>$<hash>` (unpadded base64). Work runs on a pool of [threads] with a queue of
 * [queue]; when both are full the call throws [Busy] at once. [memoryKib] exists so tests can run with less memory;
 * production uses the default. [verify] reads the parameters from the stored string, within sane bounds.
 */
class PasswordHasher(
    pepper: ByteArray,
    threads: Int = 2,
    queue: Int = 32,
    private val memoryKib: Int = ARGON2_MEMORY_KIB,
) {
    private val pepperKey = SecretKeySpec(pepper.also { require(it.size >= 32) { "pepper must be at least 32 bytes" } }.copyOf(), "HmacSHA256")
    private val rng = SecureRandom()
    private val pool = ThreadPoolExecutor(
        threads, threads, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(queue),
        { r -> Thread(r, "password-hasher").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )

    /** A valid hash of a random password, so unknown accounts cost the same as known ones. Computed on first use. */
    private val dummyPhc: String by lazy { hashNow(ByteArray(24).also(rng::nextBytes).let { b64.encodeToString(it) }) }

    suspend fun hash(pw: String): String = pooled { hashNow(pw) }

    /** An absent or malformed [phc] is checked against a throwaway hash, so it costs the same Argon2 run and is always false. */
    suspend fun verify(pw: String, phc: String?): Boolean = pooled { verifyNow(pw, phc) }

    /** Does the work of a [verify] against a throwaway hash and returns nothing useful. */
    suspend fun dummyVerify() {
        pooled { verifyNow("not the password", null) }
    }

    private suspend fun <T> pooled(block: () -> T): T {
        val future = CompletableFuture<T>()
        try {
            pool.execute {
                try {
                    future.complete(block())
                } catch (t: Throwable) {
                    future.completeExceptionally(t)
                }
            }
        } catch (_: RejectedExecutionException) {
            throw Busy()
        }
        return future.await()
    }

    private fun peppered(pw: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(pepperKey)
            doFinal(pw.toByteArray(Charsets.UTF_8))
        }

    private fun derive(pw: String, salt: ByteArray, m: Int, t: Int, p: Int): ByteArray {
        val input = peppered(pw)
        try {
            val gen = Argon2BytesGenerator()
            gen.init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withSalt(salt).withMemoryAsKB(m).withIterations(t).withParallelism(p).build(),
            )
            return ByteArray(32).also { gen.generateBytes(input, it) }
        } finally {
            input.fill(0)
        }
    }

    private fun hashNow(pw: String): String {
        val salt = ByteArray(16).also(rng::nextBytes)
        val out = derive(pw, salt, memoryKib, ARGON2_ITERATIONS, ARGON2_PARALLELISM)
        return "\$argon2id\$v=19\$m=$memoryKib,t=$ARGON2_ITERATIONS,p=$ARGON2_PARALLELISM\$${b64.encodeToString(salt)}\$${b64.encodeToString(out)}"
    }

    private fun verifyNow(pw: String, phc: String?): Boolean {
        val parsed = phc?.let(::parse)
        val use = parsed ?: parse(dummyPhc)!!
        val actual = derive(pw, use.salt, use.m, use.t, use.p)
        return MessageDigest.isEqual(actual, use.hash) && parsed != null
    }

    private class Parsed(val m: Int, val t: Int, val p: Int, val salt: ByteArray, val hash: ByteArray)

    private fun parse(phc: String): Parsed? {
        val f = phc.split('$')
        if (f.size != 6 || f[0] != "" || f[1] != "argon2id" || f[2] != "v=19") return null
        val kv = f[3].split(',').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        if (kv.keys != setOf("m", "t", "p")) return null
        val m = kv["m"]?.toIntOrNull() ?: return null
        val t = kv["t"]?.toIntOrNull() ?: return null
        val p = kv["p"]?.toIntOrNull() ?: return null
        if (m !in 8..262_144 || t !in 1..10 || p !in 1..4) return null // bounds: a stored string cannot make us allocate without limit
        return try {
            val salt = Base64.getDecoder().decode(f[4])
            val hash = Base64.getDecoder().decode(f[5])
            if (salt.size < 8 || hash.size != 32) null else Parsed(m, t, p, salt, hash)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        val b64: Base64.Encoder = Base64.getEncoder().withoutPadding()
    }
}
