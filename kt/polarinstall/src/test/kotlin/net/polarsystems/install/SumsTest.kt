package net.polarsystems.install

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SumsTest {
    private val helloSha = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"

    @Test
    fun parsesSha256sumOutput() {
        val upper = helloSha.uppercase()
        val sums = Sums.parse("$helloSha  polarbot.jar\n\n$upper  other-1.zip\n")
        assertEquals(mapOf("polarbot.jar" to helloSha, "other-1.zip" to helloSha), sums.entries)
    }

    @Test
    fun rejectsMalformedLine() {
        val e = assertFailsWith<IllegalArgumentException> {
            Sums.parse("$helloSha  ok.jar\nnot a sum line\n")
        }
        assertTrue("line 2" in e.message!!, e.message)
        for (bad in listOf("$helloSha  a/b.jar", "$helloSha  ..\\x", "$helloSha  .hidden", "abc  x.jar", "${helloSha}00  x.jar"))
            assertFailsWith<IllegalArgumentException>(bad) { Sums.parse(bad) }
    }

    @Test
    fun rejectsDuplicateName() {
        val e = assertFailsWith<IllegalArgumentException> {
            Sums.parse("$helloSha  a.jar\n$helloSha  a.jar\n")
        }
        assertTrue("line 2" in e.message!!, e.message)
    }

    @Test
    fun verifyRejectsWrongHash() {
        val f = Files.createTempFile("sums", ".bin")
        try {
            Files.writeString(f, "hello")
            assertEquals(helloSha, sha256(f))
            Sums(mapOf("x" to helloSha)).verify("x", f)
            val e = assertFailsWith<VerificationException> {
                Sums(mapOf("x" to "0".repeat(64))).verify("x", f)
            }
            assertTrue("x" in e.message!! && "0".repeat(64) in e.message!! && helloSha in e.message!!)
        } finally {
            Files.deleteIfExists(f)
        }
    }

    @Test
    fun verifyRejectsUnknownName() {
        val f = Files.createTempFile("sums", ".bin")
        try {
            val e = assertFailsWith<VerificationException> { Sums(emptyMap()).verify("nope", f) }
            assertTrue("nope" in e.message!!)
        } finally {
            Files.deleteIfExists(f)
        }
    }
}
