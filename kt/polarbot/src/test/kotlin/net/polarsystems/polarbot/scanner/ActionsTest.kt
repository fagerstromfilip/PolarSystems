package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.db.HackedAction
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.PunishAction
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.AUDIT_REASON_MAX
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.HierarchyError
import net.polarsystems.scan.SharedThreatIndex
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActionsTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun decideActionTable() {
        var s = ScanSettings.defaults(1)
        // Defaults: log 60, delete 90, punish 97 (timeout), hacked => delete + timeout.
        val table = listOf(
            Triple(0, false, null), Triple(59, false, null), Triple(59, true, null),
            Triple(60, false, ScanAction.LOG), Triple(89, false, ScanAction.LOG),
            Triple(90, false, ScanAction.DELETE), Triple(96, false, ScanAction.DELETE),
            Triple(97, false, ScanAction.TIMEOUT), Triple(100, false, ScanAction.TIMEOUT),
            Triple(60, true, ScanAction.HACKED), Triple(97, true, ScanAction.HACKED), Triple(100, true, ScanAction.HACKED),
        )
        for ((score, hacked, want) in table) assertEquals(want, decideAction(score, hacked, s), "$score $hacked")

        for ((punish, want) in listOf(
            PunishAction.KICK to ScanAction.KICK, PunishAction.BAN to ScanAction.BAN,
            PunishAction.TIMEOUT to ScanAction.TIMEOUT, PunishAction.NONE to ScanAction.DELETE,
        )) {
            s = s.copy(punishAction = punish)
            assertEquals(want, decideAction(98, false, s), "$punish")
        }

        // Hacked handling off: the burst is scored like any other message.
        s = s.copy(hackedAction = HackedAction.NONE, punishAction = PunishAction.BAN)
        assertEquals(ScanAction.BAN, decideAction(97, true, s))
        s = s.copy(hackedAction = HackedAction.DELETE)
        assertEquals(ScanAction.HACKED, decideAction(97, true, s))

        // Equal thresholds: the highest applicable action wins.
        s = s.copy(logThreshold = 80, deleteThreshold = 80, punishThreshold = 80)
        assertNull(decideAction(79, true, s))
        assertEquals(ScanAction.BAN, decideAction(80, false, s))
        s = s.copy(punishAction = PunishAction.NONE)
        assertEquals(ScanAction.DELETE, decideAction(80, false, s))
    }

    @Test
    fun actionCodesRoundtrip() {
        for (a in ScanAction.ALL) assertEquals(a, ScanAction.parseCode(a.code))
        assertNull(ScanAction.parseCode("Ban"))
        assertNull(ScanAction.parseCode(""))
        assertEquals(listOf("log", "del", "to", "kick", "ban", "hack"), ScanAction.ALL.map { it.code })
        assertTrue(!ScanAction.LOG.isPunishment && !ScanAction.DELETE.isPunishment)
        assertTrue(ScanAction.HACKED.isPunishment && ScanAction.KICK.isPunishment)
        assertTrue(!ScanAction.LOG.deletes && ScanAction.DELETE.deletes)
    }

    @Test
    fun auditReasonFormat() {
        assertEquals("PolarBot scanner: score 97", scannerAuditReason(97))
        assertTrue(modAuditReason("x".repeat(600), "y").codePointCount(0, modAuditReason("x".repeat(600), "y").length) <= AUDIT_REASON_MAX)
    }

    @Test
    fun botRank() {
        val (owner, bot, user) = Triple(1L, 2L, 3L)
        assertNull(botRankCheck(owner, bot, user, 1, 5))
        assertEquals(HierarchyError.TARGET_OUTRANKS_BOT, botRankCheck(owner, bot, user, 5, 5))
        assertEquals(HierarchyError.TARGET_IS_OWNER, botRankCheck(owner, bot, owner, 0, 5))
        assertEquals(HierarchyError.TARGET_IS_BOT, botRankCheck(owner, bot, bot, 0, 5))
    }

    @Test
    fun timeoutEnd() {
        assertEquals(1_700_003_600L, timeoutUntil(1_700_000_000, Duration.ofSeconds(3600)).epochSecond)
        assertFailsWith<ModException.Discord> { timeoutUntil(Long.MAX_VALUE, Duration.ofSeconds(1)) }
    }

    // ---- execute (against a fake gateway and the migrated test DB) ----

    private class Env(val gateway: FakeScanGateway, val deps: ActionDeps, val modLog: ModLogRepo, val db: net.polarsystems.polarbot.db.Db)

    private fun env(): Env {
        val db = openTempDb(tmp)
        val gw = FakeScanGateway()
        val scanner = ScannerService(db, SharedThreatIndex())
        val modLog = ModLogRepo(db)
        return Env(gw, ActionDeps(gw, modLog, scanner), modLog, db)
    }

    private val flagged = Flagged(G, 20, 500, 600, 98)
    private val cfg = GuildScanConfig.defaults(G)

    @Test
    fun logDoesNothing() = runBlocking {
        val e = env()
        val done = executeScanAction(e.deps, cfg, ScanAction.LOG, flagged, emptyList())
        assertEquals(Executed(messageDeleted = false, undoable = false, error = null), done)
        assertTrue(e.gateway.deleted.isEmpty())
    }

    @Test
    fun deleteOnlyDeletesWithAuditReason() = runBlocking {
        val e = env()
        val done = executeScanAction(e.deps, cfg, ScanAction.DELETE, flagged, emptyList())
        assertEquals(Executed(messageDeleted = true, undoable = false, error = null), done)
        assertEquals(listOf(Triple(20L, 500L, "PolarBot scanner: score 98")), e.gateway.deleted)
        assertTrue(e.gateway.timeouts.isEmpty())
        assertEquals(0, e.modLog.modActions(G, null, 10).size)
    }

    @Test
    fun timeoutDeletesPunishesAndRecordsWithTheBotAsModerator() = runBlocking {
        val e = env()
        val done = executeScanAction(e.deps, cfg, ScanAction.TIMEOUT, flagged, emptyList())
        assertEquals(Executed(messageDeleted = true, undoable = true, error = null), done)
        val (target, until, audit) = e.gateway.timeouts.single()
        assertEquals(600, target)
        assertEquals("PolarBot scanner: score 98", audit)
        assertTrue(until.epochSecond > System.currentTimeMillis() / 1000 + 3500)
        val row = e.modLog.modActions(G, 600, 10).single()
        assertEquals(ModActionKind.TIMEOUT, row.kind)
        assertEquals(BOT, row.moderator)
        assertEquals(Duration.ofSeconds(3600), row.duration)
        assertEquals("PolarBot scanner: score 98", row.reason)
    }

    @Test
    fun kickIsNotUndoableAndBanIs() = runBlocking {
        val e = env()
        val kick = executeScanAction(e.deps, cfg, ScanAction.KICK, flagged, emptyList())
        assertEquals(Executed(true, undoable = false, error = null), kick)
        assertEquals(1, e.gateway.kicks.size)
        val ban = executeScanAction(e.deps, cfg, ScanAction.BAN, flagged, emptyList())
        assertEquals(Executed(true, undoable = true, error = null), ban)
        assertEquals(1, e.gateway.bans.size)
        assertEquals(listOf(ModActionKind.BAN, ModActionKind.KICK), e.modLog.modActions(G, 600, 10).map { it.kind }.sortedBy { it.wire })
    }

    @Test
    fun hackedDeletesTheWholeBurstAndTimesOutOnlyWhenConfigured() = runBlocking {
        val e = env()
        val burst = listOf(20L to 500L, 21L to 501L, 22L to 502L, 0L to 5L)
        val done = executeScanAction(e.deps, cfg, ScanAction.HACKED, flagged, burst)
        assertEquals(Executed(true, undoable = true, error = null), done)
        // The flagged message once, the other burst messages after it; the zero id is ignored.
        assertEquals(listOf(500L, 501L, 502L), e.gateway.deleted.map { it.second })
        assertEquals(1, e.gateway.timeouts.size)

        val delOnly = cfg.copy(settings = cfg.settings.copy(hackedAction = HackedAction.DELETE))
        val e2 = env()
        val done2 = executeScanAction(e2.deps, delOnly, ScanAction.HACKED, flagged, burst)
        assertEquals(Executed(true, undoable = false, error = null), done2)
        assertTrue(e2.gateway.timeouts.isEmpty())
    }

    @Test
    fun aFailedDeleteIsReportedAndThePunishmentStillRuns() = runBlocking {
        val e = env()
        e.gateway.deleteFails = ModException.BotMissingPermission()
        val done = executeScanAction(e.deps, cfg, ScanAction.TIMEOUT, flagged, emptyList())
        assertFalse(done.messageDeleted)
        assertTrue(done.undoable)
        assertIs<ModException.BotMissingPermission>(done.error)
        assertEquals(1, e.gateway.timeouts.size)
    }

    @Test
    fun aFailedPunishmentKeepsTheFirstErrorAndRecordsNothing() = runBlocking {
        val e = env()
        e.gateway.punishFails = ModException.BotMissingPermission()
        val done = executeScanAction(e.deps, cfg, ScanAction.BAN, flagged, emptyList())
        assertTrue(done.messageDeleted)
        assertFalse(done.undoable)
        assertIs<ModException.BotMissingPermission>(done.error)
        assertEquals(0, e.modLog.modActions(G, 600, 10).size)
    }

    @Test
    fun theBotNeverPunishesTheOwnerOrAHigherRankedMember() = runBlocking {
        val e = env()
        val owner = executeScanAction(e.deps, cfg, ScanAction.TIMEOUT, flagged.copy(author = OWNER), emptyList())
        assertEquals(HierarchyError.TARGET_IS_OWNER, assertIs<ModException.Hierarchy>(owner.error).error)
        assertTrue(owner.messageDeleted)
        // The roles come from Discord (raw), even ones the cache has never heard of.
        e.gateway.memberRoles[600] = listOf(HIGH_ROLE)
        e.gateway.cachedRoles = e.gateway.cachedRoles - HIGH_ROLE
        val high = executeScanAction(e.deps, cfg, ScanAction.TIMEOUT, flagged, emptyList())
        assertEquals(HierarchyError.TARGET_OUTRANKS_BOT, assertIs<ModException.Hierarchy>(high.error).error)
        assertTrue(e.gateway.timeouts.isEmpty())
    }

    @Test
    fun aTargetWhoLeftIsReportedAndNotPunished() = runBlocking {
        val e = env()
        e.gateway.memberRoles[600] = null
        val done = executeScanAction(e.deps, cfg, ScanAction.BAN, flagged, emptyList())
        assertTrue(done.messageDeleted)
        assertIs<ModException.TargetNotMember>(done.error)
        assertTrue(e.gateway.bans.isEmpty())
    }

    @Test
    fun anUnknownRoleIsRefreshedOverHttpAndStillUnknownIsRefused() = runBlocking {
        val e = env()
        e.gateway.memberRoles[600] = listOf(LOW_ROLE)
        e.gateway.cachedRoles = e.gateway.cachedRoles - LOW_ROLE
        e.gateway.freshRoles = e.gateway.cachedRoles + (LOW_ROLE to net.polarsystems.polarbot.moderation.RoleInfo(1, 0))
        val ok = executeScanAction(e.deps, cfg, ScanAction.TIMEOUT, flagged, emptyList())
        assertNull(ok.error)
        assertTrue("rolesFresh" in e.gateway.calls)

        val e2 = env()
        e2.gateway.memberRoles[600] = listOf(LOW_ROLE)
        e2.gateway.cachedRoles = emptyMap()
        e2.gateway.freshRoles = emptyMap()
        val refused = executeScanAction(e2.deps, cfg, ScanAction.TIMEOUT, flagged, emptyList())
        assertIs<ModException.Discord>(refused.error)
        assertTrue(e2.gateway.timeouts.isEmpty())
    }
}
