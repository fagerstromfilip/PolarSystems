package net.polarsystems.polarbot.raid

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.scanner.BOT
import net.polarsystems.polarbot.scanner.ButtonPress
import net.polarsystems.polarbot.scanner.CardEmbed
import net.polarsystems.polarbot.scanner.ComponentRow
import net.polarsystems.polarbot.scanner.G
import net.polarsystems.polarbot.scanner.PressMessage
import net.polarsystems.polarbot.scanner.Presser
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CARD_ID = 900L

/** A scripted press; `update` also does what Discord does: the new buttons become the card's fresh state. */
private class FakePress(
    override var message: PressMessage?,
    override val customId: String,
    private val env: RaidEnv,
    override val presser: Presser? = Presser(MOD_USER, "mody", emptyList(), emptySet()),
    var acks: Boolean = true,
    var updateFails: Boolean = false,
    override val guildId: Long? = G,
) : ButtonPress {
    override val guildLocale: String? = null
    val updates = Collections.synchronizedList(mutableListOf<Pair<CardEmbed?, List<ComponentRow>>>())
    val followups = Collections.synchronizedList(mutableListOf<String>())

    override suspend fun acknowledge() = acks

    override suspend fun update(content: String?, embed: CardEmbed?, rows: List<ComponentRow>) {
        if (updateFails) return
        updates += embed to rows
        message?.let { env.scanGw.freshComponents[it.id] = rows }
    }

    override suspend fun followup(text: String, rows: List<ComponentRow>) {
        followups += text
    }
}

class RaidButtonsTest {
    @TempDir
    lateinit var tmp: Path

    private fun cardMessage(e: RaidEnv, n: Int = 0, guild: Long? = G, author: Long = BOT): PressMessage {
        val card = e.cards()[n]
        return PressMessage(CARD_ID + n, 800, author, guild, card.content ?: "", card.embed, card.rows, 1L).also { e.scanGw.freshComponents[it.id] = card.rows }
    }

    private fun pressOf(e: RaidEnv, msg: PressMessage?, id: String, presser: Presser? = Presser(MOD_USER, "mody", emptyList(), emptySet())) =
        FakePress(msg, id, e, presser)

    private suspend fun detected(e: RaidEnv, autoLock: Boolean): Long {
        if (autoLock) e.raids.updateSettings(G, autoLock = true)
        e.joins(10)
        return e.raids.state(G)?.startedAt ?: (e.nowSecs * 1000)
    }

    private fun handledField(p: FakePress) = p.updates.single().first!!.fields.single { it.name == "Handled" }.value

