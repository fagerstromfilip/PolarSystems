package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RegistrationTest {
    private val guildOnly = Jda.slash("ban", "Ban")
        .setContexts(InteractionContextType.GUILD)
        .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
    private val userInstall = Jda.slash("gif", "Gif")
        .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
        .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)
    private val menu = Jda.message("Make GIF")
        .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)

    @Test
    fun withoutDevGuildEverythingIsGlobal() {
        val plan = planRegistration(listOf(guildOnly, userInstall, menu), null)
        assertNull(plan.guildId)
        assertEquals(listOf("ban", "gif", "Make GIF"), plan.global.map { it.name })
        assertEquals(emptyList(), plan.guild)
    }

    @Test
    fun withDevGuildUserInstallStaysGlobal() {
        val plan = planRegistration(listOf(guildOnly, userInstall, menu), 42L)
        assertEquals(42L, plan.guildId)
        assertEquals(listOf("gif", "Make GIF"), plan.global.map { it.name })
        assertEquals(listOf("ban"), plan.guild.map { it.name })
    }

    @Test
    fun emptyRegistryIsFine() {
        val plan = planRegistration(emptyList(), 42L)
        assertEquals(emptyList(), plan.global)
        assertEquals(emptyList(), plan.guild)
    }

    @Test
    fun devGuildZeroIsRejected() {
        val e = assertFailsWith<IllegalArgumentException> { planRegistration(listOf(guildOnly), 0L) }
        assertEquals("discord.dev_guild_id must not be 0", e.message)
    }

    @Test
    fun routingMirrorsRustDispatchOrder() {
        // Open commands first, even outside a guild; otherwise outside a guild: refusal.
        assertEquals(Route.Open, routeFor(isOpen = true, inGuild = false))
        assertEquals(Route.Open, routeFor(isOpen = true, inGuild = true))
        assertEquals(Route.GuildOnly, routeFor(isOpen = false, inGuild = false))
        assertEquals(Route.Guild, routeFor(isOpen = false, inGuild = true))
    }

    @Test
    fun failuresEditTheResponseOnceAcknowledged() {
        assertEquals(ErrorReply.Reply, errorReplyFor(acknowledged = false))
        assertEquals(ErrorReply.EditOriginal, errorReplyFor(acknowledged = true))
    }
}
