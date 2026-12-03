package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.Warning
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WarnCommandsTest {
    private val tr = CommandDefs.translator

    private fun warning(id: Long, reason: String) = Warning(id, 1, 2, 3, reason, 1_700_000_000 + id)

    @Test
    fun warningsEmbedListsAtMostTenWithinLimits() {
        val list = (1L..15L).map { warning(it, "ä😀".repeat(400)) }
        for (loc in Locale.entries) {
            val e = warningsEmbed(tr, loc, "filip", 15, list)
            val desc = e.description!!
            assertEquals(MAX_WARNINGS_LISTED, desc.split("`#").size - 1)
            assertTrue(desc.length <= MessageEmbed.DESCRIPTION_MAX_LENGTH)
            assertTrue(e.title!!.contains("filip") && e.title!!.contains("15"), e.title)
            val footer = e.footer!!.text!!
            assertTrue(footer.contains("10") && footer.contains("15"), footer)
        }
        val small = warningsEmbed(tr, Locale.EN, "filip", 2, list.take(2))
        assertNull(small.footer)
        // The database returns at most 25 rows; title and footer use the real total.
        val big = warningsEmbed(tr, Locale.EN, "filip", 40, list)
        assertTrue(big.title!!.contains("40"))
        assertTrue(big.footer!!.text!!.contains("10") && big.footer!!.text!!.contains("40"))
        assertTrue(tr.has("warnings-empty"))
    }

    @Test
    fun warningsEmbedUsesAtLeastTheListLengthAsTotal() {
        val e = warningsEmbed(tr, Locale.EN, "filip", 0, (1L..3L).map { warning(it, "r") })
        assertTrue(e.title!!.contains("3"), e.title)
        assertNull(e.footer)
    }

    @Test
    fun warningsEmbedEntryShape() {
        val e = warningsEmbed(tr, Locale.EN, "filip", 1, listOf(warning(7, "  spam  ")))
        assertEquals("`#7` <t:1700000007:d> · <@3>\nspam", e.description)
    }

    @Test
    fun emptyHistoryHasItsOwnMessage() {
        val text = warningsEmptyText(tr, Locale.EN, 42)
        assertTrue(text.contains("<@42>"), text)
        assertTrue(!text.startsWith("warnings-"))
    }

    @Test
    fun warnRequestIsAWarnWithTheReasonAndNoDuration() {
        val r = warnRequest(5, "be nice")
        assertEquals(ActionRequest(ModActionKind.WARN, 5, "be nice", null, 0), r)
    }

    @Test
    fun definesWarnAndWarnings() {
        assertEquals(listOf("warn", "warnings"), WarnCommands.data.map { it.name })
        assertTrue(WarnCommands.handles("warnings") && !WarnCommands.handles("modlog"))
        val warn = WarnCommands.data.first { it.name == "warn" } as SlashCommandData
        assertEquals(listOf("user", "reason"), warn.options.map { it.name })
        assertTrue(warn.options.all { it.isRequired })
        assertEquals(500, warn.options[1].maxLength)
        assertNotNull(warn.contexts)
    }
}