    @Test
    fun endRaidModeUnlocksClosesTheCardAndSaysWho() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val p = pressOf(e, cardMessage(e), "raid:end:$at")
        e.buttons().handle(p)
        assertNull(e.raids.state(G))
        assertFalse(e.lockGw.lockedFor(CH_A) || e.lockGw.lockedFor(CH_B))
        assertTrue(handledField(p).let { "<@$MOD_USER>" in it && "unlocked" in it }, handledField(p))
        assertTrue(isRaidCardHandled(p.updates.single().second))
        assertTrue(p.followups.isEmpty())
    }

    @Test
    fun aCardIsSingleUse() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val msg = cardMessage(e)
        val buttons = e.buttons()
        buttons.handle(pressOf(e, msg, "raid:end:$at"))
        val writes = e.lockGw.writes()
        // The second press sees the old message snapshot (still enabled) but Discord's fresh state says closed.
        val second = pressOf(e, msg, "raid:end:$at")
        buttons.handle(second)
        assertEquals(listOf("This card has already been handled."), second.followups)
        assertEquals(writes, e.lockGw.writes())
        assertTrue(second.updates.isEmpty())
    }

    @Test
    fun aLostEditDoesNotAllowAReplay() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val msg = cardMessage(e)
        val buttons = e.buttons()
        buttons.handle(FakePress(msg, "raid:end:$at", e, updateFails = true))
        val second = pressOf(e, msg, "raid:end:$at")
        buttons.handle(second)
        assertEquals(listOf("This card has already been handled."), second.followups)
    }

    @Test
    fun racingPressesActOnce() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val msg = cardMessage(e)
        val buttons = e.buttons()
        val presses = List(8) { pressOf(e, msg, "raid:end:$at") }
        presses.map { async(kotlinx.coroutines.Dispatchers.Default) { buttons.handle(it) } }.awaitAll()
        assertEquals(1, presses.count { it.updates.isNotEmpty() }, "exactly one press acted")
        assertEquals(7, presses.count { it.followups == listOf("This card has already been handled.") })
        assertFalse(e.lockGw.lockedFor(CH_A) || e.lockGw.lockedFor(CH_B))
        assertEquals(1, e.lockGw.calls.count { it == "delete $CH_A $G" }, "the unlock ran once")
    }

    @Test
    fun onlyModsMayPress() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val p = pressOf(e, cardMessage(e), "raid:end:$at", Presser(PLAIN_USER, "pleb", listOf(MOD_ROLE), emptySet())) // JDA's cached roles lie; Discord's raw ones decide
        e.buttons().handle(p)
        assertEquals(1, p.followups.size)
        assertTrue("Moderator" in p.followups.single(), p.followups.single())
        assertNotNull(e.raids.state(G))
        assertTrue(e.lockGw.lockedFor(CH_A))
    }

    @Test
    fun theRawRolesOfDiscordDecideNotJdasCachedOnes() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = false)
        val p = pressOf(e, cardMessage(e), "raid:dismiss:$at", Presser(MOD_USER, "mody", emptyList(), emptySet())) // no cached roles, raw has the mod role
        e.buttons().handle(p)
        assertTrue(p.followups.isEmpty(), p.followups.toString())
        assertTrue(isRaidCardHandled(p.updates.single().second))
    }

    @Test
    fun lockServerStartsRaidModeLocksAndTheCardOffersEndRaidMode() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = false)
        assertNull(e.raids.state(G), "the alert alone did not start raid mode")
        val buttons = e.buttons()
        val lock = pressOf(e, cardMessage(e), "raid:lock:$at")
        buttons.handle(lock)
        assertTrue(e.lockService.serverLocked(G))
        assertTrue(e.lockGw.lockedFor(CH_A))
        val started = e.raids.state(G)!!.startedAt
        val (_, rows) = lock.updates.single()
        assertEquals(listOf("raid:end:$started"), rows.flatMap { it.buttons }.map { it.customId })
        assertTrue(rows.flatMap { it.buttons }.none { it.disabled })
        val on = e.lockGw.posted.single().second
        assertEquals("Raid mode turned on", on.title)
        assertTrue(on.fields.any { it.value == "<@$MOD_USER>" })
        // The new End button works on the same card.
        val withEnd = cardMessage(e).copy(rows = rows)
        e.scanGw.freshComponents[withEnd.id] = rows
        val end = pressOf(e, withEnd, "raid:end:$started")
        buttons.handle(end)
        assertTrue(end.followups.isEmpty(), end.followups.toString())
        assertNull(e.raids.state(G))
        assertFalse(e.lockGw.lockedFor(CH_A))
        assertEquals("Raid mode turned off", e.lockGw.posted.last().second.title)
    }

    @Test
    fun lockServerIsRefusedOnceTheLockButtonIsGone() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = false)
        val buttons = e.buttons()
        val msg = cardMessage(e)
        buttons.handle(pressOf(e, msg, "raid:lock:$at"))
        val writes = e.lockGw.writes()
        val again = pressOf(e, msg, "raid:lock:$at")
        buttons.handle(again) // Discord now shows only End raid mode
        assertEquals(listOf("This card has already been handled."), again.followups)
        assertEquals(writes, e.lockGw.writes())
    }

    @Test
    fun dismissOnlyClosesTheCardAndLaterWavesStillAlert() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = false)
        val p = pressOf(e, cardMessage(e), "raid:dismiss:$at")
        e.buttons().handle(p)
        assertNull(e.raids.state(G))
        assertEquals(0, e.lockGw.writes())
        assertTrue(isRaidCardHandled(p.updates.single().second))
        assertTrue("Dismissed" in handledField(p))
        e.nowMs += 15 * 60_000
        e.joins(10)
        assertEquals(2, e.cards().size)
    }

    @Test
    fun dismissLeavesARunningRaidModeAlone() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = false)
        e.service.startManual(G, RaidActor(MOD_USER, "mody"))
        e.buttons().handle(pressOf(e, cardMessage(e), "raid:dismiss:$at"))
        assertNotNull(e.raids.state(G))
        assertTrue(e.lockService.serverLocked(G))
    }

    @Test
    fun aCardOfAnEndedRaidIsClosedWithoutTouchingAnything() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val msg = cardMessage(e)
        e.service.end(G, null) // /raid off
        val p = pressOf(e, msg, "raid:end:$at")
        e.buttons().handle(p)
        assertTrue("already ended" in handledField(p), handledField(p))
        assertTrue(isRaidCardHandled(p.updates.single().second))
    }

    @Test
    fun anOldCardCannotEndANewerRaid() = runBlocking {
        val e = RaidEnv(tmp)
        val first = detected(e, autoLock = true)
        val oldCard = cardMessage(e)
        e.service.end(G, null)
        e.nowSecs += 600
        e.nowMs += 600_000
        e.joins(10)
        val p = pressOf(e, oldCard, "raid:end:$first")
        e.buttons().handle(p)
        assertTrue(p.followups.isEmpty(), p.followups.toString())
        assertNotNull(e.raids.state(G), "the new raid is still on")
        assertTrue("already ended" in handledField(p))
    }

    @Test
    fun theButtonsStillWorkAfterARestart() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val msg = cardMessage(e)
        e.newService().restore()
        val fresh = e.buttons()
        val p = pressOf(e, msg, "raid:end:$at")
        fresh.handle(p)
        assertNull(e.raids.state(G))
        assertFalse(e.lockGw.lockedFor(CH_A))
        assertTrue(p.followups.isEmpty())
    }

    @Test
    fun theWrongServerAndForeignMessagesAreRefused() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val buttons = e.buttons()
        val other = pressOf(e, cardMessage(e, guild = 77), "raid:end:$at")
        buttons.handle(other)
        assertEquals(listOf("This card belongs to another server."), other.followups)
        val foreign = pressOf(e, cardMessage(e, author = 12345), "raid:end:$at")
        buttons.handle(foreign)
        assertEquals(listOf("This button is no longer valid."), foreign.followups)
        val garbage = pressOf(e, cardMessage(e), "raid:end:x")
        buttons.handle(garbage)
        assertEquals(listOf("This button is no longer valid."), garbage.followups)
        assertNotNull(e.raids.state(G))
        assertTrue(e.lockGw.lockedFor(CH_A))
    }

    @Test
    fun anUnacknowledgedPressDoesNothing() = runBlocking {
        val e = RaidEnv(tmp)
        val at = detected(e, autoLock = true)
        val p = FakePress(cardMessage(e), "raid:end:$at", e, acks = false)
        e.buttons().handle(p)
        assertNotNull(e.raids.state(G))
        assertTrue(p.updates.isEmpty() && p.followups.isEmpty())
    }

    @Test
    fun customIdsRoundTripAndStayShort() {
        for (v in RaidVerb.entries) {
            val b = RaidButton(v, 1_800_000_000L)
            assertEquals(b, RaidButton.parse(b.toCustomId()))
            assertTrue(b.toCustomId().length < 40)
        }
        for (bad in listOf("raid:", "raid:end", "raid:end:", "raid:end:-1", "raid:end:1:2", "raid:nope:1", "scan:end:1", "raid:end:99999999999999999999")) {
            assertNull(RaidButton.parse(bad), bad)
        }
    }
}
