package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.ChannelMode
import net.polarsystems.polarbot.db.ChannelRule
import net.polarsystems.polarbot.db.NsfwAction
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.scan.Reason
import net.polarsystems.scan.Signal
import net.polarsystems.scan.SignalKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PipelineTest {
    @Test
    fun messageInputFromSnowflakes() {
        // 175928847299117063 is Discord's documented example: 2016-04-30 11:18:25.796 UTC.
        assertEquals(1_462_015_105, snowflakeUnixSecs(175_928_847_299_117_063))
        assertEquals(1_420_070_400, snowflakeUnixSecs(0))
        // u64::MAX is read unsigned.
        assertEquals(1_420_070_400 + (-1L ushr 22) / 1000, snowflakeUnixSecs(-1))

        val m = baseMessage()
        val names = listOf("free_nitro.exe")
        val input = messageInput(m, m.content, names, 2, true)!!
        assertEquals(10, input.guildId)
        assertEquals(20, input.channelId)
        assertEquals(1_100_000_000_000_000_000, input.messageId)
        assertEquals(175_928_847_299_117_063, input.authorId)
        assertEquals("hello <@1> <@&2> world", input.content)
        assertEquals(names, input.attachmentNames)
        assertEquals(1_462_015_105, input.accountCreatedAt)
        assertEquals(1_792_490_400, input.joinedAt)
        assertEquals(1, input.mentionCount)
        assertEquals(1, input.roleMentionCount)
        assertTrue(input.isEdit)
        assertEquals(2, input.priorPunishments)

        assertNull(messageInput(m.copy(joinedAt = null), "", emptyList(), 0, false)!!.joinedAt)
        assertNull(messageInput(m.copy(guildId = null), "", emptyList(), 0, false))
    }

    @Test
    fun skipRules() {
        val ok = baseMessage()
        assertNull(skipMessage(ok, false))
        val cases = listOf(
            ok.copy(guildId = null) to Skip.NOT_IN_GUILD,
            ok.copy(authorIsBot = true) to Skip.BOT,
            ok.copy(webhook = true) to Skip.WEBHOOK,
            ok.copy(kind = MessageKind.OTHER) to Skip.SYSTEM,
            ok.copy(content = "  ") to Skip.EMPTY,
        )
        for ((m, want) in cases) assertEquals(want, skipMessage(m, false), "$want")
        // Replies are scanned; attachments alone are scanned on create.
        assertNull(skipMessage(ok.copy(kind = MessageKind.REPLY), false))
        val attachment = ok.copy(content = "", attachmentNames = listOf("a.png"))
        assertNull(skipMessage(attachment, false))
        // Edits: only real edits with text.
        assertEquals(Skip.NOT_EDITED, skipMessage(ok, true))
        assertNull(skipMessage(ok.copy(editedAt = nowUnix()), true))
        assertEquals(Skip.EMPTY, skipMessage(attachment.copy(editedAt = nowUnix()), true))

        // Guild rules.
        val (chan, other, threadParent) = Triple(20L, 21L, 22L)
        var cfg = GuildScanConfig.defaults(10)
        val user = listOf(7L)
        assertNull(skipInGuild(cfg, chan, null, user, Level.USER))
        assertEquals(Skip.STAFF, skipInGuild(cfg, chan, null, user, Level.MOD))
        assertEquals(Skip.STAFF, skipInGuild(cfg, chan, null, user, Level.OWNER))
        cfg = cfg.copy(exemptRoles = setOf(7))
        assertEquals(Skip.EXEMPT_ROLE, skipInGuild(cfg, chan, null, user, Level.USER))
        assertNull(skipInGuild(cfg, chan, null, emptyList(), Level.USER))
        cfg = cfg.copy(channelRules = mapOf(chan to ChannelRule.EXEMPT, threadParent to ChannelRule.MONITOR))
        assertEquals(Skip.CHANNEL, skipInGuild(cfg, chan, null, emptyList(), Level.USER))
        assertNull(skipInGuild(cfg, other, null, emptyList(), Level.USER))
        // A thread follows its parent's rule unless it has its own.
        assertEquals(Skip.CHANNEL, skipInGuild(cfg, 99, chan, emptyList(), Level.USER))
        cfg = cfg.copy(settings = cfg.settings.copy(channelMode = ChannelMode.SELECTED))
        assertEquals(Skip.CHANNEL, skipInGuild(cfg, other, null, emptyList(), Level.USER))
        assertNull(skipInGuild(cfg, threadParent, null, emptyList(), Level.USER))
        assertNull(skipInGuild(cfg, 99, threadParent, emptyList(), Level.USER))
        cfg = cfg.copy(settings = cfg.settings.copy(enabled = false))
        assertEquals(Skip.DISABLED, skipInGuild(cfg, threadParent, null, emptyList(), Level.USER))
    }

    @Test
    fun forwardedMessageTextIsScanned() {
        fun snapshot(content: String) = Snapshot(content, listOf("nitro.exe"))
        val fwd = baseMessage().copy(content = "", snapshots = listOf(snapshot("free nitro https://evil.example/x")))
        assertEquals("free nitro https://evil.example/x", scanText(fwd))
        assertEquals(listOf("nitro.exe"), attachmentNames(fwd))
        assertNull(skipMessage(fwd, false))
        val input = messageInput(fwd, scanText(fwd), emptyList(), 0, false)
        assertEquals("free nitro https://evil.example/x".length, input?.content?.length)

        val two = baseMessage().copy(content = " ", snapshots = listOf(snapshot("a"), snapshot(""), snapshot("b")))
        assertEquals("a\nb", scanText(two))
        // Own content wins over the forward.
        val own = baseMessage().copy(snapshots = listOf(snapshot("forwarded")))
        assertEquals("hello <@1> <@&2> world", scanText(own))
    }

    @Test
    fun nsfwActionRespectsSettingsAndScamWinsWhenStronger() {
        var s = ScanSettings.defaults(1)
        assertEquals(ScanAction.DELETE, decideNsfw(s))
        s = s.copy(nsfwAction = NsfwAction.DELETE_TIMEOUT)
        assertEquals(ScanAction.TIMEOUT, decideNsfw(s))
        s = s.copy(nsfwAction = NsfwAction.LOG)
        assertEquals(ScanAction.LOG, decideNsfw(s))
        s = s.copy(nsfwAction = NsfwAction.IGNORE)
        assertNull(decideNsfw(s))
        // Log-only mode: at most a log; scanner off: nothing.
        s = s.copy(actionsEnabled = false, nsfwAction = NsfwAction.DELETE_TIMEOUT)
        assertEquals(ScanAction.LOG, decideNsfw(s))
        s = s.copy(enabled = false)
        assertNull(decideNsfw(s))

        val (log, delete, timeout, ban, hacked) = listOf(ScanAction.LOG, ScanAction.DELETE, ScanAction.TIMEOUT, ScanAction.BAN, ScanAction.HACKED)
        assertNull(combineActions(null, null))
        assertEquals(delete, combineActions(null, delete))
        assertEquals(delete, combineActions(log, delete))
        assertEquals(ban, combineActions(ban, timeout))
        assertEquals(hacked, combineActions(hacked, timeout))
        assertEquals(delete, combineActions(delete, log))
        assertEquals(log, combineActions(log, null))
    }

    @Test
    fun nsfwChannelsAreNeverActedIn() = runBlocking {
        val gw = FakeScanGateway()
        gw.channels[1] = ChannelInfo(false, true, null)
        gw.channels[2] = ChannelInfo(false, false, null)
        gw.channels[3] = ChannelInfo(false, false, null) // no flag: not age-restricted
        gw.channels[4] = ChannelInfo(true, false, 1)
        gw.channels[5] = ChannelInfo(true, false, 2)
        gw.channels[6] = ChannelInfo(true, false, 77) // parent unreadable
        assertTrue(ageRestricted(gw, 1))
        assertFalse(ageRestricted(gw, 2))
        assertFalse(ageRestricted(gw, 3))
        // Threads follow their parent.
        assertTrue(ageRestricted(gw, 4))
        assertFalse(ageRestricted(gw, 5))
        // Anything that cannot be read counts as age-restricted.
        assertTrue(ageRestricted(gw, 6))
        assertTrue(ageRestricted(gw, 99))
    }

    @Test
    fun contentEditRule() {
        val h = EditTracker.hash("hello")
        val now = 1_000_000L
        // Never edited: never an edit (a pin or an unfurl of an unedited message).
        assertFalse(isContentEdit(null, h, null, now))
        assertFalse(isContentEdit(h, h, null, now))
        // Known previous text: it must differ; the timestamp's age does not matter.
        assertTrue(isContentEdit(EditTracker.hash("old"), h, now - 3600, now))
        // Unfurl with the same content (embed added, edited_timestamp still the old edit).
        assertFalse(isContentEdit(h, h, now - 5, now))
        // Nothing known: only a recent edit counts. A pin of an old edited message is not one.
        assertTrue(isContentEdit(null, h, now - RECENT_EDIT_SECS, now))
        assertFalse(isContentEdit(null, h, now - RECENT_EDIT_SECS - 1, now))
        assertNotEquals(EditTracker.hash("a"), EditTracker.hash("b"))
        assertNotEquals(EditTracker.hash("free nitro"), EditTracker.hash("free nitro "))
        assertEquals(EditTracker.hash("same"), EditTracker.hash("same"))
        assertEquals(EditTracker.hash("ünï ✓ 😀"), EditTracker.hash("ünï ✓ 😀"))
        // 128 bits of SHA-256: no two of many distinct texts share a digest.
        assertEquals(10_000, (0 until 10_000).map { EditTracker.hash("message $it") }.toSet().size)
    }

    @Test
    fun editTrackerIsBounded() {
        val t = EditTracker(max = 3)
        fun d(i: Long) = ContentDigest(i, i)
        for (i in 1L..5L) assertNull(t.record(i, d(i)))
        assertNull(t.record(1, d(9))) // the oldest ones were forgotten
        assertEquals(d(5), t.record(5, d(7)))
    }

    @Test
    fun adultReasonComesFirst() {
        fun sig(kind: SignalKind, weight: Float) = Signal(kind, weight, Reason("scan-reason-adult-domain", listOf("domain" to "x.com")))
        val v = listOf(sig(SignalKind.ScamPhrase, 1.0f), sig(SignalKind.AdultDomain, 0.0f), sig(SignalKind.LookalikeDomain, 4.5f))
            .sortedWith(reasonOrder)
        assertEquals(listOf(SignalKind.AdultDomain, SignalKind.LookalikeDomain, SignalKind.ScamPhrase), v.map { it.kind })
    }

    @Test
    fun actedCountsOnlyCompletedDeletions() {
        assertFalse(acted(ScanAction.LOG, false))
        assertFalse(acted(ScanAction.LOG, true))
        for (action in ScanAction.ALL.filter { it.deletes }) {
            assertTrue(acted(action, true), "$action")
            assertFalse(acted(action, false), "$action")
        }
    }

    @Test
    fun cardsOnlyFromLogLevel1() {
        assertFalse(postsCard(0))
        assertTrue(postsCard(1))
        assertTrue(postsCard(10))
    }

    @Test
    fun staffLevels() {
        val mapped = listOf(7L to Level.MOD, 8L to Level.ADMIN)
        val none = emptySet<Permission>()
        assertEquals(Level.USER, authorLevel(false, none, emptyList(), mapped))
        assertEquals(Level.MOD, authorLevel(false, none, listOf(7), mapped))
        assertEquals(Level.ADMIN, authorLevel(false, none, listOf(7, 8), mapped))
        assertEquals(Level.OWNER, authorLevel(true, none, emptyList(), mapped))
        assertEquals(Level.OWNER, authorLevel(false, setOf(Permission.ADMINISTRATOR), emptyList(), mapped))
    }

    @Test
    fun scannerPunishmentsByAction() {
        // Rust also checks the event-log level of these (`min_level`); that table belongs to the logging phase.
        assertNull(punishment(ScanAction.LOG))
        for (action in ScanAction.ALL.filter { it.deletes }) assertTrue(punishment(action) != null, "$action")
        assertEquals(ScannerPunishment.HACKED, punishment(ScanAction.HACKED))
    }

    @Test
    fun reasonLinesTranslatedStrongestFirstAndCapped() {
        fun signal(weight: Float, key: String, args: List<Pair<String, String>>) = Signal(SignalKind.ScamPhrase, weight, Reason(key, args))
        val signals = mutableListOf(
            signal(0.5f, "scan-reason-invite", emptyList()),
            signal(2.0f, "scan-reason-scam-phrase", listOf("phrase" to "free nitro")),
        )
        val tr = Translator()
        val lines = reasonLines(tr, Locale.EN, signals)
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("free nitro"), "$lines")
        assertFalse(lines[0].startsWith("scan-reason"), "$lines")
        repeat(20) { signals += signal(0.1f, "scan-reason-invite", emptyList()) }
        assertEquals(MAX_REASONS, reasonLines(tr, Locale.EN, signals).size)
    }
}
