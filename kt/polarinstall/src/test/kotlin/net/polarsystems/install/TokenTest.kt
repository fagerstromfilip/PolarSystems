package net.polarsystems.install

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TokenTest {
    @Test
    fun inaccessiblePathCountsAsStored() {
        // Files.notExists is false when the answer is unknown (permission denied on the parent).
        assertTrue(tokenStored(Os.MAC, notExists = { false }))
    }

    @Test
    fun knownAbsentIsNotStored() {
        assertFalse(tokenStored(Os.MAC, notExists = { true }))
    }

    @Test
    fun yesWithoutTokenFilePassesNullWhenStored() {
        val stored = tokenStored(Os.MAC, notExists = { false })
        assertNull(chooseToken(null, stored, yes = true, p = null))
    }

    @Test
    fun yesWithoutTokenFileAbortsWhenReallyAbsent() {
        val stored = tokenStored(Os.MAC, notExists = { true })
        assertFailsWith<PromptAborted> { chooseToken(null, stored, yes = true, p = null) }
    }

    @Test
    fun tokenFileWins() {
        val f = java.nio.file.Files.createTempFile("tok", "")
        try {
            java.nio.file.Files.writeString(f, "abc\n")
            assertEquals("abc", String(chooseToken(f, true, yes = true, p = null)!!))
        } finally {
            java.nio.file.Files.delete(f)
        }
    }
}
