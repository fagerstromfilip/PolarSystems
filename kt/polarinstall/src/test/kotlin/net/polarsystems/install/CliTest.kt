package net.polarsystems.install

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CliTest {
    private fun parse(vararg a: String, interactive: Boolean = true, os: Os = Os.LINUX) =
        parseArgs(a.toList(), interactive, os, defaultRelease = "v9")

    @Test
    fun expressAndComponents() {
        val r = assertIs<Parsed.Run>(parse("--express", "--components", "polarbot,tesseract", "--release", "v1", "--yes"))
        assertEquals(Choice.EXPRESS, r.o.choice)
        assertEquals(setOf(Component.POLARBOT, Component.TESSERACT), r.o.components)
        assertEquals("v1", r.o.release)
        assertTrue(r.o.yes)
    }

    @Test
    fun releaseDefaultsToManifestValue() {
        assertEquals("v9", assertIs<Parsed.Run>(parse()).o.release)
    }

    @Test
    fun unknownComponentIsUsage() {
        val u = assertIs<Parsed.Usage>(parse("--components", "nope"))
        assertTrue(u.error!!.contains("nope"))
    }

    @Test
    fun gameComponentIsLinuxOnly() {
        val u = assertIs<Parsed.Usage>(parse("--components", "minecraft", os = Os.MAC))
        assertTrue(u.error!!.contains("Linux only"))
    }

    @Test
    fun managerOnMacIsLinuxOnly() {
        val u = assertIs<Parsed.Usage>(parse("--components", "polarmanager", os = Os.MAC))
        assertTrue(u.error!!.contains("Linux only for now"))
    }

    @Test
    fun purgeNeedsUninstall() {
        assertIs<Parsed.Usage>(parse("--purge"))
        assertIs<Parsed.Run>(parse("--purge", "--uninstall"))
    }

    @Test
    fun noTerminalWithoutYesIsUsageError() {
        val u = assertIs<Parsed.Usage>(parse(interactive = false))
        assertEquals("no terminal: pass --yes and --components (see --help)", u.error)
    }

    @Test
    fun planWorksWithoutTerminal() {
        assertIs<Parsed.Run>(parse("--plan", interactive = false))
    }

    @Test
    fun helpAndUnknownOptionAndMissingValue() {
        assertEquals(null, assertIs<Parsed.Usage>(parse("--help")).error)
        assertIs<Parsed.Usage>(parse("--bogus"))
        assertIs<Parsed.Usage>(parse("--release"))
    }

    @Test
    fun expressAndPlanCannotCombine() {
        assertIs<Parsed.Usage>(parse("--express", "--plan"))
    }

    @Test
    fun siteMustBeHttpsOrThisMachine() {
        // `polarmanager update` later has root run what the recorded site serves.
        assertTrue(parse("--site", "https://get.polarsystems.net", "--plan") is Parsed.Run)
        assertTrue(parse("--site", "http://127.0.0.1:8765", "--plan") is Parsed.Run)
        assertTrue(parse("--site", "http://evil.example", "--plan") is Parsed.Usage)
        assertTrue(parse("--site", "https://x.example/;rm", "--plan") is Parsed.Usage)
    }

    @Test
    fun instanceIsAShortLowercaseName() {
        assertEquals("staging", ((parse("--instance", "staging", "--plan")) as Parsed.Run).o.instance)
        assertTrue(parse("--instance", "Staging", "--plan") is Parsed.Usage)
        assertTrue(parse("--instance", "a-b", "--plan") is Parsed.Usage)
    }
}
