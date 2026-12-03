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
import net.polarsystems.polarbot.db.TICKET_REASON_MAX_CHARS
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevel
import net.polarsystems.polarbot.permissions.Level

// /ticket panel|close|add (0.6.0, T1; no Rust counterpart). panel needs Admin, add needs Mod, close is open to everyone in the
// command's own level table because the opener may close their own ticket; the service then requires "opener or Mod" (see tickets/Tickets.kt).

val TICKET_SUBCOMMANDS: List<String> = listOf("panel", "close", "add")

/** The level a `/ticket` subcommand needs (`close`: User here, the opener-or-Mod rule is in the service); Owner for anything unknown (fail closed). */
fun ticketRequiredLevel(sub: String?): Level = when (sub) {
    "panel" -> Level.ADMIN
    "add" -> Level.MOD
    "close" -> Level.USER
    else -> Level.OWNER
}

object TicketCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("ticket", CommandDefs.desc("cmd-ticket-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                SubcommandData("panel", CommandDefs.desc("cmd-ticket-panel-desc")).addOptions(
                    OptionData(OptionType.CHANNEL, "channel", CommandDefs.desc("cmd-ticket-panel-opt-channel-desc"), true)
                        .setChannelTypes(ChannelType.TEXT),
                ),
                SubcommandData("close", CommandDefs.desc("cmd-ticket-close-desc")).addOptions(
                    OptionData(OptionType.STRING, "reason", CommandDefs.desc("cmd-ticket-close-opt-reason-desc"), false)
                        .setMinLength(1).setMaxLength(TICKET_REASON_MAX_CHARS),
                ),
                SubcommandData("add", CommandDefs.desc("cmd-ticket-add-desc")).addOptions(
                    OptionData(OptionType.USER, "user", CommandDefs.desc("cmd-ticket-add-opt-user-desc"), true),
                ),
            ),
    )

    override fun handles(name: String): Boolean = name == "ticket"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName ?: throw ModException.Discord("no subcommand")
        val required = ticketRequiredLevel(sub)
        val (level, _) = callerLevel(app, cx)
        checkRequiredLevel(level, required)
        val tickets = app.ticketService
        val reply: suspend (String) -> Unit = { text -> e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await() }
        when (sub) {
            "panel" -> {
                val channel = e.getOption("channel")?.asChannel ?: throw ModException.Discord("missing option `channel`")
                if (channel.guild.idLong != cx.guildId) throw ModException("err-ticket-channel-no-access")
                reply(tickets.panel(cx.guildId, channel.idLong, cx.locale))
            }
            "close" -> tickets.close(cx.guildId, e.channelIdLong, e.user.idLong, level >= Level.MOD, e.getOption("reason")?.asString, reply, cx.locale)
            "add" -> {
                val user = e.getOption("user")?.asUser ?: throw ModException.Discord("missing option `user`")
                reply(tickets.add(cx.guildId, e.channelIdLong, user.idLong, cx.locale))
            }
            else -> throw ModException.Discord("unknown /ticket subcommand `$sub`")
        }
    }
}
