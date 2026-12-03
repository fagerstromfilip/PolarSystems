package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.ModAction
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.moderation.DurationError
import net.polarsystems.polarbot.moderation.ActionOutcome
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ModerationCommandsTest {
    private val tr = CommandDefs.translator

    @Test
    fun deleteMessagesChoiceToSeconds() {
        assertEquals(0, deleteMessageSeconds(null))
        assertEquals(0, deleteMessageSeconds("none"))
        assertEquals(3_600, deleteMessageSeconds("1h"))
        assertEquals(86_400, deleteMessageSeconds("1d"))
        assertEquals(604_800, deleteMessageSeconds("7d"))
        assertFailsWith<ModException> { deleteMessageSeconds("2d") }
    }

    @Test
    fun deleteMessagesChoicesMatchFluentKeys() {
        val ban = ModerationCommands.data.first { it.name == "ban" } as SlashCommandData
        val choices = ban.options.first { it.name == "delete_messages" }.choices
        val keys = listOf("none", "1h", "1d", "7d")
        assertEquals(keys, choices.map { it.asString })
        for ((c, key) in choices.zip(keys)) assertEquals(tr.t(Locale.EN, "cmd-ban-choice-$key"), c.name)
    }

    @Test
    fun definesExactlyTheFiveCommands() {
        assertEquals(listOf("ban", "unban", "kick", "timeout", "untimeout"), ModerationCommands.data.map { it.name })
        assertTrue(ModerationCommands.handles("kick"))
        assertTrue(!ModerationCommands.handles("warn"))
        assertTrue(ModerationCommands.data.none { ModerationCommands.acceptsDm(it.name) })
    }

    @Test
    fun banRequestMapsOptions() {
        val r = banRequest(5L, "  spam ", "1d")
        assertEquals(ActionRequest(ModActionKind.BAN, 5L, "  spam ", null, 86_400), r)
        assertEquals(0, banRequest(5L, null, null).deleteMessageSeconds)
    }

    @Test
    fun simpleRequestsCarryKindAndNoDuration() {
        for (k in listOf(ModActionKind.UNBAN, ModActionKind.KICK, ModActionKind.UNTIMEOUT)) {
            assertEquals(ActionRequest(k, 7L, "r", null, 0), simpleRequest(k, 7L, "r"))
        }
    }

    @Test
    fun timeoutParsesDurationAfterTheLevelCheck() = runBlocking {
        val ok = timeoutRequest({ Level.MOD }, 9L, "1h30m", "why")
        assertEquals(ActionRequest(ModActionKind.TIMEOUT, 9L, "why", Duration.ofMinutes(90), 0), ok)

        // A user without access never learns anything from duration errors.
        assertIs<ModException.InsufficientLevel>(
            assertFailsWith<ModException> { timeoutRequest({ Level.USER }, 9L, "garbage", null) },
        )
        val bad = assertFailsWith<ModException.InvalidDuration> { timeoutRequest({ Level.MOD }, 9L, "garbage", null) }
        assertEquals(DurationError.Invalid, bad.error)
        assertEquals(DurationError.Zero, assertFailsWith<ModException.InvalidDuration> { timeoutRequest({ Level.ADMIN }, 9L, "0s", null) }.error)
        assertEquals(DurationError.TooLong(), assertFailsWith<ModException.InvalidDuration> { timeoutRequest({ Level.OWNER }, 9L, "29d", null) }.error)
        assertEquals(DurationError.Empty, assertFailsWith<ModException.InvalidDuration> { timeoutRequest({ Level.MOD }, 9L, "  ", null) }.error)
        Unit
    }

    @Test
    fun replyIsDoneMessageAndNotLoggedNote() {
        val action = ModAction(1, 10, 20, 30, ModActionKind.KICK, null, null, 0)
        val logged = replyText(tr, Locale.EN, ActionOutcome(action, true))
        assertEquals(net.polarsystems.polarbot.moderation.doneMessage(tr, Locale.EN, action), logged)
        val unlogged = replyText(tr, Locale.EN, ActionOutcome(action, false))
        assertEquals(logged + "\n" + tr.t(Locale.EN, "mod-done-not-logged"), unlogged)
        assertTrue("<@30>" in logged)
    }

    @Test
    fun timeoutReplyMentionsDuration() {
        val action = ModAction(1, 10, 20, 30, ModActionKind.TIMEOUT, null, Duration.ofMinutes(90), 0)
        val text = replyText(tr, Locale.EN, ActionOutcome(action, true))
        assertEquals(net.polarsystems.polarbot.moderation.doneMessage(tr, Locale.EN, action), text)
        assertTrue("<@30>" in text)
    }
}
