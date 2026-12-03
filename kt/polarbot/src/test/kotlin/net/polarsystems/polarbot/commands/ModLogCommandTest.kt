package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.ModAction
import net.polarsystems.polarbot.db.ModActionKind
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModLogCommandTest {
    private val tr = CommandDefs.translator

    @Test
    fun modlogEmbedListsEntriesTranslated() {
        val actions = (1L..10L).map { i ->
            ModAction(
                i, 1, 2, 3, ModActionKind.ALL[(i % ModActionKind.ALL.size).toInt()],
                if (i % 2 == 0L) "ö🙂".repeat(3000) else null, Duration.ofSeconds(600), 1_700_000_000,
            )
        }
        for (loc in Locale.entries) {
            for (user in listOf(null, "filip")) {
                val e = modlogEmbed(tr, loc, user, actions)
                val desc = e.description!!
                assertEquals(MAX_MODLOG_LISTED, desc.split("`#").size - 1)
                assertTrue(desc.length <= MessageEmbed.DESCRIPTION_MAX_LENGTH)
                assertFalse(desc.contains("modlog-"), desc)
                assertFalse(e.title!!.startsWith("modlog-"))
                assertEquals(user != null, e.title!!.contains("filip"))
            }
        }
        assertTrue(tr.has("modlog-empty") && tr.has("modlog-empty-user"))
    }

    @Test
    fun entryShapeWithAndWithoutReasonAndDuration() {
        val timeout = ModAction(4, 1, 2, 3, ModActionKind.TIMEOUT, " flooding ", Duration.ofSeconds(600), 1_700_000_000)
        val e1 = modlogEmbed(tr, Locale.EN, null, listOf(timeout)).description!!
        assertTrue(e1.startsWith("`#4` <t:1700000000:f> **"), e1)
        assertTrue(e1.contains("<@3> · <@2> · ") && e1.endsWith("\nflooding"), e1)
        val ban = ModAction(5, 1, 2, 3, ModActionKind.BAN, "  ", null, 1_700_000_000)
        val e2 = modlogEmbed(tr, Locale.EN, null, listOf(ban)).description!!
        assertTrue(e2.contains("<@3> · <@2>\n") && e2.endsWith(tr.t(Locale.EN, "modlog-no-reason")), e2)
    }

    @Test
    fun emptyTexts() {
        assertEquals(tr.t(Locale.EN, "modlog-empty"), modlogEmptyText(tr, Locale.EN, null))
        assertTrue(modlogEmptyText(tr, Locale.EN, 9).contains("<@9>"))
    }

    @Test
    fun definesModlogWithOptionalUser() {
        assertEquals(listOf("modlog"), ModLogCommand.data.map { it.name })
        val opt = (ModLogCommand.data.single() as net.dv8tion.jda.api.interactions.commands.build.SlashCommandData).options.single()
        assertEquals("user", opt.name)
        assertFalse(opt.isRequired)
    }
}
