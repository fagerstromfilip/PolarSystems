package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.DomainList
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NsfwAction
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.ThreatIndex
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The whole pipeline against a fake gateway and the migrated test database. */
class PipelineFlowTest {
    @TempDir
    lateinit var tmp: Path

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach
    fun stop() = scope.cancel()

    private inner class Env(adult: ThreatIndex = ThreatIndex.empty(), logLevel: Int = 2, lowThresholds: Boolean = true) {
        val db = openTempDb(tmp)
        val permsRoles = net.polarsystems.polarbot.db.RolesRepo(db)
        val scan = ScanRepo(db)
        val gateway = FakeScanGateway()
        val posted = Collections.synchronizedList(mutableListOf<CardInput>())
        val scores = Collections.synchronizedList(mutableListOf<ScanScoreEvent>())
        val service = ScannerService(db, SharedThreatIndex(), SharedThreatIndex(adult))
        val cards = CardDispatcher(GuildsRepo(db), { _, _, input -> posted += input }, scope)
        val pipeline = ScanPipeline(
            service, gateway, ActionDeps(gateway, ModLogRepo(db), service), ScanStatsRepo(db), cards, Translator(),
            scoreLog = { _, event -> scores += event },
            pingRoles = net.polarsystems.polarbot.permissions.PingRoles(permsRoles, scan),
        )

        init {
            GuildsRepo(db).setLogChannel(G, 99)
            GuildsRepo(db).setLogLevel(G, logLevel)
            scan.setDomain(G, "evil.example", DomainList.BLOCK)
            if (lowThresholds) settings { it.copy(logThreshold = 1, deleteThreshold = 1, punishThreshold = 1) }
        }

        fun settings(f: (ScanSettings) -> ScanSettings) {
            scan.updateScanSettings(f(scan.scanSettings(G)))
            service.invalidate(G)
        }

        suspend fun waitForCards(n: Int) {
            val until = System.nanoTime() + 5_000_000_000L
            while (posted.size < n && System.nanoTime() < until) delay(20)
        }

        fun actions(user: Long) = ModLogRepo(db).modActions(G, user, 10)
    }

    private val scam = "check https://evil.example/x"

    @Test
    fun aBlockedLinkIsDeletedTimedOutRecordedCountedAndCarded() = runBlocking {
        val e = Env()
        e.pipeline.onMessage(baseMessage(content = scam, author = 600), false)

        val (channel, message, audit) = e.gateway.deleted.single()
        assertEquals(20L, channel)
        assertEquals(1_100_000_000_000_000_000, message)
        assertTrue(audit.startsWith("PolarBot scanner: score "), audit)
        assertEquals(600L, e.gateway.timeouts.single().first)
        assertEquals(listOf(ModActionKind.TIMEOUT), e.actions(600).map { it.kind })
        assertEquals(BOT, e.actions(600).single().moderator)
        val stats = ScanStatsRepo(e.db).scanStats(G, nowUnix())
        assertEquals(1, stats.today.flagged)
        assertEquals(1, stats.today.acted)

        e.waitForCards(1)
        val card = e.posted.single()
        assertEquals(ScanAction.TIMEOUT, card.action)
        assertTrue(card.undoable)
        assertNull(card.messageId) // the message is gone
        assertEquals(listOf("evil.example"), card.domains)
        assertEquals(scam, card.content)
        assertEquals(600L, card.authorId)
        assertNull(card.actionError)
    }

    @Test
    fun theCardPingsTheExplicitModRoleElseThePermsModRoles() = runBlocking {
        val e = Env()
        e.permsRoles.setRoleLevel(G, 31, net.polarsystems.polarbot.permissions.Level.MOD)
        e.pipeline.onMessage(baseMessage(id = 1, content = scam, author = 600), false)
        e.waitForCards(1)
        assertEquals(listOf(31L), e.posted[0].pingRoles)
        e.settings { it.copy(modRoleId = 77) }
        e.pipeline.onMessage(baseMessage(id = 2, content = scam, author = 601), false)
        e.waitForCards(2)
        assertEquals(listOf(77L), e.posted[1].pingRoles)
    }

