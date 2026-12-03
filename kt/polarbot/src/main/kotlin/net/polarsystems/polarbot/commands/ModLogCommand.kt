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
import net.polarsystems.polarbot.db.ModAction
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevel
import net.polarsystems.polarbot.moderation.checkLevel
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.formatDuration
import net.polarsystems.polarbot.moderation.modlogTitleKey
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars

// /modlog [user]: the 10 latest moderation actions in a compact list embed (Rust commands/modlog.rs).

/** Number of actions shown. */
const val MAX_MODLOG_LISTED = 10

/** Reason limit per entry (code points, as Rust). */
private const val LIST_REASON_MAX = 200

/** Also capped in UTF-16 units (JDA's unit): ten emoji-heavy entries must still fit the 4096-unit description. */
private const val LIST_REASON_MAX_UNITS = 250
private const val BLURPLE = 0x5865F2

private fun entry(a: ModAction, loc: Locale, tr: Translator): String {
    val head = StringBuilder("`#${a.id}` <t:${a.createdAt}:f> **${tr.t(loc, modlogTitleKey(a.kind))}** <@${a.target}> · <@${a.moderator}>")
    a.duration?.let { head.append(" · ").append(formatDuration(it, loc, tr)) }
    val reason = a.reason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }
        ?.let { fitUtf16(truncateChars(it, LIST_REASON_MAX), LIST_REASON_MAX_UNITS) }
        ?: tr.t(loc, "modlog-no-reason")
    return "$head\n$reason"
}

/** Text for an empty history: for everyone, or for one user. */
internal fun modlogEmptyText(tr: Translator, locale: Locale, user: Long?): String =
    if (user != null) tr.t(locale, "modlog-empty-user", mapOf("user" to "<@$user>")) else tr.t(locale, "modlog-empty")

/** Compact list embed of [actions] (newest first). [userName] names the filtered user. */
internal fun modlogEmbed(tr: Translator, locale: Locale, userName: String?, actions: List<ModAction>): MessageEmbed {
    val title = if (userName != null) tr.t(locale, "modlog-list-title-user", mapOf("user" to userName)) else tr.t(locale, "modlog-list-title")
    val description = actions.joinToString("\n\n") { entry(it, locale, tr) }
    return EmbedBuilder()
        .setTitle(fitUtf16(title, MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(BLURPLE)
        .setDescription(fitUtf16(description, MessageEmbed.DESCRIPTION_MAX_LENGTH))
        .build()
}

object ModLogCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("modlog", CommandDefs.desc("cmd-modlog-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(OptionData(OptionType.USER, "user", CommandDefs.desc("cmd-modlog-opt-user-desc"), false)),
    )

    override fun handles(name: String): Boolean = name == "modlog"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        checkLevel(callerLevel(app, cx).first)
        val user = e.getOption("user")?.asUser
        val actions = try {
            withContext(Dispatchers.IO) { app.modLog.modActions(cx.guildId, user?.idLong, MAX_MODLOG_LISTED) }
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            throw ModException.Db(ex)
        }
        if (actions.isEmpty()) {
            e.hook.editOriginal(modlogEmptyText(app.tr, cx.locale, user?.idLong)).setAllowedMentions(emptyList()).submit().await()
        } else {
            e.hook.editOriginalEmbeds(modlogEmbed(app.tr, cx.locale, user?.name, actions)).setAllowedMentions(emptyList()).submit().await()
        }
    }
}
