package net.polarsystems.polarbot.commands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevel
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.visibility.alwaysVisible
import net.polarsystems.polarbot.visibility.prepareCommands
import net.polarsystems.polarbot.visibility.requiredLevel
import org.slf4j.LoggerFactory

// /help [command] [topic] (Rust commands/help.rs): the commands the caller can run, details about one command, or a
// topic. Ephemeral; works in DMs. Texts live in help.ftl. Everything is derived from the registered slash commands.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.help")

private const val COLOUR = 0x4FA3D1
private const val EMBED_FIELDS_MAX = 25
private const val EMBED_FIELD_NAME_MAX = 256
private const val EMBED_FIELD_VALUE_MAX = 1024
internal const val EMBED_TOTAL_MAX = 6000

/** Discord: at most 25 autocomplete choices. */
const val AUTOCOMPLETE_MAX = 25

/** Commands that work in a DM with the bot (Rust `commands::DM_COMMANDS`). */
val DM_COMMANDS: List<String> = listOf("about", "privacy", "help")

/** The `topic` option: (shown name, id). */
enum class Topic(val shown: String, val id: String) {
    SCANNER("How the scanner works", "scanner"),
    LEVELS("Permission levels", "levels"),
    PRIVACY("Privacy", "privacy"),
    ;

    companion object {
        fun fromId(id: String): Topic? = entries.firstOrNull { it.id == id }
    }
}

/** Overview groups, in display order. */
enum class Group(val key: String) {
    GENERAL("help-group-general"),
    MODERATION("help-group-moderation"),
    SCANNER("help-group-scanner"),
    CONFIGURATION("help-group-configuration"),
    PRIVACY("help-group-privacy"),
    FUN("help-group-fun"),
}

/**
 * Every command's group, in overview order within the group. A registered command missing here fails
 * `everyCommandHasHelp` (at runtime it would show under General); a name listed here that is not registered fails it too.
 */
internal val GROUPS: List<Pair<String, Group>> = listOf(
    "help" to Group.GENERAL,
    "about" to Group.GENERAL,
    "gif" to Group.GENERAL,
    "steal" to Group.GENERAL,
    "check" to Group.GENERAL,
    "ticket" to Group.GENERAL,
    "link" to Group.GENERAL,
    "verify" to Group.GENERAL,
    "unverify" to Group.GENERAL,
    "server" to Group.CONFIGURATION,
    "ban" to Group.MODERATION,
    "unban" to Group.MODERATION,
    "kick" to Group.MODERATION,
    "timeout" to Group.MODERATION,
    "untimeout" to Group.MODERATION,
    "warn" to Group.MODERATION,
    "warnings" to Group.MODERATION,
    "modlog" to Group.MODERATION,
    "lookup" to Group.MODERATION,
    "purge" to Group.MODERATION,
    "slowmode" to Group.MODERATION,
    "lock" to Group.MODERATION,
    "unlock" to Group.MODERATION,
    "raid" to Group.MODERATION,
    "note" to Group.MODERATION,
    "scanner" to Group.SCANNER,
    "setup" to Group.CONFIGURATION,
    "config" to Group.CONFIGURATION,
    "perms" to Group.CONFIGURATION,
    "welcome" to Group.CONFIGURATION,
    "rolemenu" to Group.CONFIGURATION,
    "privacy" to Group.PRIVACY,
) + listOf(
    "ping", "8ball", "coinflip", "roll", "choose", "rate", "ship", "mock", "clap", "uwu", "yell", "reverse", "sus", "iq",
    "slap", "bonk", "hug", "fight", "advice", "nothing", "explode",
).map { it to Group.FUN }

internal fun groupOf(name: String): Group = GROUPS.firstOrNull { it.first == name }?.second ?: Group.GENERAL

/** Index of [name] in [GROUPS] (overview order); unknown commands go last. */
internal fun orderOf(name: String): Int = GROUPS.indexOfFirst { it.first == name }.let { if (it < 0) GROUPS.size else it }

/** The registered slash commands (message commands such as "Make GIF" have no `/name` and no help). Built once. */
internal val registry: List<SlashCommandData> by lazy { prepareCommands(Commands.all()).filter { it.type == Command.Type.SLASH }.filterIsInstance<SlashCommandData>() }

