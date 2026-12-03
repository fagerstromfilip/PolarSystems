package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator

/** The commands to send to Discord: [global] everywhere, [guild] only to [guildId]. */
class RegistrationPlan(val global: List<CommandData>, val guild: List<CommandData>, val guildId: Long?)

/**
 * Without a dev guild every command is global. With one, user-installable commands stay global
 * (they work only when registered globally) and the rest go to the guild so they appear at once.
 * `dev_guild_id = 0` is accepted by the config but rejected here, with Rust's message.
 */
fun planRegistration(commands: List<CommandData>, devGuildId: Long?): RegistrationPlan {
    if (devGuildId == null) return RegistrationPlan(commands, emptyList(), null)
    require(devGuildId != 0L) { "discord.dev_guild_id must not be 0" }
    val (global, guild) = commands.partition { IntegrationType.USER_INSTALL in it.integrationTypes }
    return RegistrationPlan(global, guild, devGuildId)
}

/** Helpers for command definitions. */
object CommandDefs {
    /** Process-wide translator for definitions, which exist before any [net.polarsystems.polarbot.App] does. */
    val translator: Translator by lazy { Translator() }

    /** A command or option description: the English text of a Fluent key. */
    fun desc(key: String): String = translator.t(Locale.EN, key)
}
