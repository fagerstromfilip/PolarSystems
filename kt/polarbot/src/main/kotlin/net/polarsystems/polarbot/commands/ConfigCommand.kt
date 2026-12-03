package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.logging.LOG_LEVEL_RANGE
import net.polarsystems.polarbot.logging.levelDescriptionKey
import net.polarsystems.polarbot.moderation.EMBED_FIELD_MAX
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.release.NoticeTarget
import net.polarsystems.polarbot.release.candidatesOf
import net.polarsystems.polarbot.release.resolveNoticeChannel
import org.slf4j.LoggerFactory

// /config log-channel|log-level|announcements-channel|weekly-report|log-everything|view (Rust commands/config.rs): change or show the guild's
// settings (Admin).

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.config")

/** Embed colour for settings overviews. */
private const val CONFIG_COLOUR = 0x4FA3D1

/** The level a `/config` subcommand needs: Admin for the known ones, Owner for anything else (fail closed). Rust `config::required_level`. */
fun configRequiredLevel(sub: String?): Level = when (sub) {
    "log-level", "announcements-channel", "weekly-report", "log-everything" -> Level.ADMIN
    else -> setupRequiredLevel("config", sub)
}

/**
 * The level from a `/config log-level` option. Discord enforces 0..=10; a forged value is an error, not a clamp
 * (`err-internal`, as Rust).
 */
fun parseLogLevel(value: Long): Int {
    if (value < LOG_LEVEL_RANGE.first || value > LOG_LEVEL_RANGE.last) throw ModException("err-internal")
    return value.toInt()
}

/** Reply of `/config log-level`; a level above 0 without a log channel adds a note. */
fun logLevelSetText(tr: Translator, loc: Locale, level: Int, hasLogChannel: Boolean): String {
    val description = tr.t(loc, levelDescriptionKey(level))
    val text = tr.t(loc, "log-level-set", mapOf("level" to level, "description" to description))
    return if (level > 0 && !hasLogChannel) text + "\n" + tr.t(loc, "log-level-set-no-channel") else text
}

/** Reply of `/config weekly-report`; turning it on where nothing can be posted says what is missing. */
fun weeklyReportSetText(tr: Translator, loc: Locale, on: Boolean, canPost: Boolean): String = when {
    !on -> tr.t(loc, "config-weekly-report-off")
    canPost -> tr.t(loc, "config-weekly-report-on")
    else -> tr.t(loc, "config-weekly-report-on") + "\n" + tr.t(loc, "config-weekly-report-needs-log")
}

/** Reply of `/config log-everything`: turning it on carries the one-time warning (volume, privacy). */
fun logEverythingSetText(tr: Translator, loc: Locale, on: Boolean, hasLogChannel: Boolean): String = when {
    !on -> tr.t(loc, "config-log-everything-off")
    hasLogChannel -> tr.t(loc, "config-log-everything-on") + "\n\n" + tr.t(loc, "config-log-everything-warning")
    else -> tr.t(loc, "config-log-everything-on") + "\n\n" + tr.t(loc, "config-log-everything-warning") + "\n" + tr.t(loc, "config-log-everything-needs-log")
}

/** The log everything line of `/config view`. */
fun logEverythingLine(tr: Translator, loc: Locale, settings: GuildSettings): String = when {
    !settings.logEverything -> tr.t(loc, "config-view-log-everything-off")
    settings.logChannelId != null -> tr.t(loc, "config-view-log-everything-on")
    else -> tr.t(loc, "config-view-log-everything-needs-log")
}

/** The weekly report line of `/config view`. */
fun weeklyReportLine(tr: Translator, loc: Locale, settings: GuildSettings): String = when {
    !settings.weeklyReport -> tr.t(loc, "config-view-weekly-report-off")
    settings.logChannelId != null && settings.effectiveLogLevel >= 1 -> tr.t(loc, "config-view-weekly-report-on")
    else -> tr.t(loc, "config-view-weekly-report-needs-log")
}

/** `"<level>: <what it adds>"`. */
fun logLevelLine(tr: Translator, loc: Locale, level: Int): String =
    tr.t(loc, "config-view-log-level-value", mapOf("level" to level, "description" to tr.t(loc, levelDescriptionKey(level))))

