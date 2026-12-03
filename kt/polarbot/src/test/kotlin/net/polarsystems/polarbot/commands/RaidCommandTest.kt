package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.RaidSettings
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.raid.MOD_USER
import net.polarsystems.polarbot.raid.RaidEnv
import net.polarsystems.polarbot.scanner.G
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class Opts(val longs: Map<String, Long> = emptyMap(), val bools: Map<String, Boolean> = emptyMap()) : ScannerOptions {
    override fun string(name: String): String? = null
    override fun long(name: String): Long? = longs[name]
    override fun boolean(name: String): Boolean? = bools[name]
}

class RaidCommandTest {
    @TempDir
    lateinit var tmp: Path

    private suspend fun run(e: RaidEnv, sub: String, o: ScannerOptions = Opts()) =
        runRaidSub(RaidDeps(e.service, e.raids, e.tr), G, MOD_USER, "mody", Locale.EN, sub, o)

    @Test
    fun onTurnsRaidModeOnAndLocksEvenWithAutoLockOff() = runBlocking {
        val e = RaidEnv(tmp)
        assertFalse(e.raids.settings(G).autoLock)
        val text = run(e, "on")
        assertTrue("Raid mode is on." in text && "Locked 3 channels" in text && "/raid off" in text, text)
        assertNotNull(e.raids.state(G))
        assertTrue(e.lockService.serverLocked(G))
        assertEquals(1, e.cards().size)
    }

    @Test
    fun onWithoutALogChannelSaysThereIsNoAlert() = runBlocking {
        val e = RaidEnv(tmp, logChannel = null)
        val text = run(e, "on")
        assertTrue("no log channel" in text, text)
        assertTrue(e.cards().isEmpty())
        assertTrue(e.lockService.serverLocked(G))
    }

    @Test
    fun onTwiceIsHarmless() = runBlocking {
        val e = RaidEnv(tmp)
        run(e, "on")
        val text = run(e, "on")
        assertTrue("already on" in text, text)
        assertEquals(1, e.cards().size)
    }

    @Test
    fun offEndsRaidModeAndRestoresTheLocks() = runBlocking {
        val e = RaidEnv(tmp)
        run(e, "on")
        val text = run(e, "off")
        assertTrue("unlocked" in text && "3 channels" in text, text)
        assertNull(e.raids.state(G))
        assertFalse(e.lockGw.lockedFor(net.polarsystems.polarbot.raid.CH_A))
        assertEquals("Raid mode isn't on.", run(e, "off"))
    }

    @Test
    fun statusShowsSettingsStateAndDetections() = runBlocking {
        val e = RaidEnv(tmp)
        assertEquals(
            "Raid mode is off.\nAlert when 10 members join within 60 seconds (accounts younger than 7 days count double). Auto-lock: off.\nRaids detected: 0 in the last 24 hours, 0 in the last 7 days.",
            run(e, "status"),
        )
        e.joins(10)
        e.raids.start(G, 1_800_000_000_000L)
        val on = run(e, "status")
        assertTrue("on since" in on && "not locked" in on && "1 in the last 24 hours" in on, on)
        e.lockService.lockServer(e.lockGw, G, "x")
        assertTrue("The server is locked" in run(e, "status"))
    }

    @Test
    fun settingsShowSaveAndRefreshTheCache() = runBlocking {
        val e = RaidEnv(tmp)
        assertTrue("10 members join within 60 seconds" in run(e, "settings"))
        e.joins(2) // fills the cache with the defaults
        val text = run(e, "settings", Opts(mapOf("joins" to 3L, "window" to 30L), mapOf("auto-lock" to true)))
        assertTrue(text.startsWith("Saved.") && "3 members join within 30 seconds" in text && "Auto-lock: on" in text, text)
        assertEquals(RaidSettings(3, 30, true), e.raids.settings(G))
        e.joins(3)
        assertNotNull(e.raids.state(G), "the new threshold applies at once (auto-lock is on)")
    }

    @Test
    fun aPartialSettingsChangeKeepsTheRest() = runBlocking {
        val e = RaidEnv(tmp)
        run(e, "settings", Opts(bools = mapOf("auto-lock" to true)))
        assertEquals(RaidSettings(10, 60, true), e.raids.settings(G))
        run(e, "settings", Opts(longs = mapOf("window" to 120L)))
        assertEquals(RaidSettings(10, 120, true), e.raids.settings(G))
    }

    @Test
    fun outOfRangeSettingsAreRefusedAndNothingChanges() = runBlocking {
        val e = RaidEnv(tmp)
        for ((k, v) in listOf("joins" to 2L, "joins" to 101L, "window" to 9L, "window" to 601L)) {
            val ex = assertFailsWith<ModException> { run(e, "settings", Opts(longs = mapOf(k to v))) }
            assertEquals("err-raid-settings-range", ex.key)
        }
        assertEquals(RaidSettings(), e.raids.settings(G))
    }

    @Test
    fun anUnknownSubcommandFails() {
        val e = RaidEnv(tmp)
        assertFailsWith<ModException> { runBlocking { run(e, "nope") } }
    }

    @Test
    fun raidAppearsInHelpWithPerSubcommandLevels() {
        assertEquals(Level.MOD, levelFor("raid", "on"))
        assertEquals(Level.ADMIN, levelFor("raid", "settings"))
        assertEquals(Group.MODERATION, groupOf("raid"))
        val raid = registry.single { it.name == "raid" }
        assertEquals(Level.MOD, commandLevel(raid))
        val tr = net.polarsystems.polarbot.commands.CommandDefs.translator
        val detail = detailEmbed(tr, Locale.EN, raid, Level.MOD)
        assertTrue(detail.fields.any { it.name?.startsWith("/raid settings") == true }, detail.fields.map { it.name }.toString())
        // A moderator sees /raid in the overview, a plain member does not.
        assertTrue(canRun(raid, Level.MOD))
        assertFalse(canRun(raid, Level.USER))
    }
}
