package net.polarsystems.install.gui

import net.polarsystems.install.Os
import net.polarsystems.install.Platform
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleaseDataTest {
    private val hash = "a".repeat(64)
    private fun res(map: Map<String, String>): (String) -> InputStream? =
        { name -> map[name.substringAfterLast('/')]?.let { ByteArrayInputStream(it.toByteArray()) } }

    @Test
    fun readsTagAndSums() {
        val data = loadReleaseData(res(mapOf("release.txt" to "v1.2.3\n", "core-sums.txt" to "$hash  polarbot.jar\n")))!!
        assertEquals("v1.2.3", data.release)
        assertEquals(hash, data.sums.entries["polarbot.jar"])
    }

    @Test
    fun missingOrEmptyResourcesMeanNoReleaseData() {
        assertNull(loadReleaseData(res(emptyMap())))
        assertNull(loadReleaseData(res(mapOf("release.txt" to "v1\n"))))
        assertNull(loadReleaseData(res(mapOf("release.txt" to "\n", "core-sums.txt" to "$hash  polarbot.jar\n"))))
        assertNull(loadReleaseData(res(mapOf("release.txt" to "v1", "core-sums.txt" to "garbage"))))
    }

    @Test
    fun devBuildFindsNothingOnTheClasspath() {
        assertNull(loadReleaseData())
    }

    @Test
    fun linuxPlatformUsesPrettyNameFromOsRelease() {
        val f = Files.createTempFile("os-release", "")
        try {
            Files.writeString(f, "NAME=\"Fedora Linux\"\nPRETTY_NAME=\"Fedora Linux 45 (Workstation)\"\n")
            assertEquals("Fedora Linux 45 (Workstation) (x64)", describePlatform(Platform(Os.LINUX, "x64"), f))
            assertEquals("Linux (aarch64)", describePlatform(Platform(Os.LINUX, "aarch64"), f.resolveSibling("missing-os-release")))
            assertEquals("Windows (x64)", describePlatform(Platform(Os.WINDOWS, "x64")))
        } finally {
            Files.deleteIfExists(f)
        }
    }
}
