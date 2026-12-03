package net.polarsystems.polarbot.moderation

import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.ModAction
import net.polarsystems.polarbot.db.ModActionKind
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EmbedTest {
    private val tr = CommandDefs.translator

    private fun action(kind: ModActionKind, reason: String?, duration: Duration?) =
        ModAction(1, 10, 20, 30, kind, reason, duration, 1_700_000_000)

    @Test
    fun embedTruncatesLongReason() {
        val e = modActionEmbed(action(ModActionKind.BAN, "ö".repeat(5000), null), Locale.EN, tr)
        assertEquals(0xE53935, e.colorRaw)
        assertEquals(tr.t(Locale.EN, "modlog-title-ban"), e.title)
        assertNotNull(e.timestamp)
        assertEquals(1_700_000_000L, e.timestamp!!.toEpochSecond())
        assertEquals(3, e.fields.size)
        assertEquals("<@30>", e.fields[0].value)
        assertEquals("<@20>", e.fields[1].value)
        val reason = e.fields[2].value!!
        assertEquals(EMBED_FIELD_MAX, reason.length)
        assertTrue(reason.endsWith("…"))
        for (f in e.fields) assertTrue(!f.name!!.startsWith("modlog-"), "untranslated ${f.name}")
        assertEquals(listOf(true, true, false), e.fields.map { it.isInline })
    }

    @Test
    fun embedDurationColoursAndNoReason() {
        val noReason = tr.t(Locale.EN, "modlog-no-reason")
        val e = modActionEmbed(action(ModActionKind.TIMEOUT, null, Duration.ofSeconds(5400)), Locale.EN, tr)
        assertEquals(0xFB8C00, e.colorRaw)
        assertEquals(4, e.fields.size)
        assertEquals(noReason, e.fields[2].value)
        assertEquals("1 h 30 min", e.fields[3].value)
        assertEquals(tr.t(Locale.EN, "modlog-field-duration"), e.fields[3].name)

        val w = modActionEmbed(action(ModActionKind.WARN, "", null), Locale.EN, tr)
        assertEquals(noReason, w.fields[2].value)
        assertEquals(0xFDD835, w.colorRaw)
        assertEquals(noReason, modActionEmbed(action(ModActionKind.WARN, " \t ", null), Locale.EN, tr).fields[2].value)

        for ((kind, colour) in listOf(ModActionKind.KICK to 0xFB8C00, ModActionKind.UNBAN to 0x43A047, ModActionKind.UNTIMEOUT to 0x43A047)) {
            assertEquals(colour, modActionEmbed(action(kind, null, null), Locale.EN, tr).colorRaw)
        }
        for (kind in ModActionKind.ALL) {
            val key = "modlog-title-${kind.asStr()}"
            assertTrue(tr.has(key), key)
            assertEquals(key, modlogTitleKey(kind))
        }
    }
}
