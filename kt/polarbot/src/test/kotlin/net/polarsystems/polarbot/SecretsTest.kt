package net.polarsystems.polarbot

import net.polarsystems.polarbot.platform.readSecret
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SecretsTest {
    private fun env(vararg pairs: Pair<String, String>): (String) -> String? = { k -> pairs.toMap()[k] }

    private fun dir(): Path = Files.createTempDirectory("polarbot-secrets")

    @Test
    fun envFallback() {
        assertEquals("abc", readSecret("test_secret", null, env("POLARBOT_TEST_SECRET" to "abc")))
    }

    @Test
    fun missingIsNull() {
        assertNull(readSecret("nope", null, env()))
        assertNull(readSecret("nope", dir(), env()))
    }

    @Test
    fun emptyIsMissing() {
        assertNull(readSecret("empty", null, env("POLARBOT_EMPTY" to "")))
    }

    @Test
    fun fileBeatsEnvAndFallsBack() {
        val d = dir()
        d.resolve("tok").writeText("fromfile")
        val e = env("POLARBOT_TOK" to "fromenv", "POLARBOT_OTHER" to "envonly")
        assertEquals("fromfile", readSecret("tok", d, e))
        assertEquals("envonly", readSecret("other", d, e))
    }

    @Test
    fun emptyFileFallsBackToEnv() {
        val d = dir()
        d.resolve("tok").writeText("\n")
        assertEquals("fromenv", readSecret("tok", d, env("POLARBOT_TOK" to "fromenv")))
        assertNull(readSecret("tok", d, env()))
    }

    @Test
    fun stripsOneTrailingNewline() {
        val d = dir()
        d.resolve("lf").writeText("abc\n")
        d.resolve("crlf").writeText("abc\r\n")
        d.resolve("two").writeText("abc\n\n")
        assertEquals("abc", readSecret("lf", d, env()))
        assertEquals("abc", readSecret("crlf", d, env()))
        assertEquals("abc\n", readSecret("two", d, env()))
    }

    @Test
    fun badNamesThrow() {
        val d = dir()
        for (n in listOf("../x", "sub/../x", "/etc/passwd", "", "X", "a.b", "a-b", "a".repeat(65))) {
            assertFailsWith<IllegalArgumentException>(n) { readSecret(n, d, env()) }
        }
        readSecret("a".repeat(64), d, env())
    }

    @Test
    fun unreadableFileIsAnError() {
        val d = dir()
        d.resolve("tok").createDirectories()
        assertFailsWith<IOException> { readSecret("tok", d, env("POLARBOT_TOK" to "fromenv")) }
    }
}
