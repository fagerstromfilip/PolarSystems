package net.polarsystems.polarbot.visibility

import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.polarbot.commands.Commands
import net.polarsystems.polarbot.permissions.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VisibilityTest {
    private fun guildOnly(name: String) = Jda.slash(name, "d")
        .setContexts(InteractionContextType.GUILD).setIntegrationTypes(IntegrationType.GUILD_INSTALL)

    private fun permsOf(c: CommandData): String? =
        (c.toData().toMap()["default_member_permissions"] as String?)

    @Test
    fun alwaysVisibleListAndOpenCommands() {
        assertEquals(listOf("about", "privacy", "help", "ticket", "verify", "unverify"), ALWAYS_VISIBLE)
        for (n in listOf("about", "privacy", "help", "gif", "Make GIF", "8ball")) assertTrue(alwaysVisible(n), n)
        for (n in listOf("ban", "setup", "perms", "lookup")) assertTrue(!alwaysVisible(n), n)
    }

    @Test
    fun defaultMemberPermissionsZeroForGuildCommands() {
        val prepared = prepareCommands(listOf(guildOnly("ban"), guildOnly("setup"), guildOnly("privacy"), Jda.slash("gif", "d")))
        assertEquals(DefaultMemberPermissions.DISABLED, prepared[0].defaultPermissions)
        assertEquals("0", permsOf(prepared[0]))
        assertEquals("0", permsOf(prepared[1]))
        // always visible: untouched
        assertEquals(DefaultMemberPermissions.ENABLED, prepared[2].defaultPermissions)
        assertNull(permsOf(prepared[2]))
        assertNull(permsOf(prepared[3]))
        assertEquals(listOf("ban", "setup", "privacy", "gif"), prepared.map { it.name })
    }

    @Test
    fun everyRegisteredCommandIsPreparedLikeRust() {
        val prepared = prepareCommands(Commands.all())
        assertTrue(prepared.size > ALWAYS_VISIBLE.size)
        for (n in ALWAYS_VISIBLE) assertTrue(prepared.any { it.name == n }, "$n is not registered")
        for (c in prepared) {
            if (alwaysVisible(c.name)) assertNull(permsOf(c), c.name) else assertEquals("0", permsOf(c), c.name)
        }
    }

    @Test
    fun requiredLevelTable() {
        val table = mapOf(
            "about" to null, "privacy" to null, "help" to null, "ticket" to null, "link" to Level.ADMIN, "verify" to null, "unverify" to null, "server" to Level.MOD,
            "ban" to Level.MOD, "unban" to Level.MOD, "kick" to Level.MOD, "timeout" to Level.MOD,
            "untimeout" to Level.MOD, "warn" to Level.MOD, "warnings" to Level.MOD, "modlog" to Level.MOD,
            "setup" to Level.ADMIN, "config" to Level.ADMIN, "perms" to Level.ADMIN,
            "scanner" to Level.MOD, "lookup" to Level.MOD, "purge" to Level.MOD, "slowmode" to Level.MOD, "lock" to Level.MOD, "unlock" to Level.MOD, "raid" to Level.MOD, "note" to Level.MOD, "Analyze with PolarBot" to Level.MOD,
            "unknown-command" to null,
        )
        for ((cmd, want) in table) assertEquals(want, requiredLevel(cmd), cmd)
    }

    @Test
    fun everyRegisteredCommandHasALevel() {
        for (c in Commands.all()) {
            assertEquals(alwaysVisible(c.name), requiredLevel(c.name) == null, "${c.name}: add it to requiredLevel")
        }
    }
}
