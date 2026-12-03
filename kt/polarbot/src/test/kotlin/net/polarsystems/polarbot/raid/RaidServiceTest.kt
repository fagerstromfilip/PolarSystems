package net.polarsystems.polarbot.raid

import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.db.count
import net.polarsystems.polarbot.db.exec
import net.polarsystems.polarbot.scanner.G
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val MODY = RaidActor(MOD_USER, "mody")

class RaidServiceTest {
    @TempDir
    lateinit var tmp: Path

    private fun ids(card: net.polarsystems.polarbot.scanner.Card) = card.rows.flatMap { it.buttons }.map { it.customId!! }

    @Test
    fun autoLockIsOffByDefaultAndAWaveOnlyAlerts() = runBlocking {
        val e = RaidEnv(tmp)
        assertFalse(e.service.settings(G).autoLock)
        e.joins(10)
        // The alert is always on, but without auto-lock raid mode does not start and nothing is locked.
        assertNull(e.raids.state(G))
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        assertEquals(0, e.lockGw.writes())
        assertFalse(e.lockService.serverLocked(G))
        assertTrue(e.lockGw.posted.isEmpty(), "no raid mode, no on/off entry")
        val card = e.cards().single()
        val at = e.nowSecs * 1000
        assertEquals(listOf("raid:lock:$at", "raid:dismiss:$at"), ids(card))
        assertEquals(listOf(MOD_ROLE), card.mentionRoles)
        assertEquals("<@&$MOD_ROLE>", card.content)
        assertEquals(LOG, e.scanGw.posted.single().first)
    }

    @Test
    fun anIgnoredAlertDoesNotSilenceALaterWave() = runBlocking {
        val e = RaidEnv(tmp)
        e.joins(10)
        e.joins(50, gapMs = 100) // the same wave goes on: still one alert
        assertEquals(1, e.cards().size)
        e.nowMs += 15 * 60_000 // nobody pressed Dismiss; 15 minutes later
        e.joins(10)
        assertEquals(2, e.cards().size)
        assertEquals(2L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        assertNull(e.raids.state(G))
    }

    @Test
    fun aSecondWaveInsideTheCooldownStaysQuiet() = runBlocking {
        val e = RaidEnv(tmp)
        e.joins(10)
        e.nowMs += 5 * 60_000
        e.joins(10)
        assertEquals(1, e.cards().size)
    }

    @Test
    fun aFailingWaveRecordStillPostsTheCardAndStartsRaidMode() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.db.exec("DROP TABLE raid_events")
        e.joins(10)
        assertNotNull(e.raids.state(G))
        assertEquals(1, e.cards().size)
        assertTrue(e.lockService.serverLocked(G))
    }

    @Test
    fun aFailingWaveRecordStillPostsTheAlertWithoutAutoLock() = runBlocking {
        val e = RaidEnv(tmp)
        e.db.exec("DROP TABLE raid_events")
        e.joins(10)
        assertEquals(1, e.cards().size)
    }

