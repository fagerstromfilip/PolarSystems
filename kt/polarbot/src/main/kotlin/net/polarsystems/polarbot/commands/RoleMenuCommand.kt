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
import net.polarsystems.polarbot.community.normalizeEmoji
import net.polarsystems.polarbot.community.parseMessageRef
import net.polarsystems.polarbot.community.requireBelowInvoker
import net.polarsystems.polarbot.db.ROLE_MENU_DESCRIPTION_MAX
import net.polarsystems.polarbot.db.ROLE_MENU_LABEL_MAX
import net.polarsystems.polarbot.db.ROLE_MENU_TITLE_MAX
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level

// /rolemenu create|add|remove (0.6.0, R1; no Rust counterpart): Admin level, checked in the bot (see community/RoleMenu.kt).

val ROLEMENU_SUBCOMMANDS: List<String> = listOf("create", "add", "remove")

/** The level a `/rolemenu` subcommand needs; Owner for anything unknown (fail closed). */
fun rolemenuRequiredLevel(sub: String?): Level = if (sub in ROLEMENU_SUBCOMMANDS) Level.ADMIN else Level.OWNER

/** The message id in a `/rolemenu` option (an id or a jump link of this server); `err-rolemenu-bad-message` for anything else, "not found" for another server's link. */
internal fun menuMessageOption(text: String, guild: Long): Long {
    val (linkGuild, message) = parseMessageRef(text) ?: throw ModException("err-rolemenu-bad-message")
    if (linkGuild != null && linkGuild != guild) throw ModException("err-rolemenu-not-found")
    return message
}

object RoleMenuCommand : GuildCommand {
    private fun sub(name: String, vararg options: OptionData) =
        SubcommandData(name, CommandDefs.desc("cmd-rolemenu-$name-desc")).addOptions(*options)

    private fun message(sub: String) =
        OptionData(OptionType.STRING, "message", CommandDefs.desc("cmd-rolemenu-$sub-opt-message-desc"), true).setMinLength(1).setMaxLength(120)

    override val data: List<CommandData> = listOf(
        Jda.slash("rolemenu", CommandDefs.desc("cmd-rolemenu-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                sub(
                    "create",
                    OptionData(OptionType.CHANNEL, "channel", CommandDefs.desc("cmd-rolemenu-create-opt-channel-desc"), true)
                        .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS),
                    OptionData(OptionType.STRING, "title", CommandDefs.desc("cmd-rolemenu-create-opt-title-desc"), true)
                        .setMinLength(1).setMaxLength(ROLE_MENU_TITLE_MAX),
                    OptionData(OptionType.STRING, "description", CommandDefs.desc("cmd-rolemenu-create-opt-description-desc"), false)
                        .setMinLength(1).setMaxLength(ROLE_MENU_DESCRIPTION_MAX),
                ),
                sub(
                    "add",
                    message("add"),
                    OptionData(OptionType.ROLE, "role", CommandDefs.desc("cmd-rolemenu-add-opt-role-desc"), true),
                    OptionData(OptionType.STRING, "label", CommandDefs.desc("cmd-rolemenu-add-opt-label-desc"), false)
                        .setMinLength(1).setMaxLength(ROLE_MENU_LABEL_MAX),
                    OptionData(OptionType.STRING, "emoji", CommandDefs.desc("cmd-rolemenu-add-opt-emoji-desc"), false)
                        .setMinLength(1).setMaxLength(64),
                ),
                sub(
                    "remove",
                    message("remove"),
                    OptionData(OptionType.ROLE, "role", CommandDefs.desc("cmd-rolemenu-remove-opt-role-desc"), true),
                ),
            ),
    )

    override fun handles(name: String): Boolean = name == "rolemenu"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName ?: throw ModException.Discord("no subcommand")
        requireLevel(app, cx, rolemenuRequiredLevel(sub))
        val menus = app.roleMenus
        val text = when (sub) {
            "create" -> {
                val channel = e.getOption("channel")?.asChannel ?: throw ModException.Discord("missing option `channel`")
                val title = e.getOption("title")?.asString ?: throw ModException.Discord("missing option `title`")
                if (channel.guild.idLong != cx.guildId) throw ModException("err-rolemenu-channel-no-access")
                menus.create(cx.guildId, channel.idLong, title, e.getOption("description")?.asString, cx.locale)
            }
            "add" -> {
                val message = menuMessageOption(e.getOption("message")?.asString ?: throw ModException.Discord("missing option `message`"), cx.guildId)
                val role = e.getOption("role")?.asRole ?: throw ModException.Discord("missing option `role`")
                val emoji = e.getOption("emoji")?.asString?.let(::normalizeEmoji)
                requireBelowInvoker(app.community, cx.guildId, cx.member.idLong, cx.member.isOwner, role.idLong)
                menus.add(cx.guildId, message, role.idLong, role.name, e.getOption("label")?.asString, emoji, cx.locale)
            }
            "remove" -> {
                val message = menuMessageOption(e.getOption("message")?.asString ?: throw ModException.Discord("missing option `message`"), cx.guildId)
                val role = e.getOption("role")?.asRole ?: throw ModException.Discord("missing option `role`")
                menus.remove(cx.guildId, message, role.idLong, cx.locale)
            }
            else -> throw ModException.Discord("unknown /rolemenu subcommand `$sub`")
        }
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}
