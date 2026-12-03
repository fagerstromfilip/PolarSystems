package net.polarsystems.install.gui

import net.polarsystems.install.Os
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MenuEntryTest {
    @Test
    fun desktopFileHasAbsolutePathsAndQuotesSpaces() {
        val text = MenuEntry.desktopText(Path.of("/home/u/My Apps/PolarInstall"))
        assertTrue("Exec=\"/home/u/My Apps/PolarInstall/PolarInstall\"" in text.lines(), text)
        assertTrue("Icon=/home/u/My Apps/PolarInstall/polarinstall.png" in text.lines(), text)
        assertTrue("Terminal=false" in text.lines())
        assertEquals("[Desktop Entry]", text.lines().first())
    }

    @Test
    fun execEscapesReservedCharacters() {
        assertEquals("\"/a/b\\\"c\\`d\\\$e%%f\"", MenuEntry.execQuote("/a/b\"c`d\$e%f"))
        assertEquals("\"/a\\\\\\\\b\"", MenuEntry.execQuote("/a\\b"))
    }

    private fun unpacked(root: Path): Path {
        val dir = root.resolve("app").createDirectories()
        dir.resolve("jre").createDirectories()
        dir.resolve("polarinstall-gui.jar").createFile()
        return dir
    }

    @Test
    fun appDirNeedsJreAndJarNextToEachOther() {
        val root = Files.createTempDirectory("menuentry")
        try {
            val dir = unpacked(root)
            assertEquals(dir.toAbsolutePath(), MenuEntry.appDir(dir.resolve("polarinstall-gui.jar")))
            assertNull(MenuEntry.appDir(root.resolve("elsewhere.jar")))
            assertNull(MenuEntry.appDir(null))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun offeredOnlyOnLinuxFromAnArchiveUntilWrittenOrDeclined() {
        val root = Files.createTempDirectory("menuentry")
        try {
            val dir = unpacked(root)
            val home = root.resolve("home").createDirectories()
            assertTrue(MenuEntry.shouldOffer(Os.LINUX, dir, home))
            assertFalse(MenuEntry.shouldOffer(Os.MAC, dir, home))
            assertFalse(MenuEntry.shouldOffer(Os.LINUX, null, home))
            MenuEntry.decline(home)
            assertFalse(MenuEntry.shouldOffer(Os.LINUX, dir, home))
            Files.delete(MenuEntry.declinedMarker(home))
            MenuEntry.write(dir, home)
            assertFalse(MenuEntry.shouldOffer(Os.LINUX, dir, home))
            assertTrue(MenuEntry.desktopFile(home).readText().contains("Name=PolarInstall"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
