package net.polarsystems.polarbot

import java.util.jar.Attributes
import java.util.jar.Manifest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BuildInfoTest {
    /** The one version of every component (the VERSION file at the repository root; tests run in kt/polarbot). */
    private val releaseVersion = java.nio.file.Files.readString(java.nio.file.Path.of("../../VERSION")).trim()

    private fun manifest(vararg pairs: Pair<String, String>) = Manifest().apply {
        mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        for ((k, v) in pairs) mainAttributes.putValue(k, v)
    }

    @Test
    fun fallbacksWithoutManifest() {
        val d = BuildInfo.fromManifest(null)
        assertEquals(BuildInfo.Values(releaseVersion, "unknown", "unknown", "dev"), d)
    }

    @Test
    fun readsManifestAttributes() {
        val v = BuildInfo.fromManifest(
            manifest(
                "Implementation-Version" to "1.2.3",
                "Polarbot-Git-Rev" to "e6ee176",
                "Polarbot-Build-Date" to "2026-10-26",
                "Polarbot-Channel" to "stable",
            ),
        )
        assertEquals(BuildInfo.Values("1.2.3", "e6ee176", "2026-10-26", "stable"), v)
    }

    @Test
    fun emptyAttributesFallBack() {
        val v = BuildInfo.fromManifest(
            manifest("Polarbot-Git-Rev" to "", "Polarbot-Channel" to "", "Implementation-Version" to ""),
        )
        assertEquals(BuildInfo.Values(releaseVersion, "unknown", "unknown", "dev"), v)
    }

    @Test
    fun valuesAreNeverEmpty() {
        for (v in listOf(BuildInfo.VERSION, BuildInfo.GIT_REV, BuildInfo.BUILD_DATE, BuildInfo.CHANNEL)) {
            assertTrue(v.isNotEmpty())
        }
    }
}
