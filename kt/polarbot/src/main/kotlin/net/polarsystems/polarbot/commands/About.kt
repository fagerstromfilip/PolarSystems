package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.BuildInfo
import net.polarsystems.polarbot.commands.`fun`.Rand
import net.polarsystems.polarbot.commands.`fun`.randBelow
import kotlinx.coroutines.future.await

/** Public source code of the running bot. */
const val SOURCE_URL: String = "https://github.com/fagerstromfilip/PolarSystems"

/** Support and data-protection contact, shown in `/about`, `/help` and `/privacy info`. */
const val CONTACT_EMAIL: String = "contact@polarsystems.net"

const val DOCS_URL: String = "https://docs.polarsystems.net"
const val PRIVACY_URL: String = "https://docs.polarsystems.net/privacy.html"

/** Number of `about-tagline-N` texts in main.ftl. */
const val ABOUT_TAGLINES: Int = 12

/** Most commands listed under "Try these". */
const val ABOUT_MAX_TRY: Int = 8

/** Commands shown first under "Try these", when they exist. */
private val TRY_PRIORITY = listOf("gif", "steal", "ping", "8ball", "fight", "coinflip", "roll", "choose", "rate", "ship")

/** Everything `/about` shows, so the embed can be built and tested without a Discord connection. */
data class AboutInfo(
    val version: String,
    val rev: String,
    val date: String,
    val channel: String,
    val uptimeSeconds: Long,
    val pingMs: Long,
    val guilds: Int,
    val usedMb: Long,
    val maxMb: Long,
    val javaVersion: String,
    /** Names of every registered command (slash and context menu). */
    val commandNames: List<String>,
)

/** Names of every command in the registry. */
fun registryCommandNames(): List<String> = Commands.all().map { it.name }

/** `3 d 4 h`, `5 h 2 min`, `12 min`, `42 s`. */
fun formatUptime(tr: Translator, loc: Locale, seconds: Long): String {
    val s = maxOf(seconds, 0)
    val d = s / 86_400
    val h = s % 86_400 / 3_600
    val m = s % 3_600 / 60
    val (key, args) = when {
        d > 0 -> "about-uptime-days" to mapOf("d" to "$d", "h" to "$h")
        h > 0 -> "about-uptime-hours" to mapOf("h" to "$h", "m" to "$m")
        m > 0 -> "about-uptime-minutes" to mapOf("m" to "$m")
        else -> "about-uptime-seconds" to mapOf("s" to "$s")
    }
    return tr.t(loc, key, args)
}

/** Slash commands to suggest: priority ones first, then registry order; at most [ABOUT_MAX_TRY]; never `/about`. */
fun tryCommands(names: List<String>): List<String> {
    val slash = names.filter { it != "about" && it != MENU_NAME }
    val first = TRY_PRIORITY.filter { it in slash }
    return (first + slash.filter { it !in first }).take(ABOUT_MAX_TRY)
}

/** The `/about` embed. [rand] picks the tagline. */
fun aboutEmbed(tr: Translator, loc: Locale, info: AboutInfo, rand: Rand = ::randBelow): MessageEmbed {
    val commit = if (info.rev == "unknown") "`${info.rev}`" else "[`${info.rev.take(7)}`]($SOURCE_URL/commit/${info.rev})"
    val build = tr.t(
        loc, "about-build-body",
        mapOf("version" to info.version, "channel" to info.channel, "commit" to commit, "date" to info.date),
    )
    val ping = if (info.pingMs < 0) tr.t(loc, "about-ping-unknown") else tr.t(loc, "about-ping", mapOf("ms" to "${info.pingMs}"))
    val status = tr.t(
        loc, "about-status-body",
        mapOf(
            "uptime" to formatUptime(tr, loc, info.uptimeSeconds),
            "ping" to ping,
            "guilds" to "${info.guilds}",
            "used" to "${info.usedMb}",
            "max" to "${info.maxMb}",
            "runtime" to tr.t(loc, "about-runtime", mapOf("java" to info.javaVersion)),
        ),
    )
    val commands = tryCommands(info.commandNames).joinToString(" ") { "`/$it`" }
    val tryLines = buildList {
        if (commands.isNotEmpty()) add(tr.t(loc, "about-try-commands", mapOf("commands" to commands)))
        if (MENU_NAME in info.commandNames) add(tr.t(loc, "about-try-makegif"))
    }.joinToString("\n")
    val links = tr.t(
        loc, "about-links-body",
        mapOf("docs" to DOCS_URL, "privacy" to PRIVACY_URL, "source" to SOURCE_URL, "contact" to CONTACT_EMAIL),
    )
    val b = EmbedBuilder()
        .setTitle(tr.t(loc, "about-title", mapOf("version" to info.version)))
        .setDescription(tr.t(loc, "about-tagline-${rand(ABOUT_TAGLINES.toLong()) + 1}"))
        .setColor(0x7FD3F7)
        .addField(tr.t(loc, "about-field-build"), build, false)
        .addField(tr.t(loc, "about-field-status"), status, false)
    if (tryLines.isNotEmpty()) b.addField(tr.t(loc, "about-field-try"), tryLines, false)
    return b.addField(tr.t(loc, "about-field-links"), links, false)
        .setFooter(tr.t(loc, "about-footer"))
        .build()
}

/** Link buttons: docs, source, add to my apps, invite to a server. */
fun aboutButtons(tr: Translator, loc: Locale, appId: String): List<Button> = listOf(
    Button.link(DOCS_URL, tr.t(loc, "about-button-docs")),
    Button.link(SOURCE_URL, tr.t(loc, "about-button-source")),
    Button.link(
        "https://discord.com/oauth2/authorize?client_id=$appId&integration_type=1&scope=applications.commands",
        tr.t(loc, "about-button-add"),
    ),
    Button.link(
        "https://discord.com/oauth2/authorize?client_id=$appId&scope=bot%20applications.commands&permissions=1099511721094",
        tr.t(loc, "about-button-invite"),
    ),
)

private fun uptimeSeconds(): Long =
    java.lang.management.ManagementFactory.getRuntimeMXBean().uptime / 1000

/**
 * `/about`, in guilds and in a DM with the bot (guild install only). It is routed before any guild lookup, so it
 * needs neither a database row nor a member.
 */
object About : OpenCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("about", CommandDefs.desc("cmd-about-desc"))
            .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL),
    )

    override fun handles(name: String): Boolean = name == "about"

    override suspend fun handle(app: App, event: GenericCommandInteractionEvent) {
        val locale = Locale.fromDiscordOrDefault(event.userLocale.locale)
        val rt = Runtime.getRuntime()
        val mb = 1024L * 1024
        val info = AboutInfo(
            version = BuildInfo.VERSION,
            rev = BuildInfo.GIT_REV,
            date = BuildInfo.BUILD_DATE,
            channel = BuildInfo.CHANNEL,
            uptimeSeconds = uptimeSeconds(),
            pingMs = app.jda.gatewayPing,
            guilds = app.jda.guildCache.size().toInt(),
            usedMb = (rt.totalMemory() - rt.freeMemory()) / mb,
            maxMb = rt.maxMemory() / mb,
            javaVersion = System.getProperty("java.version") ?: "?",
            commandNames = registryCommandNames(),
        )
        event.replyEmbeds(aboutEmbed(app.tr, locale, info))
            .addComponents(ActionRow.of(aboutButtons(app.tr, locale, app.jda.selfUser.applicationId)))
            .setEphemeral(true)
            .setAllowedMentions(emptyList())
            .submit()
            .await()
    }
}
