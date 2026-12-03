package net.polarsystems.polarbot.commands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevel
import net.polarsystems.polarbot.permissions.Level
import org.slf4j.LoggerFactory

// /setup (Rust commands/setup.rs) plus the checks /setup, /config and /perms share: the level table, the in-bot
// level check, the log channel check and the role-level lines.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.setup")

/** The level a (sub)command needs. Unknown combinations need Owner (fail closed). Rust `setup::required_level`. */
fun setupRequiredLevel(cmd: String, sub: String?): Level = when {
    cmd == "setup" && sub == null -> Level.ADMIN
    cmd == "config" && sub in setOf("log-channel", "log-level", "view") -> Level.ADMIN
    cmd == "perms" && sub == "list" -> Level.ADMIN
    cmd == "perms" && (sub == "set" || sub == "remove") -> Level.OWNER
    else -> Level.OWNER
}

/** The in-bot level check (Rust `require_level`'s comparison). */
fun checkRequiredLevel(level: Level, required: Level) {
    if (level < required) throw ModException.InsufficientLevel(required)
}

/** Checks the caller against [required] and returns the guild's role levels so callers do not read them twice. */
internal suspend fun requireLevel(app: App, cx: GuildCx, required: Level): List<Pair<Long, Level>> {
    val (level, mapped) = callerLevel(app, cx)
    checkRequiredLevel(level, required)
    return mapped
}

/** Runs a blocking database call off the event loop; any failure becomes `err-internal`. */
internal suspend fun <T> dbIo(block: () -> T): T = try {
    withContext(Dispatchers.IO) { block() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw ModException.Db(e)
}

/** Channel permissions the bot needs to post modlog embeds. */
val LOG_CHANNEL_PERMISSIONS: Set<Permission> =
    setOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)

/** The bot can post modlog embeds with these channel permissions (Rust `bot_can_post`). */
fun botCanPost(permissions: Collection<Permission>): Boolean = permissions.containsAll(LOG_CHANNEL_PERMISSIONS)

/**
 * Refuses a channel outside the guild or one the bot cannot post embeds in (`err-log-channel-no-access`), logging
 * why at warn. [botPermissions] are the bot's effective permissions in that channel.
 */
fun checkLogChannel(guildId: Long, channelGuildId: Long, channelId: Long, botPermissions: Collection<Permission>) {
    if (channelGuildId != guildId) {
        log.warn("refusing log channel guild={} channel={} why=channel belongs to another guild", guildId, channelId)
        throw ModException("err-log-channel-no-access")
    }
    if (!botCanPost(botPermissions)) {
        log.warn("bot lacks permissions in log channel guild={} channel={} perms={}", guildId, channelId, botPermissions)
        throw ModException("err-log-channel-no-access")
    }
}

/** Fluent key for a level's display name (Rust `level_key`). */
fun levelKey(level: Level): String = when (level) {
    Level.USER -> "level-user"
    Level.MOD -> "level-mod"
    Level.ADMIN -> "level-admin"
    Level.OWNER -> "level-owner"
}

/** Rust `chars().count()`: Unicode scalar values. */
private fun chars(s: CharSequence): Int = Character.codePointCount(s, 0, s.length)

/**
 * `<@&role>: Level` lines, one per mapping, kept within [max] chars. Lines that do not fit are replaced by a
 * final `…` (Rust `role_level_lines`).
 */
fun roleLevelLines(tr: Translator, loc: Locale, mapped: List<Pair<Long, Level>>, max: Int): String {
    val out = StringBuilder()
    for ((i, entry) in mapped.withIndex()) {
        val (role, level) = entry
        val line = "<@&$role>: ${tr.t(loc, levelKey(level))}"
        val sep = if (out.isNotEmpty()) 1 else 0
        // Room for this line and, unless it is the last one, a trailing "\n…".
        val reserve = if (i + 1 < mapped.size) 2 else 0
        if (chars(out) + sep + chars(line) + reserve > max) {
            if (out.isNotEmpty()) out.append('\n')
            out.append('…')
            break
        }
        if (sep == 1) out.append('\n')
        out.append(line)
    }
    return out.toString()
}

/** The reply of a successful `/setup`. */
internal fun setupDoneText(tr: Translator, loc: Locale, channel: Long): String =
    tr.t(loc, "setup-done", mapOf("channel" to "<#$channel>"))

object SetupCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("setup", CommandDefs.desc("cmd-setup-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(
                OptionData(OptionType.CHANNEL, "log_channel", CommandDefs.desc("cmd-setup-opt-log-channel-desc"), true)
                    .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS),
            ),
    )

    override fun handles(name: String): Boolean = name == "setup"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        requireLevel(app, cx, setupRequiredLevel("setup", null))
        val channel = e.getOption("log_channel")?.asChannel ?: throw ModException.Discord("missing option `log_channel`")
        checkLogChannel(cx.guildId, channel.guild.idLong, channel.idLong, cx.guild.selfMember.getPermissions(channel))
        dbIo { app.guilds.setLogChannel(cx.guildId, channel.idLong) }
        app.scanner.invalidate(cx.guildId)
        app.logSettings.invalidate(cx.guildId)
        log.info("settings changed guild={} user={} command=setup channel={}", cx.guildId, e.user.idLong, channel.idLong)
        e.hook.editOriginal(setupDoneText(app.tr, cx.locale, channel.idLong)).setAllowedMentions(emptyList()).submit().await()
    }
}