fun announcementsText(tr: Translator, loc: Locale, target: NoticeTarget?): String =
    if (target == null) tr.t(loc, "config-view-announcements-none") else tr.t(loc, target.kind.key, mapOf("channel" to "<#${target.channel}>"))

/** The `/config view` embed. [announcements] is the already translated "Update notices" text. */
fun configViewEmbed(
    tr: Translator,
    loc: Locale,
    settings: GuildSettings,
    announcements: String,
    mapped: List<Pair<Long, Level>>,
): MessageEmbed {
    val channel = settings.logChannelId?.let { "<#$it>" } ?: tr.t(loc, "config-view-log-channel-none")
    val roles = if (mapped.isEmpty()) tr.t(loc, "config-view-roles-empty") else roleLevelLines(tr, loc, mapped, EMBED_FIELD_MAX)
    return EmbedBuilder()
        .setTitle(fitUtf16(tr.t(loc, "config-view-title"), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(CONFIG_COLOUR)
        .addField(fitUtf16(tr.t(loc, "config-view-log-channel"), MessageEmbed.TITLE_MAX_LENGTH), fitUtf16(channel, MessageEmbed.VALUE_MAX_LENGTH), true)
        .addField(
            fitUtf16(tr.t(loc, "config-view-log-level"), MessageEmbed.TITLE_MAX_LENGTH),
            fitUtf16(logLevelLine(tr, loc, settings.logLevel), MessageEmbed.VALUE_MAX_LENGTH), false,
        )
        .addField(fitUtf16(tr.t(loc, "config-view-announcements"), MessageEmbed.TITLE_MAX_LENGTH), fitUtf16(announcements, MessageEmbed.VALUE_MAX_LENGTH), false)
        .addField(fitUtf16(tr.t(loc, "config-view-weekly-report"), MessageEmbed.TITLE_MAX_LENGTH), fitUtf16(weeklyReportLine(tr, loc, settings), MessageEmbed.VALUE_MAX_LENGTH), false)
        .addField(fitUtf16(tr.t(loc, "config-view-roles"), MessageEmbed.TITLE_MAX_LENGTH), fitUtf16(roles, MessageEmbed.VALUE_MAX_LENGTH), false)
        .addField(fitUtf16(tr.t(loc, "config-view-log-everything"), MessageEmbed.TITLE_MAX_LENGTH), fitUtf16(logEverythingLine(tr, loc, settings), MessageEmbed.VALUE_MAX_LENGTH), false)
        .build()
}

object ConfigCommand : GuildCommand {
    private fun channelOption(key: String) =
        OptionData(OptionType.CHANNEL, "channel", CommandDefs.desc(key), false).setChannelTypes(ChannelType.TEXT, ChannelType.NEWS)

    override val data: List<CommandData> = listOf(
        Jda.slash("config", CommandDefs.desc("cmd-config-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                SubcommandData("log-channel", CommandDefs.desc("cmd-config-log-channel-desc"))
                    .addOptions(channelOption("cmd-config-log-channel-opt-channel-desc")),
                SubcommandData("log-level", CommandDefs.desc("cmd-config-log-level-desc")).addOptions(
                    OptionData(OptionType.INTEGER, "level", CommandDefs.desc("cmd-config-log-level-opt-level-desc"), true)
                        .setRequiredRange(LOG_LEVEL_RANGE.first.toLong(), LOG_LEVEL_RANGE.last.toLong()),
                ),
                SubcommandData("announcements-channel", CommandDefs.desc("cmd-config-announcements-channel-desc"))
                    .addOptions(channelOption("cmd-config-announcements-channel-opt-channel-desc")),
                SubcommandData("weekly-report", CommandDefs.desc("cmd-config-weekly-report-desc")).addOptions(
                    OptionData(OptionType.BOOLEAN, "enabled", CommandDefs.desc("cmd-config-weekly-report-opt-enabled-desc"), true),
                ),
                SubcommandData("log-everything", CommandDefs.desc("cmd-config-log-everything-desc")).addOptions(
                    OptionData(OptionType.BOOLEAN, "enabled", CommandDefs.desc("cmd-config-log-everything-opt-enabled-desc"), true),
                ),
                SubcommandData("view", CommandDefs.desc("cmd-config-view-desc")),
            ),
    )

    override fun handles(name: String): Boolean = name == "config"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName
        val mapped = requireLevel(app, cx, configRequiredLevel(sub))
        val tr = app.tr
        val loc = cx.locale
        val user = e.user.idLong
        val text: String? = when (sub) {
            "log-channel" -> {
                val channel = e.getOption("channel")?.asChannel
                if (channel != null) {
                    checkLogChannel(cx.guildId, channel.guild.idLong, channel.idLong, cx.guild.selfMember.getPermissions(channel))
                    dbIo { app.guilds.setLogChannel(cx.guildId, channel.idLong) }
                    app.scanner.invalidate(cx.guildId)
                    app.logSettings.invalidate(cx.guildId)
                    log.info("settings changed guild={} user={} command=config log-channel channel={}", cx.guildId, user, channel.idLong)
                    tr.t(loc, "config-log-channel-set", mapOf("channel" to "<#${channel.idLong}>"))
                } else {
                    dbIo { app.guilds.setLogChannel(cx.guildId, null) }
                    app.scanner.invalidate(cx.guildId)
                    app.logSettings.invalidate(cx.guildId)
                    log.info("log channel cleared guild={} user={} command=config log-channel", cx.guildId, user)
                    tr.t(loc, "config-log-channel-cleared")
                }
            }
            "log-level" -> {
                val level = parseLogLevel(e.getOption("level")?.asLong ?: throw ModException.Discord("missing option `level`"))
                dbIo { app.guilds.setLogLevel(cx.guildId, level) }
                app.scanner.invalidate(cx.guildId)
                app.logSettings.invalidate(cx.guildId)
                log.info("settings changed guild={} user={} command=config log-level level={}", cx.guildId, user, level)
                logLevelSetText(tr, loc, level, cx.settings.logChannelId != null)
            }
            "announcements-channel" -> {
                val channel = e.getOption("channel")?.asChannel
                if (channel != null) {
                    // The same checks as a log channel: the bot must be able to post there.
                    checkLogChannel(cx.guildId, channel.guild.idLong, channel.idLong, cx.guild.selfMember.getPermissions(channel))
                    dbIo { app.guilds.setAnnouncementsChannel(cx.guildId, channel.idLong) }
                    log.info("settings changed guild={} user={} command=config announcements-channel channel={}", cx.guildId, user, channel.idLong)
                    tr.t(loc, "config-announcements-set", mapOf("channel" to "<#${channel.idLong}>"))
                } else {
                    dbIo { app.guilds.setAnnouncementsChannel(cx.guildId, null) }
                    log.info("announcements channel cleared guild={} user={}", cx.guildId, user)
                    tr.t(loc, "config-announcements-cleared")
                }
            }
            "weekly-report" -> {
                val on = e.getOption("enabled")?.asBoolean ?: throw ModException.Discord("missing option `enabled`")
                dbIo { app.guilds.setWeeklyReport(cx.guildId, on) }
                log.info("settings changed guild={} user={} command=config weekly-report enabled={}", cx.guildId, user, on)
                weeklyReportSetText(tr, loc, on, cx.settings.logChannelId != null && cx.settings.effectiveLogLevel >= 1)
            }
            "log-everything" -> {
                val on = e.getOption("enabled")?.asBoolean ?: throw ModException.Discord("missing option `enabled`")
                dbIo { app.guilds.setLogEverything(cx.guildId, on) }
                app.scanner.invalidate(cx.guildId)
                app.logSettings.invalidate(cx.guildId)
                log.info("settings changed guild={} user={} command=config log-everything enabled={}", cx.guildId, user, on)
                logEverythingSetText(tr, loc, on, cx.settings.logChannelId != null)
            }
            "view" -> null
            else -> throw ModException.Discord("unknown /config subcommand `$sub`")
        }
        if (text != null) {
            e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
            return
        }
        val s = cx.settings
        val target = resolveNoticeChannel(s.announcementsChannelId, candidatesOf(cx.guild), s.logChannelId, s.logLevel)
        val embed = configViewEmbed(tr, loc, s, announcementsText(tr, loc, target), mapped)
        e.hook.editOriginalEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
    }
}
