package net.polarsystems.polarbot.moderation

import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.permissions.HierarchyError
import net.polarsystems.polarbot.permissions.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ErrorsTest {
    @Test
    fun httpErrorMapping() {
        assertIs<ModException.BotMissingPermission>(ModException.fromHttpStatus(403, 50013))
        assertIs<ModException.BotMissingPermission>(ModException.fromHttpStatus(403, null))
        assertIs<ModException.BotMissingPermission>(ModException.fromHttpStatus(400, 50013))
        assertIs<ModException.TargetNotMember>(ModException.fromHttpStatus(404, 10007))
        assertIs<ModException.UnknownUser>(ModException.fromHttpStatus(404, 10013))
        assertIs<ModException.Discord>(ModException.fromHttpStatus(500, null))
        assertEquals("discord error: HTTP 500, code 123", ModException.fromHttpStatus(500, 123).message)
    }

    private fun allErrors(): List<ModException> = buildList {
        add(ModException.BotMissingPermission())
        add(ModException.TargetNotMember())
        add(ModException.UnknownUser())
        add(ModException.Discord("x"))
        add(ModException.Db(IllegalStateException("x")))
        add(ModException.InvalidDuration(DurationError.Empty))
        add(ModException.InvalidDuration(DurationError.Invalid))
        add(ModException.InvalidDuration(DurationError.Zero))
        add(ModException.InvalidDuration(DurationError.TooLong(28)))
        for (l in Level.entries) add(ModException.InsufficientLevel(l))
        for (h in HierarchyError.entries) add(ModException.Hierarchy(h))
    }

    @Test
    fun everyErrorKeyExists() {
        val tr = CommandDefs.translator
        for (e in allErrors()) {
            val s = tr.t(Locale.EN, e.key, e.args)
            assertNotEquals(e.key, s, "${e.key} missing")
            assertTrue('{' !in s, "${e.key} unresolved: $s")
        }
        for (lvl in listOf("user", "mod", "admin", "owner")) assertTrue(tr.has("level-$lvl"))
    }

    @Test
    fun errorKeysAndArgs() {
        val e = ModException.InsufficientLevel(Level.ADMIN)
        assertEquals("err-insufficient-level", e.key)
        assertEquals(mapOf("required" to "admin"), e.args)
        val en = CommandDefs.translator.t(Locale.EN, e.key, e.args)
        assertTrue("Admin" in en, en)
        val t = ModException.InvalidDuration(DurationError.TooLong(28))
        assertEquals("err-duration-too-long", t.key)
        assertEquals(mapOf("max_days" to "28"), t.args)
        assertEquals("err-invalid-duration", ModException.InvalidDuration(DurationError.Zero).key)
        assertTrue(ModException.BotMissingPermission().args.isEmpty())
        assertEquals("err-custom", ModException("err-custom").key)
        assertEquals("err-internal", ModException.Discord("boom").key)
        assertEquals("err-internal", ModException.Db(RuntimeException()).key)
        val keys = HierarchyError.entries.map { ModException.Hierarchy(it).key }
        assertEquals(
            listOf("err-self-target", "err-target-owner", "err-target-bot", "err-target-outranks-you", "err-target-outranks-bot"),
            keys,
        )
    }
}
