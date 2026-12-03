package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.db.ChannelRule
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.DomainList
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NewModAction
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.ThreatIndex
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScannerServiceTest {
    @TempDir
    lateinit var tmp: Path

    private var now = 0L
    private fun service(db: Db = openTempDb(tmp)) = ScannerService(db, SharedThreatIndex(), clock = { now })

    @Test
    fun guildConfigCachedAndInvalidated() = runBlocking {
        val db = openTempDb(tmp)
        val svc = service(db)
        val guild = 1L
        val cfg = svc.guildConfig(guild)
        assertEquals(ScanSettings.defaults(guild), cfg.settings)
        ScanRepo(db).updateScanSettings(ScanSettings.defaults(guild).copy(enabled = false))
        // Still cached.
        assertTrue(svc.guildConfig(guild).settings.enabled)
        svc.invalidate(guild)
        assertFalse(svc.guildConfig(guild).settings.enabled)
    }

    @Test
    fun guildConfigExpiresAfterTheTtl() = runBlocking {
        val db = openTempDb(tmp)
        val svc = service(db)
        svc.guildConfig(1)
        ScanRepo(db).updateScanSettings(ScanSettings.defaults(1).copy(enabled = false))
        now += SETTINGS_TTL_MS - 1
        assertTrue(svc.guildConfig(1).settings.enabled)
        now += 1
        assertFalse(svc.guildConfig(1).settings.enabled)
    }

    @Test
    fun guildConfigCollectsEverythingThePipelineNeeds() = runBlocking {
        val db = openTempDb(tmp)
        val scan = ScanRepo(db)
        scan.setChannelRule(1, 20, ChannelRule.EXEMPT)
        scan.setExemptRole(1, 7, true)
        scan.setDomain(1, "good.example", DomainList.ALLOW)
        scan.setDomain(1, "bad.example", DomainList.BLOCK)
        RolesRepo(db).setRoleLevel(1, 8, Level.MOD)
        val guilds = GuildsRepo(db)
        guilds.setLogChannel(1, 99)
        guilds.setLogLevel(1, 4)
        val cfg = service(db).guildConfig(1)
        assertEquals(mapOf(20L to ChannelRule.EXEMPT), cfg.channelRules)
        assertEquals(setOf(7L), cfg.exemptRoles)
        assertEquals(setOf("good.example"), cfg.allow)
        assertEquals(setOf("bad.example"), cfg.block)
        assertEquals(listOf(8L to Level.MOD), cfg.roleLevels)
        assertEquals(99L, cfg.logChannel)
        assertEquals(4, cfg.effectiveLogLevel)
        assertEquals(0, GuildScanConfig.defaults(1).effectiveLogLevel)
        assertEquals(0, cfg.copy(logChannel = null).effectiveLogLevel)
    }

    @Test
    fun cardClaimIsExclusiveUntilClosed() {
        val svc = service()
        val claim = assertNotNull(svc.claimCard(5))
        assertNull(svc.claimCard(5))
        assertNotNull(svc.claimCard(6))
        claim.close()
        assertNotNull(svc.claimCard(5))
    }

    @Test
    fun repeatPunishmentsSuppressedPerUserAndExpire() {
        val svc = service()
        assertTrue(svc.notePunishment(1, 2))
        assertFalse(svc.notePunishment(1, 2))
        assertTrue(svc.notePunishment(1, 3))
        assertTrue(svc.notePunishment(9, 2))
        now += REPEAT_PUNISH_WINDOW_MS
        assertTrue(svc.notePunishment(1, 2))
    }

    @Test
    fun priorPunishmentsCachedUntilForgotten() = runBlocking {
        val db = openTempDb(tmp)
        val svc = service(db)
        val (g, u) = 1L to 2L
        val at = nowUnix()
        assertEquals(0, svc.priorPunishments(g, u, at))
        ModLogRepo(db).insertModAction(NewModAction(g, 3, u, ModActionKind.BAN))
        assertEquals(0, svc.priorPunishments(g, u, at))
        svc.forgetPunishments(g, u)
        assertEquals(1, svc.priorPunishments(g, u, at))
        // The cache also expires by itself.
        ModLogRepo(db).insertModAction(NewModAction(g, 3, u, ModActionKind.KICK))
        now += PUNISHMENTS_TTL_MS
        assertEquals(2, svc.priorPunishments(g, u, at))
    }

    @Test
    fun sweepDropsOnlyExpiredEntries() = runBlocking {
        val svc = service()
        svc.guildConfig(1)
        now += SETTINGS_TTL_MS / 2
        svc.guildConfig(2)
        now += SETTINGS_TTL_MS / 2
        svc.sweepCaches()
        assertEquals(1, svc.cachedGuildCount())
    }

    @Test
    fun boundClearsOnlyWhenFull() {
        val map = (0 until 10).associateWith { it % 2 == 0 }.toMutableMap()
        assertFalse(boundUserMap(map) { it })
        assertEquals(10, map.size)
        val big = (0 until MAX_USER_ENTRIES).associateWith { it % 2 == 0 }.toMutableMap()
        assertFalse(boundUserMap(big) { it })
        assertEquals(MAX_USER_ENTRIES / 2, big.size)
        val full = (0 until MAX_USER_ENTRIES).associateWith { true }.toMutableMap()
        assertTrue(boundUserMap(full) { it })
        assertTrue(full.isEmpty())
    }

    @Test
    fun indexLengthsFollowTheSharedIndexes() {
        val threat = SharedThreatIndex()
        val svc = ScannerService(openTempDb(tmp), threat)
        assertEquals(0, svc.threatIndexLen)
        threat.store(ThreatIndex.fromText("evil.example\nworse.example\n"))
        assertEquals(2, svc.threatIndexLen)
        assertEquals(0, svc.adultIndexLen)
    }
}