    @Test
    fun ifStartingRaidModeFailsDetectionKeepsWorking() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.db.exec("ALTER TABLE raid_state RENAME TO raid_state_off")
        e.joins(10) // the start fails: logged, nothing posted
        assertTrue(e.cards().isEmpty())
        e.db.exec("ALTER TABLE raid_state_off RENAME TO raid_state")
        e.joins(10) // no ten-minute silence: the next wave alerts at once
        assertEquals(1, e.cards().size)
        assertNotNull(e.raids.state(G))
    }

    @Test
    fun aBurstAlertsExactlyOnceHoweverLongItLasts() = runBlocking {
        val e = RaidEnv(tmp)
        e.joins(100, gapMs = 150)
        assertEquals(1, e.cards().size)
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        assertEquals(10L, e.db.count("SELECT joins FROM raid_events"))
    }

    @Test
    fun aBusyButNormalHourDoesNothing() = runBlocking {
        val e = RaidEnv(tmp)
        e.joins(9 * 60, gapMs = 60_000L / 9 + 1) // 9 per minute for an hour, threshold 10 per 60 s
        assertNull(e.raids.state(G))
        assertTrue(e.cards().isEmpty())
        assertEquals(0L, e.db.count("SELECT COUNT(*) FROM raid_events"))
    }

    @Test
    fun newAccountsCountDouble() = runBlocking {
        val e = RaidEnv(tmp)
        e.joins(4, young = true)
        assertEquals(0L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        e.joins(1, young = true) // five new accounts = 10 points
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        assertEquals(5L, e.db.count("SELECT joins FROM raid_events"))
    }

    @Test
    fun settingsComeFromTheDatabaseAndTheCacheIsInvalidated() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, joins = 3, windowSecs = 30)
        e.joins(2) // the default (10) is cached once the first join read it
        assertEquals(0L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        e.service.invalidate(G)
        e.joins(1)
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM raid_events"), "three joins within 30 s with the new settings")
    }

    @Test
    fun autoLockLocksTheServerAndOffersEndRaidMode() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        assertTrue(e.lockGw.lockedFor(CH_A) && e.lockGw.lockedFor(CH_B) && e.lockGw.lockedFor(CH_C))
        assertTrue(e.lockService.serverLocked(G))
        assertEquals(3L, e.db.count("SELECT COUNT(*) FROM channel_locks WHERE server_wide = 1"))
        assertTrue(e.lockGw.audits.all { it == RAID_AUDIT_REASON }, e.lockGw.audits.toString())
        val card = e.cards().single()
        assertEquals(listOf("raid:end:${e.raids.state(G)!!.startedAt}"), ids(card))
        assertEquals(listOf(MOD_ROLE), card.mentionRoles)
        assertTrue(card.embed.fields.any { "Locked 3 channels" in it.value })
        val log = e.lockGw.posted.single()
        assertEquals(LOG, log.first)
        assertEquals("Raid mode turned on", log.second.title)
        assertTrue(log.second.fields.any { it.value == "PolarBot (automatic)" } && log.second.fields.any { it.value == "3" })
    }

    @Test
    fun theStartedAtIsInMilliseconds() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        assertEquals(e.nowSecs * 1000, e.raids.state(G)!!.startedAt)
    }

    @Test
    fun theCardNeverNamesMembersAndPingsNothingButTheModRole() = runBlocking {
        val e = RaidEnv(tmp, modRole = null, permsMod = false)
        e.joins(10)
        val card = e.cards().single()
        assertNull(card.content)
        assertTrue(card.mentionRoles.isEmpty())
        val text = card.embed.fields.joinToString("\n") { it.value }
        assertFalse("<@" in text, text)
    }

    @Test
    fun withoutAnExplicitModRoleTheCardPingsThePermsModRoles() = runBlocking {
        val e = RaidEnv(tmp, modRole = null)
        e.roles.setRoleLevel(G, 101, net.polarsystems.polarbot.permissions.Level.ADMIN)
        e.joins(10)
        val card = e.cards().single()
        assertEquals(listOf(MOD_ROLE, 101L), card.mentionRoles)
        assertEquals("<@&$MOD_ROLE> <@&101>", card.content)
    }

    @Test
    fun withoutALogChannelThereIsNoCardButTheRaidIsStillRecordedAndLocked() = runBlocking {
        val e = RaidEnv(tmp, logChannel = null)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        assertTrue(e.cards().isEmpty())
        assertNotNull(e.raids.state(G))
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        assertTrue(e.lockService.serverLocked(G))
    }

    @Test
    fun aFailingCardPostDoesNotUndoTheRaid() = runBlocking {
        val e = RaidEnv(tmp)
        e.scanGw.onWrite = {}
        val failing = object : net.polarsystems.polarbot.scanner.ScanGateway by e.scanGw {
            override suspend fun postCard(channelId: Long, card: net.polarsystems.polarbot.scanner.Card) = throw net.polarsystems.polarbot.moderation.ModException.Discord("boom")
        }
        val s = RaidService(e.raids, net.polarsystems.polarbot.db.GuildsRepo(e.db), net.polarsystems.polarbot.permissions.PingRoles(net.polarsystems.polarbot.db.RolesRepo(e.db), net.polarsystems.polarbot.db.ScanRepo(e.db)), e.lockService, { e.lockGw }, failing, e.tr, RaidDetector { e.nowMs }, { e.nowMs }, { e.nowSecs * 1000 })
        repeat(10) { e.nowMs += 100; s.onJoin(G, 0, e.nowMs) }
        assertNotNull(e.raids.state(G))
    }

    @Test
    fun raidModeSurvivesARestartWithoutANewAlert() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        val started = e.raids.state(G)!!
        val restarted = e.newService()
        restarted.restore()
        e.joins(60, gapMs = 100)
        assertEquals(1, e.cards().size, "no re-detection spam")
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        assertEquals(started, e.raids.state(G))
        assertTrue(restarted.status(G).state != null)
    }

    @Test
    fun evenWithoutRestoreAnActiveRaidIsNotAlertedTwice() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        e.newService() // a restart that never got to restore()
        e.joins(10)
        assertEquals(1, e.cards().size)
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM raid_events"))
        // Same without auto-lock: a stored raid (from /raid on) means no alert.
        e.service.end(G, null)
        e.raids.updateSettings(G, autoLock = false)
        e.service.invalidate(G)
        e.raids.start(G, 5)
        e.newService()
        e.nowMs += 20 * 60_000
        e.joins(10)
        assertEquals(1, e.cards().size)
    }

    @Test
    fun endingRestoresTheLocksExactlyAndAllowsANewWave() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        // C was locked by hand before the raid and stays locked afterwards.
        e.lockService.lockChannel(e.lockGw, G, CH_C, "hand")
        e.joins(10)
        assertTrue(e.lockGw.lockedFor(CH_A) && e.lockGw.lockedFor(CH_B))
        val r = e.service.end(G, MODY)
        assertTrue(r.ended)
        assertEquals(2, r.unlocked)
        assertNull(e.raids.state(G))
        assertNull(e.lockGw.everyone(CH_A), "no overwrite before, none after")
        assertEquals(net.polarsystems.polarbot.db.OverwriteTarget.ROLE, e.lockGw.everyone(CH_B)!!.type)
        assertEquals(net.dv8tion.jda.api.Permission.getRaw(net.dv8tion.jda.api.Permission.MESSAGE_ATTACH_FILES), e.lockGw.everyone(CH_B)!!.allow)
        assertEquals(0L, e.lockGw.everyone(CH_B)!!.deny)
        assertTrue(e.lockGw.lockedFor(CH_C), "a channel locked on its own stays locked")
        assertFalse(e.lockService.serverLocked(G))
        assertTrue(e.lockGw.audits.last().endsWith("ended by mody"), e.lockGw.audits.last())
        val off = e.lockGw.posted.last().second
        assertEquals("Raid mode turned off", off.title)
        assertTrue(off.fields.any { it.value == "<@$MOD_USER>" } && off.fields.any { it.name == "Channels restored" && it.value == "2" })
        // The detector was reset: a new wave alerts again.
        e.nowMs += 1_000
        e.joins(10)
        assertEquals(2, e.cards().size)
        assertEquals(2L, e.db.count("SELECT COUNT(*) FROM raid_events"))
    }

    @Test
    fun endingAfterARestartStillRestoresTheLocks() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        e.newService().restore()
        assertTrue(e.service.end(G, null).ended)
        assertFalse(e.lockGw.lockedFor(CH_A))
        assertEquals(0L, e.db.count("SELECT COUNT(*) FROM channel_locks"))
    }

    @Test
    fun theLockTableNotTheFlagDecidesWhetherEndingUnlocks() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.start(G, 1) // raid mode on, nothing locked
        val before = e.lockGw.writes()
        val r = e.service.end(G, MODY)
        assertTrue(r.ended)
        assertEquals(0, r.unlocked)
        assertEquals(before, e.lockGw.writes(), "nothing to unlock, so no Discord write")
        // The other way round: a server lock made by hand while raid mode is on is restored too.
        e.raids.start(G, 2)
        e.lockService.lockServer(e.lockGw, G, "hand")
        assertTrue(e.service.end(G, null).ended)
        assertFalse(e.lockGw.lockedFor(CH_A))
    }

    @Test
    fun aPartlyFailedUnlockStillEndsRaidModeAndKeepsWhatIsLeft() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        e.lockGw.failDelete += CH_A to G
        val r = e.service.end(G, null)
        assertTrue(r.ended)
        assertEquals(1, r.partial)
        assertNull(e.raids.state(G))
        assertTrue(e.lockGw.lockedFor(CH_A), "the stored lock stays so /unlock server:True can retry")
        assertEquals(1L, e.db.count("SELECT COUNT(*) FROM channel_locks"))
    }

    @Test
    fun endingWhenItIsNotOnIsANoOp() = runBlocking {
        val e = RaidEnv(tmp)
        assertFalse(e.service.end(G, MODY).ended)
    }

    @Test
    fun endingWhenNotOnLeavesTheAlertCooldownAlone() = runBlocking {
        val e = RaidEnv(tmp)
        e.joins(10)
        assertFalse(e.service.end(G, MODY).ended)
        e.nowMs += 60_000
        e.joins(10)
        assertEquals(1, e.cards().size, "still inside the ten minute cooldown")
    }

    @Test
    fun endingFromACardOfAnEarlierRaidLeavesTheNewRaidAlone() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        val first = e.raids.state(G)!!.startedAt
        e.service.end(G, null)
        e.nowSecs += 600
        e.nowMs += 600_000
        e.joins(10)
        val r = e.service.end(G, null, expectedStartedAt = first)
        assertTrue(r.stale && !r.ended)
        assertNotNull(e.raids.state(G))
    }

    @Test
    fun manualRaidOnLocksEvenWithAutoLockOff() = runBlocking {
        val e = RaidEnv(tmp)
        val r = e.service.startManual(G, RaidActor(MOD_USER, "mody"))
        assertTrue(r.started && r.lockAttempted && r.cardPosted)
        assertEquals(3, r.lock!!.locked)
        assertTrue(e.lockService.serverLocked(G))
        assertEquals(0L, e.db.count("SELECT COUNT(*) FROM raid_events"), "a manual switch is not a detection")
        val card = e.cards().single()
        assertEquals("Raid mode is on", card.embed.title)
        assertTrue(card.embed.fields.any { "<@$MOD_USER>" in it.value })
        assertEquals(listOf("raid:end:${r.startedAt}"), ids(card))
        val log = e.lockGw.posted.single().second
        assertTrue(log.fields.any { it.value == "<@$MOD_USER>" } && log.fields.any { it.name == "Channels locked" && it.value == "3" })
    }

    @Test
    fun theModlogEntryNeedsALogLevelThatCoversModeratorActions() = runBlocking {
        val e = RaidEnv(tmp)
        net.polarsystems.polarbot.db.GuildsRepo(e.db).setLogLevel(G, 0)
        e.service.startManual(G, MODY)
        assertTrue(e.lockGw.posted.isEmpty())
        assertEquals(1, e.cards().size, "the alert card is posted whatever the level")
    }

    @Test
    fun manualRaidOnWhenAlreadyOnOnlyAddsTheMissingLock() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.start(G, 1) // on, not locked
        val before = e.cards().size
        val r = e.service.startManual(G, RaidActor(MOD_USER, "mody"))
        assertFalse(r.started)
        assertEquals(3, r.lock!!.locked)
        assertEquals(before, e.cards().size, "no second card")
        val again = e.service.startManual(G, RaidActor(MOD_USER, "mody"))
        assertFalse(again.started)
        assertNull(again.lock, "already locked: nothing to do")
    }

    @Test
    fun forgetDropsTheGuildState() = runBlocking {
        val e = RaidEnv(tmp)
        e.joins(5)
        e.service.forget(G)
        e.joins(5) // the five earlier joins are gone: no wave
        assertNull(e.raids.state(G))
    }

    @Test
    fun statusReportsStateLockAndRecentWaves() = runBlocking {
        val e = RaidEnv(tmp)
        e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        val s = e.service.status(G)
        assertNotNull(s.state)
        assertTrue(s.serverLocked)
        assertEquals(1L, s.detectionsDay)
        assertEquals(1L, s.detectionsWeek)
        e.nowSecs += 2 * 86_400
        val later = e.service.status(G)
        assertEquals(0L, later.detectionsDay)
        assertEquals(1L, later.detectionsWeek)
    }
}
