package net.polarsystems.install

import kotlin.test.Test
import kotlin.test.assertEquals

class SummaryTest {
    @Test
    fun linuxListsOnlyTheInstalledServices() {
        assertEquals(
            listOf("config" to "/etc/polarmanager/config.toml", "logs" to "journalctl -u polarmanager"),
            installedPaths(Os.LINUX, setOf(Component.POLARMANAGER)),
        )
        assertEquals("status", installedPaths(Os.LINUX, setOf(Component.POLARBOT)).first().first)
    }

    @Test
    fun macAndWindowsAlwaysListPolarBot() {
        assertEquals(4, installedPaths(Os.MAC, setOf(Component.TESSERACT)).size)
        assertEquals(
            "%ProgramData%\\PolarBot\\logs\\polarbot.log",
            installedPaths(Os.WINDOWS, setOf(Component.POLARBOT)).last().second,
        )
    }
}
