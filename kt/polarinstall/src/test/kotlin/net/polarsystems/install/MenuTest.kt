package net.polarsystems.install

import org.jline.terminal.impl.DumbTerminal
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MenuTest {
    private val out = ByteArrayOutputStream()
    private fun prompter(input: String) =
        NumberedPrompter(BufferedReader(StringReader(input)), PrintStream(out, true, Charsets.UTF_8), null)
    private val printed get() = out.toString(Charsets.UTF_8)

    @Test
    fun selectDefaultOnEmptyLine() {
        assertEquals(1, prompter("\n").select("Pick", listOf("a", "b", "c"), 1))
        assertEquals(2, prompter("x\n9\n3\n").select("Pick", listOf("a", "b", "c"), 0))
        assertTrue("1) a" in printed)
    }

    @Test
    fun checkboxesCannotTickUnavailable() {
        val items = listOf("PolarBot" to null, "Minecraft server" to "coming soon", "Tesseract" to null)
        val result = prompter("2\n\n").checkboxes("Components", items, setOf(0))
        assertEquals(setOf(0), result)
        assertTrue("coming soon" in printed)

        val toggled = prompter("3\n1\n\n").checkboxes("Components", items, setOf(0))
        assertEquals(setOf(2), toggled)
    }

    @Test
    fun confirmDefaults() {
        assertTrue(prompter("\n").confirm("Go?", true))
        assertFalse(prompter("\n").confirm("Go?", false))
        assertTrue(prompter("maybe\ny\n").confirm("Go?", false))
        assertFalse(prompter("NO\n").confirm("Go?", true))
    }

    @Test
    fun endOfInputAborts() {
        assertFailsWith<PromptAborted> { prompter("").confirm("Go?", true) }
    }

    @Test
    fun secretWithoutConsoleRefuses() {
        assertFailsWith<PromptAborted> { prompter("token\n").secret("Token") }
        assertTrue("--token-file" in printed)
    }

    @Test
    fun trimmedTokenWipesOriginal() {
        val typed = "  abc.def \n".toCharArray()
        assertEquals("abc.def", String(trimmed(typed)))
        assertTrue(typed.all { it == '\u0000' })
        assertEquals(0, trimmed(" \t ".toCharArray()).size)
    }

    @Test
    fun jlinePrompterConstructs() {
        DumbTerminal(ByteArrayInputStream(ByteArray(0)), ByteArrayOutputStream()).use { JLinePrompter(it) }
    }
}
