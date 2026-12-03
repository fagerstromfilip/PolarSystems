package net.polarsystems.polarbot.logging

import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.MAX_LOG_LEVEL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LevelsTest {
    @Test
    fun descriptionKeysExistAndOverflowGetsLevelTen() {
        val tr = CommandDefs.translator
        for (l in LOG_LEVEL_RANGE) {
            val key = levelDescriptionKey(l)
            assertEquals("log-level-$l", key)
            assertTrue(tr.has(key), key)
            assertTrue(tr.t(Locale.EN, key).isNotBlank())
        }
        assertEquals("log-level-10", levelDescriptionKey(11))
        assertEquals("log-level-10", levelDescriptionKey(255))
    }

    @Test
    fun modActionsAreLoggedFromLevelTwo() {
        assertFalse(isModActionLogged(0))
        assertFalse(isModActionLogged(1))
        assertTrue(isModActionLogged(2))
        assertTrue(isModActionLogged(DEFAULT_LOG_LEVEL))
        assertEquals(2, DEFAULT_LOG_LEVEL)
        assertEquals(0..10, LOG_LEVEL_RANGE)
    }

    @Test
    fun levelTableIsMonotonicAndComplete() {
        val events = samples("x", 2)
        // Complete: every variant is sampled once.
        assertEquals(VARIANTS, events.map(::variantIndex).toSet().size)
        assertEquals(VARIANTS, events.size)

        // Every event has a level in 1..=10, and every level 1..=10 adds something.
        val perLevel = IntArray(MAX_LOG_LEVEL + 1)
        for (e in events) {
            val l = minLevel(e)
            assertTrue(l in 1..MAX_LOG_LEVEL, "$e => $l")
            perLevel[l]++
        }
        assertEquals(0, perLevel[0], "level 0 logs nothing")
        for (level in 1..MAX_LOG_LEVEL) assertTrue(perLevel[level] > 0, "level $level adds nothing")

        // Monotonic: a higher level logs everything a lower one does.
        for (e in events) {
            assertFalse(isLogged(0, e))
            for (level in 1 until MAX_LOG_LEVEL) {
                if (isLogged(level, e)) assertTrue(isLogged(level + 1, e), "$e at $level")
            }
            assertTrue(isLogged(MAX_LOG_LEVEL, e))
        }

        // Spot checks against the plan's table.
        fun levelOf(i: Int) = minLevel(events[i])
        assertEquals(1, levelOf(0)) // scanner punishment
        assertEquals(2, levelOf(1)) // bot moderation
        assertEquals(3, levelOf(2)) // flagged
        assertEquals(4, levelOf(7)) // AutoMod
        assertEquals(5, levelOf(12)) // invite use
        assertEquals(6, levelOf(15)) // edit
        assertEquals(7, levelOf(16)) // role change
        assertEquals(8, levelOf(21)) // voice
        assertEquals(9, levelOf(25)) // every scan score
        assertEquals(10, levelOf(30)) // generic gateway event
        // The phase 2 shortcut agrees with the table.
        assertEquals(minLevel(events[1]), MOD_ACTION_MIN_LEVEL)

        // One distinct, translated description per level.
        val keys = (0..MAX_LOG_LEVEL).map(::levelDescriptionKey).toSet()
        assertEquals(MAX_LOG_LEVEL + 1, keys.size)
        for (key in keys) assertTrue(CommandDefs.translator.has(key), "missing $key")
        assertEquals("log-level-10", levelDescriptionKey(200))
    }

    @Test
    fun channelAndActor() {
        val events = samples("x", 1)
        // Scanner events name the author, never the bot.
        assertEquals(300L, events[0].actorId)
        assertEquals(100L, events[0].channelId)
        // Bot moderation is attributed to the moderator.
        assertEquals(400L, events[1].actorId)
        assertEquals(null, events[1].channelId)
        // Audit-log moderation is attributed to the moderator, unknown => null.
        assertEquals(400L, events[3].actorId)
        assertEquals(null, events[4].actorId)
        // Thread events report the thread.
        assertEquals(102L, events[23].channelId)
        // Every message.
        assertEquals(300L, events[26].actorId)
        assertEquals(100L, events[26].channelId)
        assertEquals(null, events[30].channelId)
        assertEquals(null, events[30].actorId)
    }
}

class BotModerationActionTest {
    @Test
    fun actionMustBeAShortWordNotUserText() {
        for (k in net.polarsystems.polarbot.db.ModActionKind.ALL) LogEvent.BotModeration(1, 2, k.asStr(), null, null)
        for (bad in listOf("", "Ban", "ban`x", "@everyone", "a".repeat(33), "ban\n")) {
            assertFailsWith<IllegalArgumentException>(bad) { LogEvent.BotModeration(1, 2, bad, null, null) }
        }
    }
}
