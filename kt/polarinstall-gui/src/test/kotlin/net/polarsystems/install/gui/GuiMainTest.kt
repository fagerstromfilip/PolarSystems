package net.polarsystems.install.gui

import net.polarsystems.install.Os
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals

class GuiMainTest {
    private fun run(headless: Boolean, os: Os): Pair<Int, String> {
        val buf = ByteArrayOutputStream()
        val code = PrintStream(buf, true, Charsets.UTF_8).use { start(headless, os, it) }
        return code to buf.toString(Charsets.UTF_8)
    }

    @Test
    fun headlessPrintsHint() {
        val (code, text) = run(true, Os.LINUX)
        assertEquals(2, code)
        assertEquals("No display found: use curl -fsSL https://get.polarsystems.net/install.sh | sh\n", text.replace("\r\n", "\n"))
    }

    @Test
    fun headlessWindowsHintUsesPowerShell() {
        val (code, text) = run(true, Os.WINDOWS)
        assertEquals(2, code)
        assertEquals("No display found: use irm https://get.polarsystems.net/install.ps1 | iex\n", text.replace("\r\n", "\n"))
    }

    @Test
    fun withDisplayPrintsNothing() {
        assertEquals(0 to "", run(false, Os.LINUX))
    }
}
