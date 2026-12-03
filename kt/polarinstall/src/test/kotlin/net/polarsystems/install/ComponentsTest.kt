package net.polarsystems.install

import net.polarsystems.install.Component.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ComponentsTest {
    @Test
    fun detectMapsArchitectures() {
        assertEquals("linux-x64", Platform.detect("Linux", "amd64")!!.id)
        assertEquals("mac-aarch64", Platform.detect("Mac OS X", "aarch64")!!.id)
        assertEquals("windows-x64", Platform.detect("Windows 11", "amd64")!!.id)
        assertNull(Platform.detect("Linux", "ppc64le"))
        assertEquals("windows-x64", Platform.detect("Windows 11", "aarch64")!!.id)
    }

    @Test
    fun gamesAreLinuxOnly() {
        for (c in listOf(MINECRAFT, STORMWORKS)) {
            assertEquals(Availability.Available, availability(c, Os.LINUX))
            for (os in listOf(Os.MAC, Os.WINDOWS))
                assertEquals(Availability.Unavailable("Linux only for now"), availability(c, os))
        }
    }

    @Test
    fun managerIsLinuxOnly() {
        assertEquals(Availability.Available, availability(POLARMANAGER, Os.LINUX))
        for (os in listOf(Os.MAC, Os.WINDOWS))
            assertEquals(Availability.Unavailable("Linux only for now"), availability(POLARMANAGER, os))
    }

    @Test
    fun tesseractIsLinuxOnly() {
        assertEquals(Availability.Available, availability(TESSERACT, Os.LINUX))
        for (os in listOf(Os.MAC, Os.WINDOWS))
            assertEquals(Availability.Unavailable("not available on this OS yet"), availability(TESSERACT, os))
    }

    @Test
    fun presets() {
        assertEquals(setOf(POLARBOT, TESSERACT), preset(Choice.RECOMMENDED, Os.LINUX))
        assertEquals(setOf(POLARBOT), preset(Choice.RECOMMENDED, Os.WINDOWS))
        assertEquals(setOf(POLARBOT, POLARMANAGER, TESSERACT), preset(Choice.EVERYTHING, Os.LINUX))
        for (os in Os.entries) {
            assertEquals(preset(Choice.RECOMMENDED, os), preset(Choice.EXPRESS, os))
            assertEquals(preset(Choice.RECOMMENDED, os), preset(Choice.CUSTOM, os))
        }
    }
}