/**
 * The level a (sub)command needs, by the same rules as the commands' own checks: `setupRequiredLevel` for `/setup`
 * and `/perms`, `configRequiredLevel` for `/config`, otherwise the visibility level (Mod for the moderation commands,
 * User for the always-visible ones). Unknown commands need Owner (fail closed).
 */
fun levelFor(cmd: String, sub: String?): Level = when (cmd) {
    "setup", "perms" -> setupRequiredLevel(cmd, sub)
    "config" -> configRequiredLevel(sub)
    "scanner" -> scannerRequiredLevel(sub)
    "raid" -> raidRequiredLevel(sub)
    "ticket" -> ticketRequiredLevel(sub)
    "server" -> serverRequiredLevel(sub)
    "link" -> linkRequiredLevel(sub)
    else -> requiredLevel(cmd) ?: if (alwaysVisible(cmd)) Level.USER else Level.OWNER
}

/** A subcommand: display name (`group sub` for grouped ones), key suffix (`group-sub`) and its options. */
internal class SubInfo(val display: String, val key: String, val options: List<OptionData>)

/** Subcommands of [cmd], groups flattened. Empty without subcommands. */
internal fun subcommands(cmd: SlashCommandData): List<SubInfo> =
    cmd.subcommands.map { SubInfo(it.name, it.name, it.options) } +
        cmd.subcommandGroups.flatMap { g -> g.subcommands.map { SubInfo("${g.name} ${it.name}", "${g.name}-${it.name}", it.options) } }

/** The lowest level that can run some part of [cmd] (what the overview filters on). */
fun commandLevel(cmd: SlashCommandData): Level {
    val subs = subcommands(cmd)
    if (subs.isEmpty()) return levelFor(cmd.name, null)
    return subs.minOf { levelFor(cmd.name, it.display) }
}

/** Whether the overview shows [cmd]: in a DM (`level == null`) the DM commands, in a guild the commands [level] allows. */
fun canRun(cmd: SlashCommandData, level: Level?): Boolean =
    if (level == null) cmd.name in DM_COMMANDS else commandLevel(cmd) <= level

private fun levelName(tr: Translator, loc: Locale, level: Level): String = tr.t(loc, levelKey(level))

/** UTF-16 units Discord counts towards [EMBED_TOTAL_MAX] (JDA's unit). */
private fun embedChars(title: String, description: String, footer: String, fields: List<Pair<String, String>>): Int =
    title.length + description.length + footer.length + fields.sumOf { it.first.length + it.second.length }

/** Builds the embed, dropping trailing fields until it fits Discord's limits. */
internal fun buildEmbed(title: String, description: String, fields: List<Pair<String, String>>, footer: String): MessageEmbed {
    val t = fitUtf16(truncateChars(title, MessageEmbed.TITLE_MAX_LENGTH), MessageEmbed.TITLE_MAX_LENGTH)
    val d = fitUtf16(truncateChars(description, MessageEmbed.DESCRIPTION_MAX_LENGTH), MessageEmbed.DESCRIPTION_MAX_LENGTH)
    val f = fitUtf16(truncateChars(footer, MessageEmbed.TEXT_MAX_LENGTH), MessageEmbed.TEXT_MAX_LENGTH)
    val kept = fields.take(EMBED_FIELDS_MAX).map {
        fitUtf16(truncateChars(it.first, EMBED_FIELD_NAME_MAX), EMBED_FIELD_NAME_MAX) to
            fitUtf16(truncateChars(it.second, EMBED_FIELD_VALUE_MAX), EMBED_FIELD_VALUE_MAX)
    }.toMutableList()
    while (embedChars(t, d, f, kept) > EMBED_TOTAL_MAX && kept.isNotEmpty()) kept.removeAt(kept.lastIndex)
    val b = EmbedBuilder().setTitle(t).setColor(COLOUR).setDescription(d).setFooter(f)
    for ((name, value) in kept) b.addField(name, value, false)
    return b.build()
}

private fun footer(tr: Translator, loc: Locale, level: Level?): String =
    if (level != null) tr.t(loc, "help-your-level", mapOf("level" to levelName(tr, loc, level))) else tr.t(loc, "help-dm-footer")

