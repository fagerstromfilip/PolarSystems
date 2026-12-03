package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.PURGE_AMOUNT_MAX
import net.polarsystems.polarbot.moderation.PurgeFilter
import net.polarsystems.polarbot.moderation.SLOWMODE_MAX_SECONDS
import net.polarsystems.polarbot.moderation.lockReply
import net.polarsystems.polarbot.moderation.purgeReply
import net.polarsystems.polarbot.moderation.runLock
import net.polarsystems.polarbot.moderation.runUnlock
import net.polarsystems.polarbot.moderation.unlockReply
import net.polarsystems.polarbot.moderation.runPurge
import net.polarsystems.polarbot.moderation.runSlowmode
import net.polarsystems.polarbot.moderation.slowmodeReply

// /purge, /slowmode (moderation/Channels.kt), /lock and /unlock (moderation/Locks.kt) (0.5.0; no Rust counterpart): Mod level, checked in the bot.

private const val CONTAINS_MAX = 100

/** Channel types that have a slowmode of their own (announcement channels do not). */
private val SLOWMODE_CHANNELS = arrayOf(ChannelType.TEXT, ChannelType.VOICE, ChannelType.STAGE, ChannelType.FORUM, ChannelType.MEDIA)

/** Channel types /lock can lock (voice and stage channels are left alone). */
private val LOCK_CHANNELS = arrayOf(ChannelType.TEXT, ChannelType.NEWS, ChannelType.FORUM, ChannelType.MEDIA)

private const val LOCK_REASON_OPTION_MAX = 500

private fun currentChannel(e: net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent): Long =
    e.channel?.idLong ?: throw ModException.Discord("interaction without a channel")

object ChannelCommands : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("purge", CommandDefs.desc("cmd-purge-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(
                OptionData(OptionType.INTEGER, "amount", CommandDefs.desc("cmd-purge-opt-amount-desc"), true)
                    .setRequiredRange(1, PURGE_AMOUNT_MAX.toLong()),
                OptionData(OptionType.USER, "user", CommandDefs.desc("cmd-purge-opt-user-desc"), false),
                OptionData(OptionType.STRING, "contains", CommandDefs.desc("cmd-purge-opt-contains-desc"), false)
                    .setMinLength(1).setMaxLength(CONTAINS_MAX),
                OptionData(OptionType.BOOLEAN, "bots", CommandDefs.desc("cmd-purge-opt-bots-desc"), false),
            ),
        Jda.slash("slowmode", CommandDefs.desc("cmd-slowmode-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(
                OptionData(OptionType.INTEGER, "seconds", CommandDefs.desc("cmd-slowmode-opt-seconds-desc"), true)
                    .setRequiredRange(0, SLOWMODE_MAX_SECONDS.toLong()),
                OptionData(OptionType.CHANNEL, "channel", CommandDefs.desc("cmd-slowmode-opt-channel-desc"), false)
                    .setChannelTypes(*SLOWMODE_CHANNELS),
            ),
        Jda.slash("lock", CommandDefs.desc("cmd-lock-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(
                OptionData(OptionType.CHANNEL, "channel", CommandDefs.desc("cmd-lock-opt-channel-desc"), false).setChannelTypes(*LOCK_CHANNELS),
                OptionData(OptionType.STRING, "reason", CommandDefs.desc("cmd-lock-opt-reason-desc"), false).setMaxLength(LOCK_REASON_OPTION_MAX),
                OptionData(OptionType.BOOLEAN, "server", CommandDefs.desc("cmd-lock-opt-server-desc"), false),
            ),
        Jda.slash("unlock", CommandDefs.desc("cmd-unlock-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(
                OptionData(OptionType.CHANNEL, "channel", CommandDefs.desc("cmd-unlock-opt-channel-desc"), false).setChannelTypes(*LOCK_CHANNELS),
                OptionData(OptionType.BOOLEAN, "server", CommandDefs.desc("cmd-unlock-opt-server-desc"), false),
            ),
    )

    override fun handles(name: String): Boolean = data.any { it.name == name }

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val text = when (e.name) {
            "purge" -> {
                val amount = e.getOption("amount")?.asInt ?: throw ModException.Discord("missing option `amount`")
                val filter = PurgeFilter(e.getOption("user")?.asUser?.idLong, e.getOption("contains")?.asString, e.getOption("bots")?.asBoolean == true)
                purgeReply(app.tr, cx.locale, runPurge(app, cx, currentChannel(e), amount, filter))
            }
            "slowmode" -> {
                val seconds = e.getOption("seconds")?.asInt ?: throw ModException.Discord("missing option `seconds`")
                val channel = e.getOption("channel")?.asChannel?.idLong ?: currentChannel(e)
                runSlowmode(app, cx, channel, seconds)
                slowmodeReply(app.tr, cx.locale, channel, seconds)
            }
            "lock" -> {
                val server = e.getOption("server")?.asBoolean == true
                val channel = e.getOption("channel")?.asChannel?.idLong ?: if (server) null else currentChannel(e)
                lockReply(app.tr, cx.locale, runLock(app, cx, channel, e.getOption("reason")?.asString, server))
            }
            "unlock" -> {
                val server = e.getOption("server")?.asBoolean == true
                val channel = e.getOption("channel")?.asChannel?.idLong ?: if (server) null else currentChannel(e)
                unlockReply(app.tr, cx.locale, runUnlock(app, cx, channel, server))
            }
            else -> throw IllegalStateException("not a channel command: ${e.name}")
        }
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}