    @Test
    fun aSecondFlagOfTheSameUserOnlyDeletes() = runBlocking {
        val e = Env()
        e.pipeline.onMessage(baseMessage(id = 1, content = scam, author = 600), false)
        e.waitForCards(1)
        e.pipeline.onMessage(baseMessage(id = 2, content = "$scam again", author = 600), false)
        assertEquals(listOf(1L, 2L), e.gateway.deleted.map { it.second })
        assertEquals(1, e.gateway.timeouts.size)
        assertEquals(1, e.actions(600).size)
        // The follow-up card is Delete-only and waits to be merged, behind the first.
        assertEquals(1, e.cards.queued(G))
        assertEquals(1, e.posted.size)
    }

    @Test
    fun logOnlyModeFlagsWithoutActing() = runBlocking {
        val e = Env()
        e.settings { it.copy(actionsEnabled = false) }
        e.pipeline.onMessage(baseMessage(content = scam, author = 600), false)
        assertTrue(e.gateway.deleted.isEmpty())
        assertTrue(e.gateway.timeouts.isEmpty())
        e.waitForCards(1)
        val card = e.posted.single()
        assertEquals(ScanAction.LOG, card.action)
        assertEquals(1_100_000_000_000_000_000, card.messageId)
        val stats = ScanStatsRepo(e.db).scanStats(G, nowUnix())
        assertEquals(1, stats.today.flagged)
        assertEquals(0, stats.today.acted)
    }

    @Test
    fun noCardIsQueuedBelowLogLevelOneButTheActionStillRuns() = runBlocking {
        val e = Env(logLevel = 0)
        e.pipeline.onMessage(baseMessage(content = scam, author = 600), false)
        assertEquals(1, e.gateway.deleted.size)
        assertEquals(0, e.cards.queued(G))
        delay(200)
        assertTrue(e.posted.isEmpty())
    }

    @Test
    fun failedDiscordCallsEndUpOnTheCard() = runBlocking {
        val e = Env()
        e.gateway.punishFails = net.polarsystems.polarbot.moderation.ModException.BotMissingPermission()
        e.pipeline.onMessage(baseMessage(content = scam, author = 600), false)
        e.waitForCards(1)
        val card = e.posted.single()
        assertEquals(false, card.undoable)
        // Translated, not the key.
        assertTrue(card.actionError != null && !card.actionError.startsWith("err-"), card.actionError)
    }

    @Test
    fun staffExemptRolesDisabledGuildsAndOtherChannelsAreNotScanned() = runBlocking {
        val e = Env()
        RolesRepo(e.db).setRoleLevel(G, 7, Level.MOD)
        e.service.invalidate(G)
        e.pipeline.onMessage(baseMessage(content = scam, author = 600), false) // roles [7]: a moderator
        e.gateway.owner = 600
        e.pipeline.onMessage(baseMessage(content = scam, author = 600).copy(memberRoles = emptyList()), false) // the owner
        e.gateway.owner = OWNER
        e.scan.setExemptRole(G, 8, true)
        e.service.invalidate(G)
        e.pipeline.onMessage(baseMessage(content = scam, author = 601).copy(memberRoles = listOf(8)), false)
        e.settings { it.copy(enabled = false) }
        e.pipeline.onMessage(baseMessage(content = scam, author = 602).copy(memberRoles = emptyList()), false)
        // Bots, DMs and non-edits never reach the settings.
        e.settings { it.copy(enabled = true) }
        e.pipeline.onMessage(baseMessage(content = scam, author = 603).copy(authorIsBot = true), false)
        e.pipeline.onMessage(baseMessage(content = scam, author = 604).copy(guildId = null), false)
        e.pipeline.onMessage(baseMessage(content = scam, author = 605), true)
        assertTrue(e.gateway.deleted.isEmpty())
        assertEquals(0, e.cards.queued(G))
    }

    @Test
    fun anEditedMessageIsScannedAgain() = runBlocking {
        val e = Env()
        e.pipeline.onMessage(baseMessage(content = scam, author = 600).copy(editedAt = nowUnix(), memberRoles = emptyList()), true)
        assertEquals(1, e.gateway.deleted.size)
    }

