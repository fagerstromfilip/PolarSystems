package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaidTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun settingsDefaultToTenJoinsInSixtySecondsAutoLockOff() {
        val db = openTempDb(tmp)
        val repo = RaidRepo(db)
        assertEquals(RaidSettings(10, 60, false), repo.settings(1))
        assertEquals(0, db.count("SELECT COUNT(*) FROM guild_settings"), "reading defaults must not write")
    }

    @Test
    fun updateChangesOnlyWhatIsGiven() {
        val repo = RaidRepo(openTempDb(tmp))
        repo.updateSettings(1, joins = 5)
        assertEquals(RaidSettings(5, 60, false), repo.settings(1))
        repo.updateSettings(1, windowSecs = 120, autoLock = true)
        assertEquals(RaidSettings(5, 120, true), repo.settings(1))
        repo.updateSettings(1, autoLock = false)
        assertEquals(RaidSettings(5, 120, false), repo.settings(1))
        // Another guild is untouched.
        assertEquals(RaidSettings(), repo.settings(2))
    }

    @Test
    fun updateKeepsLogSettingsAndViceVersa() {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        val repo = RaidRepo(db)
        guilds.setLogChannel(1, 9)
        repo.updateSettings(1, joins = 20)
        guilds.setLogLevel(1, 5)
        assertEquals(9L, guilds.settings(1).logChannelId)
        assertEquals(20, repo.settings(1).joins)
    }

    @Test
    fun updateRejectsOutOfRange() {
        val db = openTempDb(tmp)
        val repo = RaidRepo(db)
        for (j in listOf(0, 1, 101)) assertFailsWith<IllegalArgumentException> { repo.updateSettings(1, joins = j) }
        for (w in listOf(0, 9, 601)) assertFailsWith<IllegalArgumentException> { repo.updateSettings(1, windowSecs = w) }
        assertEquals(0, db.count("SELECT COUNT(*) FROM guild_settings"), "a rejected update writes nothing")
        repo.updateSettings(1, joins = 2, windowSecs = 10)
        repo.updateSettings(1, joins = 100, windowSecs = 600)
        assertFailsWith<SQLException> { db.exec("UPDATE guild_settings SET raid_joins = 1") }
    }

    @Test
    fun raidModeStartsOnceAndEnds() {
        val repo = RaidRepo(openTempDb(tmp))
        assertNull(repo.state(1))
        assertTrue(repo.start(1, now = 100))
        assertFalse(repo.start(1, now = 200), "already on: the first start stays")
        assertEquals(RaidState(1, 100), repo.state(1))
        repo.start(2, now = 300)
        assertEquals(listOf(RaidState(1, 100), RaidState(2, 300)), repo.activeRaids())
        assertEquals(RaidState(1, 100), repo.end(1))
        assertNull(repo.end(1))
        assertNull(repo.state(1))
        assertEquals(listOf(2L), repo.activeRaids().map { it.guild })
    }

    @Test
    fun detectionsAreCountedAndPurged() {
        val repo = RaidRepo(openTempDb(tmp))
        val now = 1_800_000_000L
        repo.recordDetection(1, 12, now - RAID_EVENT_RETENTION_SECS - 1)
        repo.recordDetection(1, 15, now - 86_400)
        repo.recordDetection(1, 11, now - 60)
        repo.recordDetection(2, 30, now - 60)
        assertEquals(2, repo.detectionsSince(1, now - 7 * 86_400))
        assertEquals(3, repo.detectionsSince(1, 0))
        assertFailsWith<IllegalArgumentException> { repo.recordDetection(1, -1) }
        assertEquals(1, repo.purgeEvents(now))
        assertEquals(2, repo.detectionsSince(1, 0))
        assertEquals(1, repo.detectionsSince(2, 0))
    }
}
