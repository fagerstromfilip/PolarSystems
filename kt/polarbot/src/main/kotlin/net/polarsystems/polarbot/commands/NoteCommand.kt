package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.db.NOTE_MAX_CHARS
import net.polarsystems.polarbot.moderation.JdaChannelGateway
import net.polarsystems.polarbot.moderation.ModDeps
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.NoteEnv
import net.polarsystems.polarbot.moderation.NoteReply
import net.polarsystems.polarbot.moderation.executeNoteAdd
import net.polarsystems.polarbot.moderation.executeNoteList
import net.polarsystems.polarbot.moderation.executeNoteRemove

// /note add|list|remove (0.5.0, D5; no Rust counterpart): moderator notes about a user, Mod level for all subcommands
// (checked in the bot, see moderation/Notes.kt for the rulings).

val NOTE_SUBCOMMANDS: List<String> = listOf("add", "list", "remove")

object NoteCommand : GuildCommand {
    private fun user() = OptionData(OptionType.USER, "user", CommandDefs.desc("cmd-note-opt-user-desc"), true)

    private fun sub(name: String, vararg options: OptionData) =
        SubcommandData(name, CommandDefs.desc("cmd-note-$name-desc")).addOptions(*options)

    override val data: List<CommandData> = listOf(
        Jda.slash("note", CommandDefs.desc("cmd-note-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                sub(
                    "add", user(),
                    OptionData(OptionType.STRING, "text", CommandDefs.desc("cmd-note-add-opt-text-desc"), true)
                        .setMinLength(1).setMaxLength(NOTE_MAX_CHARS),
                ),
                sub("list", user()),
                sub("remove", OptionData(OptionType.INTEGER, "id", CommandDefs.desc("cmd-note-remove-opt-id-desc"), true).setMinValue(1)),
            ),
    )

    override fun handles(name: String): Boolean = name == "note"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName ?: throw ModException.Discord("no subcommand")
        val gateway = JdaChannelGateway(app.jda, cx.guild, cx.member)
        val env = NoteEnv(ModDeps(app.roles, app.modLog, app.tr, app.background), app.notes, gateway::postModlog)
        val reply = when (sub) {
            "add" -> {
                val user = e.getOption("user")?.asUser ?: throw ModException.Discord("missing option `user`")
                val text = e.getOption("text")?.asString ?: throw ModException.Discord("missing option `text`")
                NoteReply.Text(executeNoteAdd(env, cx.settings, gateway.actor, user.idLong, text))
            }
            "list" -> {
                val user = e.getOption("user")?.asUser ?: throw ModException.Discord("missing option `user`")
                executeNoteList(env, cx.settings, gateway.actor, user.idLong, user.name)
            }
            "remove" -> {
                val id = e.getOption("id")?.asLong ?: throw ModException.Discord("missing option `id`")
                NoteReply.Text(executeNoteRemove(env, cx.settings, gateway.actor, id))
            }
            else -> throw ModException.Discord("unknown /note subcommand `$sub`")
        }
        when (reply) {
            is NoteReply.Text -> e.hook.editOriginal(reply.text).setAllowedMentions(emptyList()).submit().await()
            is NoteReply.Embed -> e.hook.editOriginalEmbeds(reply.embed).setAllowedMentions(emptyList()).submit().await()
        }
    }
}
