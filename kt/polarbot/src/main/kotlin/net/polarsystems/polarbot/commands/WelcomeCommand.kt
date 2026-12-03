package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.community.requireBelowInvoker
import net.polarsystems.polarbot.db.WELCOME_MESSAGE_MAX_CHARS
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level

// /welcome set|off|test|autorole|autorole-off (0.6.0, W1; no Rust counterpart): Admin level, checked in the bot (see community/Welcome.kt).

val WELCOME_SUBCOMMANDS: List<String> = listOf("set", "off", "test", "autorole", "autorole-off")

object WelcomeCommand : GuildCommand {
    private fun sub(name: String, vararg options: OptionData) =
        SubcommandData(name, CommandDefs.desc("cmd-welcome-$name-desc")).addOptions(*options)

    override val data: List<CommandData> = listOf(
        Jda.slash("welcome", CommandDefs.desc("cmd-welcome-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                sub(
                    "set",
                    OptionData(OptionType.CHANNEL, "channel", CommandDefs.desc("cmd-welcome-set-opt-channel-desc"), true)
                        .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS),
                    OptionData(OptionType.STRING, "message", CommandDefs.desc("cmd-welcome-set-opt-message-desc"), true)
                        .setMinLength(1).setMaxLength(WELCOME_MESSAGE_MAX_CHARS),
                ),
                sub("off"),
                sub("test"),
                sub("autorole", OptionData(OptionType.ROLE, "role", CommandDefs.desc("cmd-welcome-autorole-opt-role-desc"), true)),
                sub("autorole-off"),
            ),
    )

    override fun handles(name: String): Boolean = name == "welcome"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName ?: throw ModException.Discord("no subcommand")
        requireLevel(app, cx, welcomeRequiredLevel(sub))
        val welcome = app.welcome
        val text = when (sub) {
            "set" -> {
                val channel = e.getOption("channel")?.asChannel ?: throw ModException.Discord("missing option `channel`")
                val message = e.getOption("message")?.asString ?: throw ModException.Discord("missing option `message`")
                if (channel.guild.idLong != cx.guildId) throw ModException("err-welcome-channel-no-access")
                welcome.set(cx.guildId, channel.idLong, message, cx.locale)
            }
            "off" -> welcome.off(cx.guildId, cx.locale)
            "test" -> welcome.test(cx.guildId, e.user.idLong, cx.locale)
            "autorole" -> {
                val role = e.getOption("role")?.asRole ?: throw ModException.Discord("missing option `role`")
                requireBelowInvoker(app.community, cx.guildId, cx.member.idLong, cx.member.isOwner, role.idLong)
                welcome.setAutorole(cx.guildId, role.idLong, cx.locale)
            }
            "autorole-off" -> welcome.clearAutorole(cx.guildId, cx.locale)
            else -> throw ModException.Discord("unknown /welcome subcommand `$sub`")
        }
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}

/** The level a `/welcome` subcommand needs; Owner for anything unknown (fail closed). */
fun welcomeRequiredLevel(sub: String?): Level = if (sub in WELCOME_SUBCOMMANDS) Level.ADMIN else Level.OWNER
