package net.polarsystems.polarbot.scanner

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the pure tests of `scanner/components.rs`. */
class ComponentsTest {
    private val tr = Translator()

    private fun button(verb: ButtonVerb) = CardButton(verb, -1L /* u64::MAX */, ScanAction.HACKED, 100)

    @Test
    fun customIdRoundtripFits100CharsAndRejectsGarbage() {
        for (verb in ButtonVerb.entries) for (action in ScanAction.ALL) for (score in listOf(0, 7, 60, 100)) {
            for (user in listOf(1L, 123_456_789_012_345_678L, -1L)) {
                val b = CardButton(verb, user, action, score)
                val id = b.toCustomId()
                assertTrue(id.length <= CUSTOM_ID_MAX, id)
                assertTrue(id.startsWith(CUSTOM_ID_PREFIX))
                assertEquals(b, CardButton.parse(id), id)
            }
        }
        assertEquals("scan:undo:18446744073709551615:hack:100", button(ButtonVerb.UNDO).toCustomId())
        for (bad in listOf(
            "", "scan:", "scan:yes", "scan:yes:1:log", "scan:yes:1:log:60:extra", "scan:yes:1:log:60:",
            "scan:maybe:1:log:60", "scan:YES:1:log:60", "scan:yes:0:log:60", "scan:yes:01:log:60", "scan:yes:+1:log:60",
            "scan:yes:-1:log:60", "scan:yes: 1:log:60", "scan:yes:18446744073709551616:log:60", "scan:yes:1:delete:60",
            "scan:yes:1:log:101", "scan:yes:1:log:060", "scan:yes:1:log:00", "scan:yes:1:log:-0", "scan:yes:1:log:6O",
            "scan:yes:1:log:", "scan:yes::log:60", "Scan:yes:1:log:60", "other:yes:1:log:60", "scan:yes:1:log:60\n",
            "scan:yes:１:log:60",
        )) assertNull(CardButton.parse(bad), bad)
        assertNull(CardButton.parse("scan:yes:1:log:60" + " ".repeat(100)))
    }

    private fun cardMessage(bot: Long, guild: Long, components: Boolean): PressMessage {
        val card = buildCard(
            tr, Locale.EN,
            CardInput(guild, 20, 30, 40, 70, ScanAction.LOG, "free nitro", emptyList(), emptyList(), emptyList(), 0, emptyList(), null, false),
        )
        return PressMessage(900, 800, bot, null, "", card.embed, if (components) card.rows else emptyList(), 1_792_490_400)
    }

    private fun press(msg: PressMessage?, b: CardButton?, level: Level): Result<ButtonVerb> =
        runCatching { checkPress(tr, Locale.EN, 1, 10, b, msg, level).first.verb }

    private fun key(r: Result<ButtonVerb>) = (r.exceptionOrNull() as ModException).key

    @Test
    fun alreadyHandledCardRejected() {
        val yes = CardButton(ButtonVerb.YES, 40, ScanAction.LOG, 70)
        val fresh = cardMessage(1, 10, true)
        assertEquals(ButtonVerb.YES, press(fresh, yes, Level.MOD).getOrThrow())

        // After a press every button is disabled: a second press is rejected.
        val (embed, rows) = markHandled(tr, Locale.EN, fresh.embed!!, fresh.rows, 5, "done")
        val handled = fresh.copy(embed = embed, rows = rows)
        assertEquals("scan-btn-already-handled", key(press(handled, yes, Level.ADMIN)))
        assertEquals("scan-btn-already-handled", key(press(cardMessage(1, 10, false), yes, Level.MOD)))

        // Level, guild, author and garbage checks.
        assertEquals("err-insufficient-level", key(press(fresh, yes, Level.USER)))
        assertEquals("scan-btn-wrong-guild", key(press(cardMessage(1, 11, true), yes, Level.OWNER)))
        assertEquals("scan-btn-invalid", key(press(cardMessage(2, 10, true), yes, Level.OWNER)))
        assertEquals("scan-btn-invalid", key(press(fresh, null, Level.OWNER)))
        assertEquals("scan-btn-invalid", key(press(null, yes, Level.OWNER)))
        assertEquals("scan-btn-invalid", key(press(fresh.copy(embed = null), yes, Level.OWNER)))
    }

    @Test
    fun offerPressReadsJumpLink() {
        val act = CardButton(ButtonVerb.ACT, 40, ScanAction.TIMEOUT, 70)
        var msg = cardMessage(1, 10, true).copy(embed = null)
        msg = msg.copy(content = "Delete it? ${jumpLink(10, 20, 30)}")
        assertEquals(ButtonVerb.ACT, press(msg, act, Level.MOD).getOrThrow())
        msg = msg.copy(content = "Delete it? ${jumpLink(11, 20, 30)}")
        assertEquals("scan-btn-wrong-guild", key(press(msg, act, Level.MOD)))
        msg = msg.copy(content = "Delete it?")
        assertEquals("scan-btn-invalid", key(press(msg, act, Level.MOD)))
    }

    @Test
    fun officialAndOddDomainsNeverListed() {
        val domains = listOf("evil.example", "discord.com", "cdn.discordapp.com", "sub.evil.example", "", "steamcommunity.com", "free-nitro.ru")
        assertEquals(listOf("evil.example", "free-nitro.ru"), listableDomains(domains))
    }

    @Test
    fun scamBlocksOnlyRiskyDomainsReadFromTheCard() {
        val card = buildCard(
            tr, Locale.EN,
            CardInput(
                10, 20, null, 40, 95, ScanAction.DELETE, "free nitro", emptyList(),
                listOf("twitter.com", "free-nitro.example", "github.com", "discord.com"),
                listOf("free-nitro.example", "discord.com"), 0, emptyList(), null, false,
            ),
        )
        val data = readCard(tr, Locale.EN, card.embed)!!
        assertEquals(listOf("free-nitro.example", "discord.com"), data.riskyDomains)
        assertEquals(4, data.domains.size)
        // Decoys are never blocked, and official domains not even when marked risky.
        assertEquals(listOf("free-nitro.example"), listableDomains(data.riskyDomains))
    }

    @Test
    fun buttonKeysExist() {
        for (key in listOf(
            "scan-btn-invalid", "scan-btn-wrong-guild", "scan-btn-already-handled", "scan-btn-outcome-yes", "scan-btn-outcome-no",
            "scan-btn-outcome-blocked", "scan-btn-outcome-lifted-timeout", "scan-btn-outcome-lifted-ban",
            "scan-btn-outcome-nothing-to-undo", "scan-btn-outcome-failed", "scan-btn-offer", "scan-btn-act-done",
            "scan-card-btn-act", "err-guild-only", "err-insufficient-level",
        )) assertTrue(tr.has(key), "missing $key")
    }

    @Test
    fun notScamRemovesTheRecordedPunishmentKind() {
        assertNull(recordedKind(ScanAction.LOG))
        assertNull(recordedKind(ScanAction.DELETE))
        assertEquals(ModActionKind.TIMEOUT, recordedKind(ScanAction.TIMEOUT))
        assertEquals(ModActionKind.TIMEOUT, recordedKind(ScanAction.HACKED))
        assertEquals(ModActionKind.KICK, recordedKind(ScanAction.KICK))
        assertEquals(ModActionKind.BAN, recordedKind(ScanAction.BAN))
    }
}
