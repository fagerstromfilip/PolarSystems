package net.polarsystems.polarbot.commands

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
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
import net.polarsystems.polarbot.db.Warning
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevel
import net.polarsystems.polarbot.moderation.checkLevel
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.runAction
import net.polarsystems.polarbot.moderation.truncateChars

// /warn (a stored warning plus modlog, no Discord call) and /warnings (the total plus the latest 10 in an embed);
// ports of Rust commands/warn.rs. /warn goes through `runAction` like the other moderation commands.

/** At most this many warnings are listed. */
const val MAX_WARNINGS_LISTED = 10
private const val WARN_REASON_MAX = 500

/** Per-warning reason limit in the list (code points, as Rust). */
private const val LIST_REASON_MAX = 300

/**
 * JDA counts UTF-16 units where Rust counts code points: emoji-heavy reasons are also capped here, so ten of them
 * still fit the 4096-unit description (the entry header is about 50 units).
 */
private const val LIST_REASON_MAX_UNITS = 340
private const val YELLOW = 0xFDD835

internal fun warnRequest(target: Long, reason: String): ActionRequest = simpleRequest(ModActionKind.WARN, target, reason)

internal fun warningsEmptyText(tr: Translator, locale: Locale, user: Long): String =
    tr.t(locale, "warnings-empty", mapOf("user" to "<@$user>"))

/**
 * Embed with the newest [MAX_WARNINGS_LISTED] of [warnings] (newest first); [total] is the user's full warning count
 * (`ModLogRepo.warningCount`), never less than the list.
 */
internal fun warningsEmbed(tr: Translator, locale: Locale, userName: String, total: Long, warnings: List<Warning>): MessageEmbed {
    val count = maxOf(total, warnings.size.toLong())
    val shown = warnings.take(MAX_WARNINGS_LISTED)
    val description = shown.joinToString("\n\n") { w ->
        val reason = fitUtf16(truncateChars(rustTrim(w.reason), LIST_REASON_MAX), LIST_REASON_MAX_UNITS)
        "`#${w.id}` <t:${w.createdAt}:d> · <@${w.moderator}>\n$reason"
    }
    val title = tr.t(locale, "warnings-title", mapOf("user" to userName, "count" to count))
    val b = EmbedBuilder()
        .setTitle(fitUtf16(title, MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(YELLOW)
        .setDescription(fitUtf16(description, MessageEmbed.DESCRIPTION_MAX_LENGTH))
    if (count > shown.size) {
        b.setFooter(fitUtf16(tr.t(locale, "warnings-more", mapOf("shown" to shown.size.toLong(), "count" to count)), MessageEmbed.TEXT_MAX_LENGTH))
    }
    return b.build()
}

object WarnCommands : GuildCommand {
    private fun user(name: String, required: Boolean = true) =
        OptionData(OptionType.USER, "user", CommandDefs.desc("cmd-$name-opt-user-desc"), required)

    private fun slash(name: String, vararg options: OptionData) =
        Jda.slash(name, CommandDefs.desc("cmd-$name-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(*options)

    override val data: List<CommandData> = listOf(
        slash(
            "warn", user("warn"),
            OptionData(OptionType.STRING, "reason", CommandDefs.desc("cmd-warn-opt-reason-desc"), true).setMaxLength(WARN_REASON_MAX),
        ),
        slash("warnings", user("warnings")),
    )

    override fun handles(name: String): Boolean = data.any { it.name == name }

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val target = e.getOption("user")?.asUser ?: throw ModException.Discord("missing option `user`")
        if (e.name == "warn") {
            val reason = e.getOption("reason")?.asString ?: throw ModException.Discord("missing option `reason`")
            val request = warnRequest(target.idLong, reason)
            val outcome = runAction(app, cx, request.kind, request.target, request.reason, request.duration)
            e.hook.editOriginal(replyText(app.tr, cx.locale, outcome)).setAllowedMentions(emptyList()).submit().await()
            return
        }
        checkLevel(callerLevel(app, cx).first)
        val (total, list) = try {
            withContext(Dispatchers.IO) { app.modLog.warningCount(cx.guildId, target.idLong) to app.modLog.warnings(cx.guildId, target.idLong) }
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            throw ModException.Db(ex)
        }
        if (list.isEmpty()) {
            e.hook.editOriginal(warningsEmptyText(app.tr, cx.locale, target.idLong)).setAllowedMentions(emptyList()).submit().await()
        } else {
            e.hook.editOriginalEmbeds(warningsEmbed(app.tr, cx.locale, target.name, total, list)).setAllowedMentions(emptyList()).submit().await()
        }
    }
}