    @Test
    fun anUpdateWithTheSameTextIsNotRescanned() = runBlocking {
        // Unfurl: the scanned message gets an update with the same content and its old edit timestamp.
        val e = Env()
        e.settings { it.copy(actionsEnabled = false) }
        val created = baseMessage(content = scam, author = 600).copy(memberRoles = emptyList())
        e.pipeline.onMessage(created, false)
        e.pipeline.onMessage(created.copy(editedAt = nowUnix()), true)
        e.waitForCards(1)
        delay(300)
        assertEquals(1, e.posted.size)
        // A real edit of the same message is scanned.
        e.pipeline.onMessage(created.copy(content = "$scam v2", editedAt = nowUnix()), true)
        e.waitForCards(2)
        assertEquals(2, e.posted.size)
    }

    @Test
    fun aPinOfAnOldEditedUncachedMessageIsNotScanned() = runBlocking {
        val e = Env()
        val old = baseMessage(content = scam, author = 600).copy(memberRoles = emptyList(), editedAt = nowUnix() - 3600)
        e.pipeline.onMessage(old, true)
        assertTrue(e.gateway.deleted.isEmpty())
        // A fresh edit of an uncached message is scanned.
        e.pipeline.onMessage(old.copy(id = 77, editedAt = nowUnix() - 5), true)
        assertEquals(listOf(77L), e.gateway.deleted.map { it.second })
    }

    @Test
    fun anExemptRoleTheCacheDoesNotKnowStillExemptsTheAuthor() = runBlocking {
        val e = Env()
        e.scan.setExemptRole(G, 4242, true) // not in the fake's role cache either
        e.service.invalidate(G)
        e.pipeline.onMessage(baseMessage(content = scam, author = 600).copy(memberRoles = listOf(4242)), false)
        assertTrue(e.gateway.deleted.isEmpty())
    }

    @Test
    fun withIncompleteRolesTheAuthorIsOnlyDeletedNeverPunished() = runBlocking {
        val e = Env()
        e.pipeline.onMessage(baseMessage(content = scam, author = 600).copy(memberRoles = emptyList(), rolesComplete = false), false)
        assertEquals(1, e.gateway.deleted.size)
        assertTrue(e.gateway.timeouts.isEmpty())
        assertTrue(e.actions(600).isEmpty())
    }

    @Test
    fun anUncachedHigherRoleStopsThePunishment() = runBlocking {
        val e = Env()
        e.gateway.memberRoles[600] = listOf(HIGH_ROLE)
        e.gateway.cachedRoles = e.gateway.cachedRoles - HIGH_ROLE
        e.pipeline.onMessage(baseMessage(content = scam, author = 600).copy(memberRoles = emptyList()), false)
        assertEquals(1, e.gateway.deleted.size)
        assertTrue(e.gateway.timeouts.isEmpty())
    }

    @Test
    fun adultLinksAreActedOnOnlyOutsideAgeRestrictedChannels() = runBlocking {
        val e = Env(adult = ThreatIndex.fromText("adult.example\n"), lowThresholds = false)
        e.settings { it.copy(nsfwAction = NsfwAction.DELETE) }
        e.gateway.channels[20] = ChannelInfo(false, false, null)
        e.gateway.channels[21] = ChannelInfo(false, true, null)
        val link = "see https://adult.example/page"
        e.pipeline.onMessage(baseMessage(id = 1, content = link, author = 600, channel = 21).copy(memberRoles = emptyList()), false)
        assertTrue(e.gateway.deleted.isEmpty())
        e.pipeline.onMessage(baseMessage(id = 2, content = link, author = 600, channel = 20).copy(memberRoles = emptyList()), false)
        assertEquals(listOf(2L), e.gateway.deleted.map { it.second })
        assertTrue(e.gateway.timeouts.isEmpty())
    }

    @Test
    fun everyScanScoreIsLoggedAtLevelNineOnly() = runBlocking {
        val calm = Env(logLevel = 9, lowThresholds = false)
        calm.pipeline.onMessage(baseMessage(content = "good morning everyone", author = 600).copy(memberRoles = emptyList()), false)
        val event = calm.scores.single()
        assertEquals(20L, event.channelId)
        assertEquals(600L, event.userId)
        assertTrue(event.score < 60)

        val quiet = Env(logLevel = 8, lowThresholds = false)
        quiet.pipeline.onMessage(baseMessage(content = "good morning everyone", author = 600).copy(memberRoles = emptyList()), false)
        assertTrue(quiet.scores.isEmpty())
    }
}