/**
 * The overview: the commands [level] may run (`null`: in a DM), grouped, each with its summary and an example (the Fun
 * commands as one line of names).
 * Examples are left out if the full list would not fit.
 */
fun overviewEmbed(tr: Translator, loc: Locale, commands: List<SlashCommandData>, level: Level?): MessageEmbed {
    val visible = commands.filter { canRun(it, level) }.sortedWith(compareBy({ groupOf(it.name) }, { orderOf(it.name) }))
    val intro = if (level != null) tr.t(loc, "help-intro-guild", mapOf("level" to levelName(tr, loc, level))) else tr.t(loc, "help-intro-dm")
    fun render(examples: Boolean): String {
        val out = StringBuilder(intro)
        for (group in Group.entries) {
            val inGroup = visible.filter { groupOf(it.name) == group }
            if (inGroup.isEmpty()) continue
            out.append("\n\n**").append(tr.t(loc, group.key)).append("**")
            if (group == Group.FUN) {
                // The Fun commands are jokes: one line of names (their own help has the rest), so the overview stays well
                // inside Discord's 4096 characters even for Owners.
                out.append('\n').append(inGroup.joinToString(" ") { "`/${it.name}`" }).append(" · ").append(tr.t(loc, "help-fun-note"))
                continue
            }
            for (c in inGroup) {
                out.append("\n`/${c.name}` · ").append(tr.t(loc, "help-${c.name}-summary"))
                if (examples) out.append("\n↳ `").append(tr.t(loc, "help-${c.name}-example")).append('`')
            }
        }
        return out.append("\n\n").append(tr.t(loc, "help-topics")).toString()
    }
    var description = render(true)
    if (description.length > MessageEmbed.DESCRIPTION_MAX_LENGTH) description = render(false)
    val support = tr.t(loc, "help-support", mapOf("contact" to CONTACT_EMAIL))
    return buildEmbed(tr.t(loc, "help-title"), description, emptyList(), "${footer(tr, loc, level)}\n$support")
}

/** `• `name` (required): explanation` lines for [options]; [prefix] is the key prefix (`help-<cmd>` or `help-<cmd>-sub-<sub>`). */
private fun optionLines(tr: Translator, loc: Locale, prefix: String, options: List<OptionData>): String {
    val required = tr.t(loc, "help-option-required")
    val optional = tr.t(loc, "help-option-optional")
    return options.joinToString("\n") { o ->
        "• `${o.name}` (${if (o.isRequired) required else optional}): ${tr.t(loc, "$prefix-opt-${o.name}")}"
    }
}

/**
 * Details of one command: what it does, the level it needs (per subcommand), every subcommand and option, examples.
 * [caller] is the caller's level (`null` in a DM).
 */
fun detailEmbed(tr: Translator, loc: Locale, cmd: SlashCommandData, caller: Level?): MessageEmbed {
    val name = cmd.name
    val subs = subcommands(cmd)
    val lowest = commandLevel(cmd)
    val highest = subs.maxOfOrNull { levelFor(name, it.display) } ?: lowest
    val lowestName = levelName(tr, loc, lowest)
    val levelLine = tr.t(loc, if (highest > lowest) "help-detail-level-subs" else "help-detail-level", mapOf("level" to lowestName))
    val whereLine = tr.t(loc, if (name in DM_COMMANDS) "help-detail-dm-ok" else "help-detail-guild-only")
    val description = StringBuilder("${tr.t(loc, "help-$name-details")}\n\n$levelLine\n$whereLine")
    if (caller != null && caller < lowest) {
        description.append("\n\n").append(tr.t(loc, "help-cannot-run", mapOf("level" to lowestName)))
    }
    if (cmd.options.isEmpty() && subs.isEmpty()) description.append("\n\n").append(tr.t(loc, "help-detail-no-options"))
    description.append("\n\n${tr.t(loc, "help-detail-examples")}\n${tr.t(loc, "help-$name-examples")}")

    val fields = if (subs.isEmpty()) {
        if (cmd.options.isEmpty()) emptyList()
        else listOf(tr.t(loc, "help-detail-options") to optionLines(tr, loc, "help-$name", cmd.options))
    } else {
        subs.map { s ->
            val prefix = "help-$name-sub-${s.key}"
            val level = levelName(tr, loc, levelFor(name, s.display))
            val value = StringBuilder(tr.t(loc, prefix))
            if (s.options.isNotEmpty()) value.append('\n').append(optionLines(tr, loc, prefix, s.options))
            "/$name ${s.display} · $level" to value.toString()
        }
    }
    return buildEmbed("/$name", description.toString(), fields, footer(tr, loc, caller))
}

