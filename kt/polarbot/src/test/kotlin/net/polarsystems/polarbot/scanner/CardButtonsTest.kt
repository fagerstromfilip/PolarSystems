package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.DomainList
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NewModAction
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.TrainingVerdict
import net.polarsystems.polarbot.db.count
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.HierarchyError
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.scan.SharedThreatIndex
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val MOD = 5L
private const val MOD_ROLE = 50L
private const val TARGET = 40L

/** A scripted button press; `update` also does what Discord does: the new buttons become the message's fresh state. */
private class FakePress(
    override var message: PressMessage?,
    override val presser: Presser? = Presser(MOD, "mod", emptyList(), emptySet()),
    override val customId: String,
    private val gateway: FakeScanGateway,
    var acks: Boolean = true,
    /** The edit is lost (Discord refused it, the card stays enabled). */
    var updateFails: Boolean = false,
) : ButtonPress {
    override val guildId: Long? = G
    override val guildLocale: String? = null
    val updates = Collections.synchronizedList(mutableListOf<Triple<String?, CardEmbed?, List<ComponentRow>>>())
    val followups = Collections.synchronizedList(mutableListOf<Pair<String, List<ComponentRow>>>())

    override suspend fun acknowledge() = acks

    override suspend fun update(content: String?, embed: CardEmbed?, rows: List<ComponentRow>) {
        if (updateFails) return
        updates += Triple(content, embed, rows)
        message?.let { gateway.freshComponents[it.id] = rows }
    }

    override suspend fun followup(text: String, rows: List<ComponentRow>) {
        followups += text to rows
    }
}

class CardButtonsTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = Translator()

    private inner class Env {
        val db = openTempDb(tmp)
        val scan = ScanRepo(db)
        val modLog = ModLogRepo(db)
        val gateway = FakeScanGateway()
        var now = 1_000L
        val service = ScannerService(db, SharedThreatIndex(), clock = { now })
        val buttons = CardButtons(CardButtonDeps(gateway, service, RolesRepo(db), modLog, scan, tr))

        init {
            GuildsRepo(db).setLogChannel(G, 99)
            RolesRepo(db).setRoleLevel(G, MOD_ROLE, Level.MOD)
            gateway.cachedRoles = gateway.cachedRoles + (MOD_ROLE to net.polarsystems.polarbot.moderation.RoleInfo(5, 0))
            gateway.freshRoles = gateway.cachedRoles
            // Discord's raw view of the presser has the mod role; the press (JDA's cache-filtered copy) does not.
            gateway.memberRoles[MOD] = listOf(MOD_ROLE)
            gateway.memberRoles[TARGET] = listOf(LOW_ROLE)
        }

        fun input(action: ScanAction, content: String = "free nitro at evil.example", messageId: Long? = 30) = CardInput(
            guildId = G, channelId = 20, messageId = messageId, authorId = TARGET, score = 95, action = action, content = content,
            reasons = emptyList(), domains = listOf("twitter.com", "evil.example", "discord.com"),
            riskyDomains = listOf("evil.example", "discord.com"), pingRoles = emptyList(), actionError = null,
            undoable = action == ScanAction.TIMEOUT || action == ScanAction.BAN,
        )

        fun cardMessage(input: CardInput, id: Long = 900, at: Long = nowUnix()): PressMessage {
            val card = buildCard(tr, Locale.EN, input)
            return PressMessage(id, 800, BOT, G, "", card.embed, card.rows, at).also { gateway.freshComponents[id] = card.rows }
        }

        fun press(msg: PressMessage?, verb: ButtonVerb, action: ScanAction, presser: Presser? = Presser(MOD, "mod", emptyList(), emptySet())) =
            FakePress(msg, presser, CardButton(verb, TARGET, action, 95).toCustomId(), gateway)

        fun mods(kind: String) = db.count("SELECT COUNT(*) FROM mod_actions WHERE action = ?", kind)
        fun trainingCount() = db.count("SELECT COUNT(*) FROM training_examples")
        fun blocked() = scan.domains(G).second
    }

    private fun handledText(p: FakePress) = cardField(tr, Locale.EN, p.updates.single().second!!, "scan-card-field-handled")!!

    @Test
    fun scamBlocksRiskyDomainsTrainsAndMarksHandled() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.DELETE))
        val p = e.press(msg, ButtonVerb.YES, ScanAction.DELETE)
        e.buttons.handle(p)
        // evil.example is blocked; the decoy and the official domain are not.
        assertEquals(setOf("evil.example"), e.blocked())
        val handled = handledText(p)
        assertTrue("<@5>" in handled && "confirmed as scam" in handled && "evil.example" in handled, handled)
        assertTrue(isHandled(p.updates.single().third))
        assertTrue(p.followups.isEmpty(), "a Delete card gets no offer")
        val training = e.scan.exportTrainingExamples().single()
        assertEquals(TrainingVerdict.VIOLATION, training.verdict)
        assertEquals("scam", training.category)
        assertTrue("evil.example" in training.text)
    }

    @Test
    fun trainingTextIsAnonymisedWithTheTargetsNames() = runBlocking {
        val e = Env()
        e.gateway.members[TARGET] = MemberInfo(listOf(LOW_ROLE), null, listOf("Mallory", "mallory_x"))
        val msg = e.cardMessage(e.input(ScanAction.DELETE, content = "hi it is Mallory <@123> id 175928847299117063"))
        e.buttons.handle(e.press(msg, ButtonVerb.NO, ScanAction.DELETE))
        val t = e.scan.exportTrainingExamples().single()
        assertEquals(TrainingVerdict.OK, t.verdict)
        assertFalse("Mallory" in t.text || "<@123>" in t.text || "1759" in t.text, t.text)
        assertTrue("[name]" in t.text && "[user]" in t.text && "[id]" in t.text, t.text)
    }

    @Test
    fun namesFallBackToTheUserLookupWhenNotAMember() = runBlocking {
        val e = Env()
        e.gateway.members[TARGET] = null
        e.gateway.userNameList = listOf("Mallory")
        e.buttons.handle(e.press(e.cardMessage(e.input(ScanAction.DELETE, content = "this is Mallory")), ButtonVerb.YES, ScanAction.DELETE))
        assertFalse("Mallory" in e.scan.exportTrainingExamples().single().text)
    }

    @Test
    fun emptyContentStoresNoTrainingExample() = runBlocking {
        val e = Env()
        e.buttons.handle(e.press(e.cardMessage(e.input(ScanAction.DELETE, content = " \n  ")), ButtonVerb.YES, ScanAction.DELETE))
        assertEquals(0, e.trainingCount())
    }

    @Test
    fun notScamListsNothingAndRemovesThePunishmentRow() = runBlocking {
        val e = Env()
        e.modLog.insertModAction(NewModAction(G, BOT, TARGET, ModActionKind.TIMEOUT, "PolarBot scanner: score 95", Duration.ofHours(1)))
        e.gateway.members[TARGET] = MemberInfo(listOf(LOW_ROLE), nowUnix() + 3600, emptyList())
        val msg = e.cardMessage(e.input(ScanAction.TIMEOUT))
        val p = e.press(msg, ButtonVerb.NO, ScanAction.TIMEOUT)
        e.buttons.handle(p)
        assertTrue(e.blocked().isEmpty())
        assertEquals(0, e.mods("timeout"), "the scanner's own row is gone")
        assertEquals(1, e.mods("untimeout"))
        assertEquals(listOf(TARGET), e.gateway.untimeouts.map { it.first })
        assertEquals(TrainingVerdict.OK, e.scan.exportTrainingExamples().single().verdict)
        assertTrue("timeout lifted" in handledText(p))
    }

    @Test
    fun undoLiftsABanAndRecordsTheModerator() = runBlocking {
        val e = Env()
        val p = e.press(e.cardMessage(e.input(ScanAction.BAN)), ButtonVerb.UNDO, ScanAction.BAN)
        e.buttons.handle(p)
        assertEquals(listOf(TARGET), e.gateway.unbans.map { it.first })
        assertEquals(1, e.mods("unban"))
        assertEquals(0, e.trainingCount(), "Undo trains nothing")
        assertTrue("ban lifted" in handledText(p))
    }

    @Test
    fun undoWithNothingToUndoSaysSo() = runBlocking {
        val e = Env()
        e.gateway.banned = false
        val p = e.press(e.cardMessage(e.input(ScanAction.BAN)), ButtonVerb.UNDO, ScanAction.BAN)
        e.buttons.handle(p)
        assertTrue("nothing to undo" in handledText(p))
        assertEquals(0, e.mods("unban"))
        // An expired timeout and a missing member are nothing to undo as well.
        val p2 = e.press(e.cardMessage(e.input(ScanAction.TIMEOUT), id = 901), ButtonVerb.UNDO, ScanAction.TIMEOUT)
        e.buttons.handle(p2)
        assertTrue("nothing to undo" in handledText(p2))
        assertTrue(e.gateway.untimeouts.isEmpty())
    }

    @Test
    fun aFailedLiftIsShownOnTheCardAndTheCardStillClosed() = runBlocking {
        val e = Env()
        e.gateway.punishFails = ModException.BotMissingPermission()
        val p = e.press(e.cardMessage(e.input(ScanAction.BAN)), ButtonVerb.UNDO, ScanAction.BAN)
        e.buttons.handle(p)
        assertTrue("failed" in handledText(p), handledText(p))
    }

    @Test
    fun confirmingALogOnlyCardOffersDeleteAndTimeOut() = runBlocking {
        val e = Env()
        val p = e.press(e.cardMessage(e.input(ScanAction.LOG)), ButtonVerb.YES, ScanAction.LOG)
        e.buttons.handle(p)
        val (text, rows) = p.followups.single()
        assertTrue(jumpLink(G, 800 - 780, 30) in text && "<@40>" in text, text)
        assertEquals("scan:act:40:to:95", rows.single().buttons.single().customId)
        // No message left: no offer.
        val p2 = e.press(e.cardMessage(e.input(ScanAction.LOG, messageId = null), id = 901), ButtonVerb.YES, ScanAction.LOG)
        e.buttons.handle(p2)
        assertTrue(p2.followups.isEmpty())
    }

    private fun offerMessage(e: Env): PressMessage {
        val rows = listOf(ComponentRow(listOf(button("scan:act:40:to:95", "Delete & time out", ButtonStyle.DANGER))))
        return PressMessage(950, 800, BOT, G, "Only a log was made. ${jumpLink(G, 20, 30)}", null, rows, nowUnix())
    }

    @Test
    fun actDeletesTheMessageAndTimesTheAuthorOut() = runBlocking {
        val e = Env()
        val p = e.press(offerMessage(e), ButtonVerb.ACT, ScanAction.TIMEOUT)
        e.buttons.handle(p)
        assertEquals(listOf(Triple(20L, 30L, "mod: PolarBot scanner: score 95")), e.gateway.deleted)
        assertEquals(TARGET, e.gateway.timeouts.single().first)
        assertEquals(1, e.mods("timeout"))
        assertEquals(MOD, e.db.count("SELECT moderator_id FROM mod_actions WHERE action = 'timeout'"))
        val (content, embed, rows) = p.updates.single()
        assertEquals("Message deleted and <@40> timed out.", content)
        assertEquals(null, embed)
        assertTrue(isHandled(rows))
    }

    @Test
    fun actRefusedWhenTheTargetOutranksTheModerator() = runBlocking {
        val e = Env()
        e.gateway.memberRoles[TARGET] = listOf(HIGH_ROLE)
        val p = e.press(offerMessage(e), ButtonVerb.ACT, ScanAction.TIMEOUT)
        e.buttons.handle(p)
        assertTrue(e.gateway.deleted.isEmpty() && e.gateway.timeouts.isEmpty())
        assertEquals(0, e.mods("timeout"))
        assertTrue("failed" in p.updates.single().first!!, p.updates.single().first)
    }

    @Test
    fun actNeedsModLevelNotJustAnyUser() = runBlocking {
        val e = Env()
        e.gateway.memberRoles[MOD] = emptyList()
        val p = e.press(offerMessage(e), ButtonVerb.ACT, ScanAction.TIMEOUT)
        e.buttons.handle(p)
        assertTrue(e.gateway.timeouts.isEmpty() && e.gateway.deleted.isEmpty())
        assertEquals(tr.t(Locale.EN, "err-insufficient-level", mapOf("required" to "mod")), p.followups.single().first)
    }

    @Test
    fun checkCardTimeoutHierarchy() = runBlocking {
        val e = Env()
        val roles = RolesRepo(e.db)
        val mod = Presser(MOD, "mod", listOf(MOD_ROLE), emptySet())
        checkCardTimeout(e.gateway, roles, G, mod, TARGET, listOf(LOW_ROLE))
        assertEquals(HierarchyError.TARGET_OUTRANKS_ACTOR, assertFailsWith<ModException.Hierarchy> { checkCardTimeout(e.gateway, roles, G, mod, TARGET, listOf(HIGH_ROLE)) }.error)
        assertEquals(HierarchyError.TARGET_IS_OWNER, assertFailsWith<ModException.Hierarchy> { checkCardTimeout(e.gateway, roles, G, mod, OWNER, listOf(LOW_ROLE)) }.error)
        assertEquals(HierarchyError.SELF_TARGET, assertFailsWith<ModException.Hierarchy> { checkCardTimeout(e.gateway, roles, G, mod, MOD, listOf(MOD_ROLE)) }.error)
        assertFailsWith<ModException.InsufficientLevel> { checkCardTimeout(e.gateway, roles, G, mod.copy(roles = emptyList()), TARGET, listOf(LOW_ROLE)) }
        // An administrator is Owner-level regardless of mapped roles.
        checkCardTimeout(e.gateway, roles, G, Presser(MOD, "a", listOf(MOD_ROLE), setOf(Permission.ADMINISTRATOR)), TARGET, listOf(LOW_ROLE))
    }

    @Test
    fun aLowLevelPresserChangesNothing() = runBlocking {
        val e = Env()
        e.gateway.memberRoles[MOD] = emptyList()
        val p = e.press(e.cardMessage(e.input(ScanAction.DELETE)), ButtonVerb.YES, ScanAction.DELETE)
        e.buttons.handle(p)
        assertTrue(p.updates.isEmpty())
        assertTrue(e.blocked().isEmpty() && e.trainingCount() == 0L)
        assertEquals(tr.t(Locale.EN, "err-insufficient-level", mapOf("required" to "mod")), p.followups.single().first)
    }

    @Test
    fun theRawRolesDecideEvenIfTheCachedCopyHasNone() = runBlocking {
        val e = Env()
        // Presser.roles (JDA's copy) is empty; Discord's raw roles carry the mod role: allowed.
        val p = e.press(e.cardMessage(e.input(ScanAction.DELETE)), ButtonVerb.YES, ScanAction.DELETE, Presser(MOD, "mod", emptyList(), emptySet()))
        e.buttons.handle(p)
        assertEquals(1, p.updates.size)
    }

    @Test
    fun garbageAndForeignMessagesAreRefused() = runBlocking {
        val e = Env()
        val good = e.cardMessage(e.input(ScanAction.DELETE))
        // The card message is gone: nothing to act on.
        val gone = e.press(null, ButtonVerb.YES, ScanAction.DELETE)
        e.buttons.handle(gone)
        assertEquals(tr.t(Locale.EN, "scan-btn-invalid"), gone.followups.single().first)
        // A foreign author, a bad custom id, a DM press.
        val foreign = e.press(good.copy(authorId = 77), ButtonVerb.YES, ScanAction.DELETE)
        e.buttons.handle(foreign)
        assertEquals(tr.t(Locale.EN, "scan-btn-invalid"), foreign.followups.single().first)
        val bad = FakePress(good, customId = "scan:yes:0:del:95", gateway = e.gateway)
        e.buttons.handle(bad)
        assertEquals(tr.t(Locale.EN, "scan-btn-invalid"), bad.followups.single().first)
        val dm = FakePress(good, presser = null, customId = CardButton(ButtonVerb.YES, TARGET, ScanAction.DELETE, 95).toCustomId(), gateway = e.gateway)
        e.buttons.handle(dm)
        assertEquals(tr.t(Locale.EN, "err-guild-only"), dm.followups.single().first)
        assertTrue(e.blocked().isEmpty() && e.trainingCount() == 0L)
    }

    @Test
    fun anUnacknowledgedPressDoesNothing() = runBlocking {
        val e = Env()
        val p = e.press(e.cardMessage(e.input(ScanAction.DELETE)), ButtonVerb.YES, ScanAction.DELETE)
        p.acks = false
        e.buttons.handle(p)
        assertTrue(p.updates.isEmpty() && p.followups.isEmpty() && e.blocked().isEmpty())
    }

    /** Review Focus 4: the same card pressed twice, one after the other (the second press still shows the old buttons). */
    @Test
    fun aSecondPressOfTheSameCardIsRefusedAndActsNothing() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.BAN))
        val first = e.press(msg, ButtonVerb.UNDO, ScanAction.BAN)
        e.buttons.handle(first)
        assertEquals(1, first.updates.size)
        // The interaction was created before the edit landed: its snapshot is the old, enabled card.
        val second = e.press(msg, ButtonVerb.UNDO, ScanAction.BAN)
        e.buttons.handle(second)
        assertTrue(second.updates.isEmpty())
        assertEquals(tr.t(Locale.EN, "scan-btn-already-handled"), second.followups.single().first)
        // A different verb of the same card is refused too.
        val third = e.press(msg, ButtonVerb.YES, ScanAction.BAN)
        e.buttons.handle(third)
        assertEquals(tr.t(Locale.EN, "scan-btn-already-handled"), third.followups.single().first)
        assertEquals(1, e.gateway.unbans.size)
        assertEquals(1, e.mods("unban"))
        assertEquals(0, e.trainingCount())
        assertTrue(e.blocked().isEmpty())
    }

    /** Review Focus 4: two moderators press at the same moment; the claim lets exactly one act. */
    @Test
    fun concurrentPressesActOnce() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.BAN))
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        e.gateway.onWrite = {
            inside.complete(Unit)
            release.await()
        }
        val first = e.press(msg, ButtonVerb.UNDO, ScanAction.BAN)
        val second = e.press(msg, ButtonVerb.UNDO, ScanAction.BAN)
        val a = async(kotlinx.coroutines.Dispatchers.Default) { e.buttons.handle(first) }
        inside.await() // the first press holds the claim, in the middle of its Discord call
        val b = async(kotlinx.coroutines.Dispatchers.Default) { e.buttons.handle(second) }
        b.await()
        assertTrue(second.updates.isEmpty())
        assertEquals(tr.t(Locale.EN, "scan-btn-already-handled"), second.followups.single().first)
        release.complete(Unit)
        a.await()
        assertEquals(1, first.updates.size)
        assertEquals(1, e.gateway.unbans.size)
        assertEquals(1, e.mods("unban"))
        // The claim is released afterwards, but the card is closed: a late press is refused by the fresh buttons.
        e.gateway.onWrite = {}
        val late = e.press(msg, ButtonVerb.UNDO, ScanAction.BAN)
        e.buttons.handle(late)
        assertEquals(tr.t(Locale.EN, "scan-btn-already-handled"), late.followups.single().first)
        assertEquals(1, e.gateway.unbans.size)
    }

    @Test
    fun manyConcurrentPressesActExactlyOnce() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.DELETE))
        val presses = List(8) { e.press(msg, ButtonVerb.YES, ScanAction.DELETE) }
        presses.map { p -> async(kotlinx.coroutines.Dispatchers.Default) { e.buttons.handle(p) } }.awaitAll()
        assertEquals(1, presses.count { it.updates.isNotEmpty() })
        assertEquals(1, e.trainingCount())
        assertEquals(7, presses.count { it.followups.isNotEmpty() })
    }

    @Test
    fun theCardSnapshotIsUsedWhenTheFreshReadFails() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.DELETE))
        e.gateway.freshComponents.clear()
        val p = e.press(msg, ButtonVerb.NO, ScanAction.DELETE)
        e.buttons.handle(p)
        assertEquals(1, p.updates.size)
    }

    @Test
    fun theGatewaySinkPostsTheBuiltCard() = runBlocking {
        val e = Env()
        val sink = GatewayCardSink({ e.gateway }, tr)
        val input = e.input(ScanAction.TIMEOUT).copy(pingRoles = listOf(77L))
        sink.post(99, Locale.EN, input)
        val (channel, card) = e.gateway.posted.single()
        assertEquals(99L, channel)
        assertEquals(buildCard(tr, Locale.EN, input), card)
        assertEquals(listOf(77L), card.mentionRoles)
        assertNotNull(card.content)
    }

    // ---- R3-8: beyond Rust, a handled id is remembered ----

    @Test
    fun aSecondOfferPressAfterTheFirstFinishedIsRefused() = runBlocking {
        val e = Env()
        val offer = offerMessage(e)
        val first = e.press(offer, ButtonVerb.ACT, ScanAction.TIMEOUT)
        e.buttons.handle(first)
        assertEquals(1, e.gateway.timeouts.size)
        // The second click still shows the enabled button (no fresh re-read for offers).
        val second = e.press(offer, ButtonVerb.ACT, ScanAction.TIMEOUT)
        e.buttons.handle(second)
        assertTrue(second.updates.isEmpty())
        assertEquals(tr.t(Locale.EN, "scan-btn-already-handled"), second.followups.single().first)
        assertEquals(1, e.gateway.timeouts.size)
        assertEquals(1, e.gateway.deleted.size)
        assertEquals(1, e.mods("timeout"))
    }

    @Test
    fun aCardPressAfterASilentlyFailedUpdateIsRefused() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.DELETE))
        val first = e.press(msg, ButtonVerb.YES, ScanAction.DELETE).also { it.updateFails = true }
        e.buttons.handle(first)
        assertTrue(first.updates.isEmpty(), "the edit was lost; the buttons are still enabled")
        val second = e.press(msg, ButtonVerb.YES, ScanAction.DELETE)
        e.buttons.handle(second)
        assertEquals(tr.t(Locale.EN, "scan-btn-already-handled"), second.followups.single().first)
        assertTrue(second.updates.isEmpty())
        assertEquals(1, e.trainingCount())
    }

    @Test
    fun aRejectedPressDoesNotMarkTheCardHandled() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.DELETE))
        e.gateway.memberRoles[MOD] = emptyList()
        e.buttons.handle(e.press(msg, ButtonVerb.YES, ScanAction.DELETE))
        assertFalse(e.service.wasHandled(msg.id))
        e.gateway.memberRoles[MOD] = listOf(MOD_ROLE)
        val ok = e.press(msg, ButtonVerb.YES, ScanAction.DELETE)
        e.buttons.handle(ok)
        assertEquals(1, ok.updates.size)
    }

    @Test
    fun theHandledRecordExpires() = runBlocking {
        val e = Env()
        val msg = e.cardMessage(e.input(ScanAction.DELETE))
        e.buttons.handle(e.press(msg, ButtonVerb.YES, ScanAction.DELETE).also { it.updateFails = true })
        assertTrue(e.service.wasHandled(msg.id))
        e.now += HANDLED_TTL_MS - 1
        assertTrue(e.service.wasHandled(msg.id))
        e.now += 1
        assertFalse(e.service.wasHandled(msg.id))
        e.service.sweepCaches()
        // After the TTL a press acts again (its buttons are still enabled).
        val again = e.press(msg, ButtonVerb.YES, ScanAction.DELETE)
        e.buttons.handle(again)
        assertEquals(1, again.updates.size)
        assertEquals(2, e.trainingCount())
    }
}
