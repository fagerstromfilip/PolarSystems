package net.polarsystems.install.gui

import net.polarsystems.install.Os
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeTest {
    private fun reg(v: String) =
        "\nHKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize\n    AppsUseLightTheme    REG_DWORD    $v\n\n"

    @Test
    fun windowsDarkWhenZero() {
        var seen: List<String>? = null
        assertTrue(Theme.dark(Os.WINDOWS) { seen = it; reg("0x0") })
        assertEquals("reg", seen!!.first())
        assertFalse(Theme.dark(Os.WINDOWS) { reg("0x1") })
    }

    @Test
    fun linuxDarkWhenPreferDark() {
        assertTrue(Theme.dark(Os.LINUX) { "'prefer-dark'\n" })
        assertFalse(Theme.dark(Os.LINUX) { "'default'\n" })
        assertFalse(Theme.dark(Os.LINUX) { "'prefer-light'\n" })
    }

    @Test
    fun missingCommandIsLight() {
        assertFalse(Theme.dark(Os.WINDOWS) { null })
        assertFalse(Theme.dark(Os.LINUX) { null })
    }

    @Test
    fun macIsLightWithoutRunningAnything() {
        assertFalse(Theme.dark(Os.MAC) { error("must not run") })
    }

    @Test
    fun runningAMissingCommandGivesNull() {
        assertNull(Theme.runCommand(listOf("polarinstall-no-such-command-xyz")))
    }
}