/** A topic: title and body. */
fun topicEmbed(tr: Translator, loc: Locale, topic: Topic, caller: Level?): MessageEmbed =
    buildEmbed(tr.t(loc, "help-topic-${topic.id}-title"), tr.t(loc, "help-topic-${topic.id}-body"), emptyList(), footer(tr, loc, caller))

/** What to reply: an embed, or text (unknown command). */
sealed interface HelpReply {
    data class Embed(val embed: MessageEmbed) : HelpReply
    data class Text(val text: String) : HelpReply
}

/** The reply for `/help` with the caller's level (`null` in a DM). `command` wins over `topic`; neither gives the overview. */
fun helpReplyFor(tr: Translator, loc: Locale, command: String?, topic: Topic?, level: Level?): HelpReply {
    if (command != null) {
        val wanted = rustTrim(command).trimStart('/').lowercase()
        val found = registry.firstOrNull { it.name == wanted }
        return if (found != null) {
            HelpReply.Embed(detailEmbed(tr, loc, found, level))
        } else {
            val shown = wanted.filter { it != '`' }.codePoints().limit(32).toArray().let { String(it, 0, it.size) }
            HelpReply.Text(tr.t(loc, "help-unknown-command", mapOf("name" to shown)))
        }
    }
    if (topic != null) return HelpReply.Embed(topicEmbed(tr, loc, topic, level))
    return HelpReply.Embed(overviewEmbed(tr, loc, registry, level))
}

/**
 * Command names matching [typed] (case-insensitive, a leading `/` ignored): prefix matches first, then other
 * substring matches, each in overview order; at most 25.
 */
fun suggestions(names: Iterable<String>, typed: String): List<String> {
    val t = rustTrim(typed).trimStart('/').lowercase()
    return names.filter { it.contains(t) }
        .sortedWith(compareBy<String>({ !it.startsWith(t) }, { orderOf(it) }, { it }))
        .take(AUTOCOMPLETE_MAX)
}

object HelpCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("help", CommandDefs.desc("cmd-help-desc"))
            .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(
                OptionData(OptionType.STRING, "command", CommandDefs.desc("cmd-help-opt-command-desc"), false)
                    .setAutoComplete(true).setMaxLength(32),
                OptionData(OptionType.STRING, "topic", CommandDefs.desc("cmd-help-opt-topic-desc"), false)
                    .addChoices(Topic.entries.map { Command.Choice(it.shown, it.id) }),
            ),
    )

    override fun handles(name: String): Boolean = name == "help"

    override suspend fun handle(app: App, cx: GuildCx) {
        val level = callerLevel(app, cx).first
        send(app, cx.event, cx.locale, level)
    }

    override suspend fun handleDm(app: App, cx: DmCx) = send(app, cx.event, cx.locale, null)

    private suspend fun send(app: App, e: net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent, locale: Locale, level: Level?) {
        val topicId = e.getOption("topic")?.asString
        val topic = if (topicId == null) null else Topic.fromId(topicId) ?: throw ModException.Discord("unknown help topic `$topicId`")
        when (val reply = helpReplyFor(app.tr, locale, e.getOption("command")?.asString, topic, level)) {
            is HelpReply.Embed -> e.hook.editOriginalEmbeds(reply.embed).setAllowedMentions(emptyList()).submit().await()
            is HelpReply.Text -> e.hook.editOriginal(reply.text).setAllowedMentions(emptyList()).submit().await()
        }
    }

    /** Answers an autocomplete request for `/help command:`; other commands' and options' requests are ignored. */
    suspend fun autocomplete(event: CommandAutoCompleteInteractionEvent) {
        if (event.name != "help" || event.focusedOption.name != "command") return
        val choices = suggestions(registry.map { it.name }, event.focusedOption.value).map { Command.Choice(it, it) }
        try {
            event.replyChoices(choices).submit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.debug("failed to answer autocomplete: {}", e.toString())
        }
    }
}
