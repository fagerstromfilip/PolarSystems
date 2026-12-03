package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.moderation.ActionOutcome
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevel
import net.polarsystems.polarbot.moderation.checkLevel
import net.polarsystems.polarbot.moderation.doneMessage
import net.polarsystems.polarbot.moderation.requireDuration
import net.polarsystems.polarbot.moderation.runAction
import net.polarsystems.polarbot.permissions.Level
import java.time.Duration

// /ban, /unban, /kick, /timeout and /untimeout (Rust commands/moderation.rs). All require Mod, checked in the bot
// (the definitions only hide them from the default menu); the work happens in moderation/Flow.kt `runAction`.

private const val REASON_MAX = 500
private const val DURATION_MAX = 32

/** Seconds of the banned user's message history Discord deletes, for a `delete_messages` choice (Rust `DeleteMessages::seconds`). */
internal fun deleteMessageSeconds(choice: String?): Int = when (choice) {
    null, "none" -> 0
    "1h" -> 3_600
    "1d" -> 86_400
    "7d" -> 604_800
    else -> throw ModException.Discord("invalid delete_messages choice `$choice`")
}

/** Everything [runAction] takes besides the invocation itself. */
internal data class ActionRequest(
    val kind: ModActionKind,
    val target: Long,
    val reason: String?,
    val duration: Duration?,
    val deleteMessageSeconds: Int,
)

internal fun banRequest(target: Long, reason: String?, deleteMessages: String?) =
    ActionRequest(ModActionKind.BAN, target, reason, null, deleteMessageSeconds(deleteMessages))

internal fun simpleRequest(kind: ModActionKind, target: Long, reason: String?) =
    ActionRequest(kind, target, reason, null, 0)

/** Level first, so users without access never learn anything from duration errors (Rust `require_mod` before `parse_duration`). */
internal suspend fun timeoutRequest(level: suspend () -> Level, target: Long, duration: String, reason: String?): ActionRequest {
    checkLevel(level())
    return ActionRequest(ModActionKind.TIMEOUT, target, reason, requireDuration(duration), 0)
}

/** The confirmation: `mod-done-<kind>`, plus a note when the action could not be saved to the moderation log. */
internal fun replyText(tr: Translator, locale: Locale, outcome: ActionOutcome): String {
    val text = doneMessage(tr, locale, outcome.action)
    return if (outcome.logged) text else text + "\n" + tr.t(locale, "mod-done-not-logged")
}

object ModerationCommands : GuildCommand {
    private val guildOnly = arrayOf(InteractionContextType.GUILD)

    private fun slash(name: String, vararg options: OptionData) =
        Jda.slash(name, CommandDefs.desc("cmd-$name-desc"))
            .setContexts(*guildOnly)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(*options)

    private fun user(name: String) =
        OptionData(OptionType.USER, "user", CommandDefs.desc("cmd-$name-opt-user-desc"), true)

    private fun reason(name: String) =
        OptionData(OptionType.STRING, "reason", CommandDefs.desc("cmd-$name-opt-reason-desc"), false).setMaxLength(REASON_MAX)

    override val data: List<CommandData> = listOf(
        slash(
            "ban", user("ban"), reason("ban"),
            OptionData(OptionType.STRING, "delete_messages", CommandDefs.desc("cmd-ban-opt-delete_messages-desc"), false).also { o ->
                for (key in listOf("none", "1h", "1d", "7d")) o.addChoice(CommandDefs.desc("cmd-ban-choice-$key"), key)
            },
        ),
        slash("unban", user("unban"), reason("unban")),
        slash("kick", user("kick"), reason("kick")),
        slash(
            "timeout", user("timeout"),
            OptionData(OptionType.STRING, "duration", CommandDefs.desc("cmd-timeout-opt-duration-desc"), true).setMaxLength(DURATION_MAX),
            reason("timeout"),
        ),
        slash("untimeout", user("untimeout"), reason("untimeout")),
    )

    override fun handles(name: String): Boolean = data.any { it.name == name }

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val target = e.getOption("user")?.asUser?.idLong ?: throw ModException.Discord("missing option `user`")
        val reason = e.getOption("reason")?.asString
        val request = when (e.name) {
            "ban" -> banRequest(target, reason, e.getOption("delete_messages")?.asString)
            "unban" -> simpleRequest(ModActionKind.UNBAN, target, reason)
            "kick" -> simpleRequest(ModActionKind.KICK, target, reason)
            "untimeout" -> simpleRequest(ModActionKind.UNTIMEOUT, target, reason)
            "timeout" -> timeoutRequest(
                { callerLevel(app, cx).first }, target,
                e.getOption("duration")?.asString ?: throw ModException.Discord("missing option `duration`"), reason,
            )
            else -> throw IllegalStateException("not a moderation command: ${e.name}")
        }
        val outcome = runAction(app, cx, request.kind, request.target, request.reason, request.duration, request.deleteMessageSeconds)
        e.hook.editOriginal(replyText(app.tr, cx.locale, outcome)).setAllowedMentions(emptyList()).submit().await()
    }
}
