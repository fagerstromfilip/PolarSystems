package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.MessageContextInteractionEvent
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandGroupData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.db.ChannelMode
import net.polarsystems.polarbot.db.ChannelRule
import net.polarsystems.polarbot.db.CUSTOM_PHRASES_MAX
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MAX_CHARS
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MIN_CHARS
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MIN_WEIGHT
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MAX_WEIGHT
import net.polarsystems.polarbot.db.CustomPhrase
import net.polarsystems.polarbot.db.CustomPhrasesRepo
import net.polarsystems.polarbot.db.DomainList
import net.polarsystems.polarbot.db.HackedAction
import net.polarsystems.polarbot.db.NsfwAction
import net.polarsystems.polarbot.db.PunishAction
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.ScanStats
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.db.TIMEOUT_SECS_RANGE
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.moderation.DurationError
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.formatDuration
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.isRustWhitespace
import net.polarsystems.polarbot.moderation.requireDuration
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.scan.isOfficial
import net.polarsystems.scan.normalizePhrase
import net.polarsystems.scan.registrableDomain
import net.polarsystems.scan.webDomainHost
import org.slf4j.LoggerFactory
import java.time.Duration

// /scanner ... (Rust commands/scanner.rs): scanner settings (Admin). After every change the scanner's guild cache is
// invalidated and an info line is logged. `/scanner analyze` and the "Analyze with PolarBot" message command ([Analyze.kt])
// need Mod ([scannerRequiredLevel]). Rust's /scanner never calls `visibility.request_sync` (the commands' visibility does not
// depend on any scanner setting), so neither does this port.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.scanner")

/** Embed colour for the status overview. */
private const val STATUS_COLOUR = 0x4FA3D1

/** Longest accepted domain (DNS limit). */
private const val DOMAIN_MAX = 253

/** Max characters per list line in the status embed's rules field (4 lines + labels stay under the 1024-char field limit). */
const val RULE_LINE_MAX = 220

/** Discord's limit for an embed field value. */
private const val STATUS_FIELD_MAX = 1024

/** Subcommand names, in definition order. */
val SCANNER_SUBCOMMANDS: List<String> = listOf(
    "status", "enable", "disable", "actions", "thresholds", "punishment", "hacked", "mod-role", "invites", "channel",
    "channel-mode", "exempt-role", "allow", "block", "unlist", "nsfw-links", "analyze",
)

/** The `/scanner phrase` subcommands (group `phrase`), as the display names `/help` and [scannerRequiredLevel] use. All need Admin. */
val SCANNER_PHRASE_SUBCOMMANDS: List<String> = listOf("phrase add", "phrase remove", "phrase list")

/** Subcommands a Mod may run; every other one needs Admin. */
val MOD_SUBCOMMANDS: List<String> = listOf("analyze")

/** The level the "Analyze with PolarBot" message command needs. */
val MENU_LEVEL: Level = Level.MOD

/** The level a `/scanner` subcommand needs: Mod for [MOD_SUBCOMMANDS], Admin for every other known one, Owner for anything else (fail closed). */
fun scannerRequiredLevel(sub: String?): Level = when {
    sub != null && sub in MOD_SUBCOMMANDS -> Level.MOD
    sub != null && (sub in SCANNER_SUBCOMMANDS || sub in SCANNER_PHRASE_SUBCOMMANDS) -> Level.ADMIN
    else -> Level.OWNER
}

// ---- choices (name, value) exactly as Rust's CommandOption enums ----

val PUNISH_CHOICES: List<Pair<String, String>> =
    listOf("No punishment" to "none", "Timeout" to "timeout", "Kick" to "kick", "Ban" to "ban")
val HACKED_CHOICES: List<Pair<String, String>> =
    listOf("Do nothing" to "none", "Delete the messages" to "delete", "Delete the messages and time out" to "delete_timeout")
val NSFW_CHOICES: List<Pair<String, String>> =
    listOf("Ignore" to "ignore", "Log" to "log", "Delete" to "delete", "Delete and time out" to "delete_timeout")
val CHANNEL_RULE_CHOICES: List<Pair<String, String>> =
    listOf("Monitor" to "monitor", "Exempt" to "exempt", "Clear the rule" to "clear")
val CHANNEL_MODE_CHOICES: List<Pair<String, String>> =
    listOf("All channels except exempt ones" to "all", "Only monitored channels" to "selected")

/** `null` (`clear`) removes the channel's rule (Rust `ChannelRuleChoice::rule`). */
fun channelRuleOf(choice: String): ChannelRule? = when (choice) {
    "monitor" -> ChannelRule.MONITOR
    "exempt" -> ChannelRule.EXEMPT
    "clear" -> null
    else -> throw ModException.Discord("invalid channel rule choice `$choice`")
}

private fun <T : Any> choice(value: String?, parse: (String) -> T?, what: String): T =
    value?.let(parse) ?: throw ModException.Discord("invalid $what choice `$value`")

// ---- pure helpers ----

/**
 * Merges the given thresholds into [current] (`log, delete, punish`). At least one must be given, each in 1..=100, and the
 * result must keep `log <= delete <= punish`. Failures are [ModException]s carrying the i18n key.
 */
fun mergeThresholds(current: Triple<Int, Int, Int>, log: Long?, delete: Long?, punish: Long?): Triple<Int, Int, Int> {
    if (log == null && delete == null && punish == null) throw ModException("err-scanner-thresholds-none")
    fun pick(given: Long?, cur: Int): Int = when {
        given == null -> cur
        given in 1..100 -> given.toInt()
        else -> throw ModException("err-scanner-threshold-range")
    }
    val merged = Triple(pick(log, current.first), pick(delete, current.second), pick(punish, current.third))
    if (merged.first <= merged.second && merged.second <= merged.third) return merged
    throw ModException("err-scanner-thresholds-order")
}

/** Timeout length from user input (`requireDuration`, max 28 days), at least 60 s. */
fun timeoutSecsFrom(input: String): Int = checkTimeoutSecs(requireDuration(input).seconds)

/** The punishment timeout length in seconds: at least 60 s, at most [TIMEOUT_SECS_RANGE]'s end. Failures are [ModException]s carrying the i18n key. */
fun checkTimeoutSecs(secs: Long): Int {
    if (secs < TIMEOUT_SECS_RANGE.first) throw ModException("err-scanner-timeout-too-short")
    if (secs > TIMEOUT_SECS_RANGE.last) throw ModException.InvalidDuration(DurationError.TooLong())
    return secs.toInt()
}

/**
 * Normalizes user input to a registrable domain (ASCII, lowercase, punycode). Accepts `example.com`,
 * `https://www.Example.com/path?x`, `*.example.com`, `exämple.com`. Refuses IPs, user-info, ports-only junk, invalid
 * characters, names without a dot, longer than 253 chars and bare public suffixes (`co.uk`). Failures are [ModException]s
 * carrying the i18n key. Same steps as Rust `normalize_domain` (the URL parse is `:polar-scan`'s WHATWG host parser).
 */
fun normalizeDomain(input: String): String {
    val bad = "err-scanner-bad-domain"
    val trimmed = rustTrim(input)
    val s = trimmed.removePrefix("*.")
    if (s.isEmpty() || s.any { isRustWhitespace(it.code) || it == '@' || it == '\\' }) throw ModException(bad)
    val withScheme = if ("://" in s) {
        val lower = s.lowercase(java.util.Locale.ROOT)
        if (!(lower.startsWith("http://") || lower.startsWith("https://"))) throw ModException(bad)
        s
    } else {
        "http://$s"
    }
    val host = webDomainHost(withScheme)?.trimEnd('.') ?: throw ModException(bad)
    if (!validAsciiHost(host)) throw ModException(bad)
    val reg = registrableDomain(host)
    if ('.' !in reg || !validAsciiHost(reg)) throw ModException(bad)
    // A bare public suffix (`co.uk`) is its own "registrable domain" only because the public suffix list has no eTLD+1 for it;
    // a child label then changes the result.
    if (registrableDomain("x.$reg") != reg) throw ModException("err-scanner-public-suffix")
    return reg
}

/** `[a-z0-9-]` labels of 1..=63 chars separated by dots, at least one dot, <= 253 chars, no label starting or ending with `-`, and not all-numeric (IPv4-like). */
private fun validAsciiHost(host: String): Boolean {
    if (host.isEmpty() || host.length > DOMAIN_MAX || '.' !in host) return false
    val labelsOk = host.split('.').all { l ->
        l.length in 1..63 && !l.startsWith('-') && !l.endsWith('-') && l.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
    }
    val tldNumeric = host.substringAfterLast('.').all { it in '0'..'9' }
    return labelsOk && !tldNumeric
}

/** `@everyone` (role id == guild id) can't be the mod role or an exempt role. */
fun validateScannerRole(guild: Long, role: Long) {
    if (role == guild) throw ModException("err-scanner-everyone-role")
}

/** Joins [items] with [sep], kept within [max] chars; items that do not fit become a final `…`. Empty input => [none]. */
fun joinLimited(items: List<String>, sep: String, max: Int, none: String): String {
    if (items.isEmpty()) return none
    fun chars(s: String) = s.codePointCount(0, s.length)
    val out = StringBuilder()
    var len = 0
    for ((i, item) in items.withIndex()) {
        val sepLen = if (out.isEmpty()) 0 else chars(sep)
        val itemLen = chars(item)
        // Room for the item and, unless it is the last one, a separator plus `…`.
        val reserve = if (i + 1 < items.size) chars(sep) + 1 else 0
        if (len + sepLen + itemLen + reserve > max) {
            if (out.isNotEmpty()) out.append(sep)
            out.append('…')
            return out.toString()
        }
        if (sepLen > 0) out.append(sep)
        out.append(item)
        len += sepLen + itemLen
    }
    return out.toString()
}

/** Translated punishment description, e.g. "Timeout for 1 h". */
fun punishmentText(tr: Translator, loc: Locale, s: ScanSettings): String = when (s.punishAction) {
    PunishAction.NONE -> tr.t(loc, "scanner-punish-none")
    PunishAction.TIMEOUT ->
        tr.t(loc, "scanner-punish-timeout", mapOf("duration" to formatDuration(Duration.ofSeconds(s.timeoutSecs.toLong()), loc, tr)))
    PunishAction.KICK -> tr.t(loc, "scanner-punish-kick")
    PunishAction.BAN -> tr.t(loc, "scanner-punish-ban")
}

/** The status / reply text for an NSFW-link action. */
fun nsfwKey(a: NsfwAction): String = when (a) {
    NsfwAction.IGNORE -> "scanner-nsfw-ignore"
    NsfwAction.LOG -> "scanner-nsfw-log"
    NsfwAction.DELETE -> "scanner-nsfw-delete"
    NsfwAction.DELETE_TIMEOUT -> "scanner-nsfw-delete-timeout"
}

fun hackedKey(a: HackedAction): String = when (a) {
    HackedAction.NONE -> "scanner-hacked-none"
    HackedAction.DELETE -> "scanner-hacked-delete"
    HackedAction.DELETE_TIMEOUT -> "scanner-hacked-delete_timeout"
}

fun modeKey(m: ChannelMode): String = when (m) {
    ChannelMode.ALL -> "scanner-mode-all"
    ChannelMode.SELECTED -> "scanner-mode-selected"
}

// ---- /scanner status ----

/** Everything `/scanner status` shows, loaded once. */
class StatusView(
    val settings: ScanSettings,
    val rules: List<Pair<Long, ChannelRule>> = emptyList(),
    val exemptRoles: List<Long> = emptyList(),
    val allow: Set<String> = emptySet(),
    val block: Set<String> = emptySet(),
    val threatEntries: Int,
    /** Domains on the adult-site lists. */
    val adultEntries: Int,
    val stats: ScanStats = ScanStats(),
)

/**
 * The channel, role and domain rules as one field value: only the lists that apply to the channel mode and are not empty (in
 * `selected` mode the monitored list always shows, since it decides what is scanned). Each line stays within [RULE_LINE_MAX].
 */
fun rulesText(tr: Translator, loc: Locale, v: StatusView): String {
    fun channelsWith(want: ChannelRule) = v.rules.filter { it.second == want }.map { "<#${it.first}>" }
    fun sorted(set: Set<String>) = set.map { "`$it`" }.sorted()
    val roles = v.exemptRoles.map { "<@&$it>" }
    val none = tr.t(loc, "scanner-none")

    class Entry(val key: String, val items: List<String>, val sep: String, val always: Boolean)
    val lists = mutableListOf<Entry>()
    when (v.settings.channelMode) {
        ChannelMode.ALL -> lists += Entry("scanner-status-exempt-channels", channelsWith(ChannelRule.EXEMPT), " ", false)
        ChannelMode.SELECTED -> lists += Entry("scanner-status-monitored", channelsWith(ChannelRule.MONITOR), " ", true)
    }
    lists += Entry("scanner-status-exempt-roles", roles, " ", false)
    lists += Entry("scanner-status-allow", sorted(v.allow), ", ", false)
    lists += Entry("scanner-status-block", sorted(v.block), ", ", false)

    val lines = lists.filter { it.always || it.items.isNotEmpty() }
        .map { "**${tr.t(loc, it.key)}:** ${joinLimited(it.items, it.sep, RULE_LINE_MAX, none)}" }
    return if (lines.isEmpty()) tr.t(loc, "scanner-status-no-rules") else lines.joinToString("\n")
}

/** A field value within Rust's code-point limit and JDA's UTF-16 one. */
private fun fieldValue(v: String): String = fitUtf16(truncateChars(v, STATUS_FIELD_MAX), MessageEmbed.VALUE_MAX_LENGTH)

/**
 * The `/scanner status` embed (pure, for tests). In log-only mode the punishment and hacked-account settings are marked
 * inactive; without a mod role a hint says how to set one.
 */
fun statusEmbed(tr: Translator, loc: Locale, v: StatusView): MessageEmbed {
    val s = v.settings
    fun onOff(on: Boolean, yes: String, no: String) = tr.t(loc, if (on) yes else no)
    fun inactive(text: String) = if (s.actionsEnabled) text else "$text ${tr.t(loc, "scanner-status-inactive")}"
    val thresholds = tr.t(
        loc, "scanner-status-thresholds-value",
        mapOf("log" to s.logThreshold.toLong(), "delete" to s.deleteThreshold.toLong(), "punish" to s.punishThreshold.toLong()),
    )
    val modRole = s.modRoleId?.let { "<@&$it>" }
        ?: "${tr.t(loc, "scanner-none")}\n${tr.t(loc, "scanner-status-mod-role-hint")}"
    val nsfwDeletes = s.nsfwAction == NsfwAction.DELETE || s.nsfwAction == NsfwAction.DELETE_TIMEOUT
    val nsfw = run {
        val action = tr.t(loc, nsfwKey(s.nsfwAction)).let { if (nsfwDeletes) inactive(it) else it }
        "$action\n${tr.t(loc, "scanner-status-nsfw-lists", mapOf("count" to v.adultEntries.toLong()))}"
    }
    val stats = tr.t(
        loc, "scanner-status-stats-value",
        mapOf(
            "today_flagged" to v.stats.today.flagged, "today_acted" to v.stats.today.acted,
            "week_flagged" to v.stats.week.flagged, "week_acted" to v.stats.week.acted,
        ),
    )
    val b = EmbedBuilder()
        .setTitle(fitUtf16(tr.t(loc, "scanner-status-title"), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(STATUS_COLOUR)
    fun field(nameKey: String, value: String, inline: Boolean) {
        b.addField(fitUtf16(tr.t(loc, nameKey), MessageEmbed.TITLE_MAX_LENGTH), fieldValue(value), inline)
    }
    field("scanner-status-enabled", onOff(s.enabled, "scanner-on", "scanner-off"), true)
    field("scanner-status-actions", onOff(s.actionsEnabled, "scanner-actions-status-on", "scanner-actions-status-off"), true)
    field("scanner-status-thresholds", thresholds, true)
    field("scanner-status-punishment", inactive(punishmentText(tr, loc, s)), true)
    field("scanner-status-hacked", inactive(tr.t(loc, hackedKey(s.hackedAction))), true)
    field("scanner-status-mod-role", modRole, true)
    field("scanner-status-invites", onOff(s.allowInvites, "scanner-invites-allowed", "scanner-invites-flagged"), true)
    field("scanner-status-channel-mode", tr.t(loc, modeKey(s.channelMode)), true)
    field("scanner-status-threat", v.threatEntries.toString(), true)
    field("scanner-status-nsfw", nsfw, true)
    field("scanner-status-stats", stats, false)
    field("scanner-status-rules", rulesText(tr, loc, v), false)
    return b.build()
}

// ---- the handler core (no JDA objects, so tests run it against a database) ----

/** What a subcommand answers with. */
internal sealed interface ScannerReply {
    class Text(val text: String) : ScannerReply
    class Embed(val embed: MessageEmbed) : ScannerReply
}

/** The options of one invocation. */
internal interface ScannerOptions {
    fun string(name: String): String?

    /** An integer, or the id of a role or channel option. */
    fun long(name: String): Long?
    fun boolean(name: String): Boolean?
}

internal class ScannerDeps(
    val scanRepo: ScanRepo,
    val statsRepo: ScanStatsRepo,
    val service: ScannerService,
    val tr: Translator,
    val gateway: ScannerCommandGateway,
    val phrases: CustomPhrasesRepo,
)

/** Cache invalidation + audit log after any change. */
internal fun changed(d: ScannerDeps, guild: Long, user: Long, sub: String) {
    d.service.invalidate(guild)
    log.info("scanner settings changed guild={} user={} command=scanner subcommand={}", guild, user, sub)
}

/** The role must belong to [guild] (cache first, then the guild's role list over HTTP). */
private suspend fun requireGuildRole(d: ScannerDeps, guild: Long, role: Long) {
    validateScannerRole(guild, role)
    if (!d.gateway.roleInGuild(guild, role)) {
        log.warn("scanner: refusing role from another guild guild={} role={}", guild, role)
        throw ModException("err-scanner-unknown-role")
    }
}

/** The channel must belong to [guild] (cache first, then HTTP). Anything that cannot be verified is refused. */
private suspend fun requireGuildChannel(d: ScannerDeps, guild: Long, channel: Long) {
    if (d.gateway.channelGuildId(channel) != guild) {
        log.warn("scanner: refusing channel from another guild guild={} channel={}", guild, channel)
        throw ModException("err-scanner-unknown-channel")
    }
}

private fun missing(name: String): Nothing = throw ModException.Discord("missing option `$name`")

/** Saves settings (after the caller changed them) and invalidates the scanner cache. */
private suspend fun save(d: ScannerDeps, guild: Long, user: Long, sub: String, s: ScanSettings) {
    dbIo { d.scanRepo.updateScanSettings(s) }
    changed(d, guild, user, sub)
}

/** Everything `/scanner status` shows, loaded now. */
internal suspend fun loadStatusView(d: ScannerDeps, guild: Long, now: Long): StatusView {
    val (allow, block) = dbIo { d.scanRepo.domains(guild) }
    return StatusView(
        settings = dbIo { d.scanRepo.scanSettings(guild) },
        rules = dbIo { d.scanRepo.channelRules(guild) },
        exemptRoles = dbIo { d.scanRepo.exemptRoles(guild) },
        allow = allow,
        block = block,
        threatEntries = d.service.threatIndexLen,
        adultEntries = d.service.adultIndexLen,
        stats = dbIo { d.statsRepo.scanStats(guild, now) },
    )
}

/** Runs one settings subcommand (everything but `analyze`; the level was checked by the caller). */
internal suspend fun runScannerSub(
    d: ScannerDeps,
    guild: Long,
    user: Long,
    loc: Locale,
    sub: String,
    o: ScannerOptions,
    now: Long = nowUnix(),
): ScannerReply {
    val tr = d.tr
    val text: String = when (sub) {
        "status" -> return ScannerReply.Embed(statusEmbed(tr, loc, loadStatusView(d, guild, now)))
        "enable", "disable" -> {
            val enabled = sub == "enable"
            val s = dbIo { d.scanRepo.scanSettings(guild) }.copy(enabled = enabled)
            save(d, guild, user, sub, s)
            tr.t(loc, if (enabled) "scanner-enabled" else "scanner-disabled")
        }
        "actions" -> {
            val enabled = o.boolean("enabled") ?: missing("enabled")
            val s = dbIo { d.scanRepo.scanSettings(guild) }.copy(actionsEnabled = enabled)
            save(d, guild, user, sub, s)
            tr.t(loc, if (enabled) "scanner-actions-on" else "scanner-actions-off")
        }
        "thresholds" -> {
            var s = dbIo { d.scanRepo.scanSettings(guild) }
            val current = Triple(s.logThreshold, s.deleteThreshold, s.punishThreshold)
            val (l, dl, p) = mergeThresholds(current, o.long("log"), o.long("delete"), o.long("punish"))
            s = s.copy(logThreshold = l, deleteThreshold = dl, punishThreshold = p)
            save(d, guild, user, sub, s)
            tr.t(loc, "scanner-thresholds-set", mapOf("log" to l.toLong(), "delete" to dl.toLong(), "punish" to p.toLong()))
        }
        "punishment" -> {
            val action = choice(o.string("action"), PunishAction::parse, "punishment")
            val secs = o.string("duration")?.let(::timeoutSecsFrom)
            var s = dbIo { d.scanRepo.scanSettings(guild) }.copy(punishAction = action)
            if (secs != null) s = s.copy(timeoutSecs = secs)
            save(d, guild, user, sub, s)
            tr.t(loc, "scanner-punishment-set", mapOf("action" to punishmentText(tr, loc, s)))
        }
        "hacked" -> {
            val action = choice(o.string("action"), HackedAction::parse, "hacked")
            val s = dbIo { d.scanRepo.scanSettings(guild) }.copy(hackedAction = action)
            save(d, guild, user, sub, s)
            tr.t(loc, "scanner-hacked-set", mapOf("action" to tr.t(loc, hackedKey(s.hackedAction))))
        }
        "mod-role" -> {
            val role = o.long("role")
            if (role != null) requireGuildRole(d, guild, role)
            val s = dbIo { d.scanRepo.scanSettings(guild) }.copy(modRoleId = role)
            save(d, guild, user, sub, s)
            if (role != null) tr.t(loc, "scanner-mod-role-set", mapOf("role" to "<@&$role>")) else tr.t(loc, "scanner-mod-role-cleared")
        }
        "invites" -> {
            val allow = o.boolean("allow") ?: missing("allow")
            val s = dbIo { d.scanRepo.scanSettings(guild) }.copy(allowInvites = allow)
            save(d, guild, user, sub, s)
            tr.t(loc, if (allow) "scanner-invites-on" else "scanner-invites-off")
        }
        "channel" -> {
            val channel = o.long("channel") ?: missing("channel")
            val rule = channelRuleOf(o.string("rule") ?: missing("rule"))
            // A stale rule (deleted channel) can always be cleared.
            val staleClear = rule == null && dbIo { d.scanRepo.channelRules(guild) }.any { it.first == channel }
            if (!staleClear) requireGuildChannel(d, guild, channel)
            dbIo { d.scanRepo.setChannelRule(guild, channel, rule) }
            changed(d, guild, user, sub)
            val key = when (rule) {
                ChannelRule.MONITOR -> "scanner-channel-monitor"
                ChannelRule.EXEMPT -> "scanner-channel-exempt"
                null -> "scanner-channel-cleared"
            }
            tr.t(loc, key, mapOf("channel" to "<#$channel>"))
        }
        "nsfw-links" -> {
            val action = choice(o.string("action"), NsfwAction::parse, "nsfw-links")
            val s = dbIo { d.scanRepo.scanSettings(guild) }.copy(nsfwAction = action)
            save(d, guild, user, sub, s)
            var t = tr.t(loc, "scanner-nsfw-set", mapOf("action" to tr.t(loc, nsfwKey(s.nsfwAction))))
            if (!s.actionsEnabled && (s.nsfwAction == NsfwAction.DELETE || s.nsfwAction == NsfwAction.DELETE_TIMEOUT)) {
                t += "\n" + tr.t(loc, "scanner-nsfw-log-only-hint")
            }
            t
        }
        "channel-mode" -> {
            val mode = choice(o.string("mode"), ChannelMode::parse, "channel-mode")
            val s = dbIo { d.scanRepo.scanSettings(guild) }.copy(channelMode = mode)
            save(d, guild, user, sub, s)
            var t = tr.t(loc, "scanner-channel-mode-set", mapOf("mode" to tr.t(loc, modeKey(s.channelMode))))
            if (s.channelMode == ChannelMode.SELECTED) t += "\n" + tr.t(loc, "scanner-channel-mode-selected-hint")
            t
        }
        "exempt-role" -> {
            val role = o.long("role") ?: missing("role")
            val exempt = o.boolean("exempt") ?: missing("exempt")
            // A stale exemption (deleted role) can always be removed.
            val staleRemove = !exempt && role in dbIo { d.scanRepo.exemptRoles(guild) }
            if (!staleRemove) requireGuildRole(d, guild, role)
            dbIo { d.scanRepo.setExemptRole(guild, role, exempt) }
            changed(d, guild, user, sub)
            tr.t(loc, if (exempt) "scanner-exempt-role-added" else "scanner-exempt-role-removed", mapOf("role" to "<@&$role>"))
        }
        "allow" -> {
            val domain = normalizeDomain(o.string("domain") ?: missing("domain"))
            dbIo { d.scanRepo.setDomain(guild, domain, DomainList.ALLOW) }
            changed(d, guild, user, sub)
            tr.t(loc, "scanner-domain-allowed", mapOf("domain" to domain))
        }
        "block" -> {
            val domain = normalizeDomain(o.string("domain") ?: missing("domain"))
            if (isOfficial(domain)) throw ModException("err-scanner-official-domain")
            dbIo { d.scanRepo.setDomain(guild, domain, DomainList.BLOCK) }
            changed(d, guild, user, sub)
            tr.t(loc, "scanner-domain-blocked", mapOf("domain" to domain))
        }
        "unlist" -> {
            val domain = normalizeDomain(o.string("domain") ?: missing("domain"))
            val (allow, block) = dbIo { d.scanRepo.domains(guild) }
            if (domain !in allow && domain !in block) throw ModException("err-scanner-domain-not-listed")
            dbIo { d.scanRepo.setDomain(guild, domain, null) }
            changed(d, guild, user, sub)
            tr.t(loc, "scanner-domain-unlisted", mapOf("domain" to domain))
        }
        "phrase add", "phrase remove", "phrase list" -> return runPhraseSub(d, guild, user, loc, sub, o, now)
        else -> throw ModException.Discord("unknown /scanner subcommand `$sub`")
    }
    return ScannerReply.Text(text)
}

// ---- JDA glue ----

private class JdaOptions(private val e: GenericCommandInteractionEvent) : ScannerOptions {
    override fun string(name: String): String? = e.getOption(name)?.asString

    override fun long(name: String): Long? = e.getOption(name)?.let {
        when (it.type) {
            OptionType.ROLE -> it.asRole.idLong
            OptionType.CHANNEL -> it.asChannel.idLong
            else -> it.asLong
        }
    }

    override fun boolean(name: String): Boolean? = e.getOption(name)?.asBoolean
}

object ScannerCommands : GuildCommand {
    private fun sub(name: String, vararg options: OptionData): SubcommandData {
        return SubcommandData(name, CommandDefs.desc("cmd-scanner-$name-desc")).addOptions(*options)
    }

    private fun opt(type: OptionType, name: String, sub: String, required: Boolean, descKey: String = "cmd-scanner-$sub-opt-$name-desc") =
        OptionData(type, name, CommandDefs.desc(descKey), required)

    private fun OptionData.choices(choices: List<Pair<String, String>>) = apply { choices.forEach { (n, v) -> addChoice(n, v) } }

    private fun threshold(name: String) =
        opt(OptionType.INTEGER, name, "thresholds", false).setRequiredRange(1, 100)

    private fun domain(sub: String) = opt(OptionType.STRING, "domain", sub, true).setMaxLength(300)

    private fun phraseSub(name: String, vararg options: OptionData) =
        SubcommandData(name, CommandDefs.desc("cmd-scanner-phrase-$name-desc")).addOptions(*options)

    private fun phraseOpt(type: OptionType, sub: String, name: String, required: Boolean) =
        OptionData(type, name, CommandDefs.desc("cmd-scanner-phrase-$sub-opt-$name-desc"), required)

    private fun attachment(name: String) =
        opt(OptionType.ATTACHMENT, name, "analyze", false, "cmd-scanner-analyze-opt-attachment-desc")

    override val data: List<CommandData> = listOf(
        Jda.slash("scanner", CommandDefs.desc("cmd-scanner-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                sub("status"),
                sub("enable"),
                sub("disable"),
                sub("actions", opt(OptionType.BOOLEAN, "enabled", "actions", true)),
                sub("thresholds", threshold("log"), threshold("delete"), threshold("punish")),
                sub(
                    "punishment",
                    opt(OptionType.STRING, "action", "punishment", true).choices(PUNISH_CHOICES),
                    opt(OptionType.STRING, "duration", "punishment", false).setMaxLength(32),
                ),
                sub("hacked", opt(OptionType.STRING, "action", "hacked", true).choices(HACKED_CHOICES)),
                sub("mod-role", opt(OptionType.ROLE, "role", "mod-role", false)),
                sub("invites", opt(OptionType.BOOLEAN, "allow", "invites", true)),
                sub(
                    "channel",
                    opt(OptionType.CHANNEL, "channel", "channel", true)
                        .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS, ChannelType.VOICE, ChannelType.STAGE, ChannelType.FORUM),
                    opt(OptionType.STRING, "rule", "channel", true).choices(CHANNEL_RULE_CHOICES),
                ),
                sub("channel-mode", opt(OptionType.STRING, "mode", "channel-mode", true).choices(CHANNEL_MODE_CHOICES)),
                sub(
                    "exempt-role",
                    opt(OptionType.ROLE, "role", "exempt-role", true),
                    opt(OptionType.BOOLEAN, "exempt", "exempt-role", true),
                ),
                sub("allow", domain("allow")),
                sub("block", domain("block")),
                sub("unlist", domain("unlist")),
                sub("nsfw-links", opt(OptionType.STRING, "action", "nsfw-links", true).choices(NSFW_CHOICES)),
                sub(
                    "analyze",
                    opt(OptionType.STRING, "text", "analyze", false).setMaxLength(2000),
                    opt(OptionType.STRING, "message", "analyze", false).setMaxLength(200),
                    attachment("attachment"), attachment("attachment2"), attachment("attachment3"),
                ),
            )
            .addSubcommandGroups(
                SubcommandGroupData("phrase", CommandDefs.desc("cmd-scanner-phrase-desc")).addSubcommands(
                    phraseSub(
                        "add",
                        phraseOpt(OptionType.STRING, "add", "text", true).setMinLength(3).setMaxLength(100),
                        phraseOpt(OptionType.INTEGER, "add", "weight", true).setRequiredRange(1, 5),
                    ),
                    phraseSub(
                        "remove",
                        phraseOpt(OptionType.INTEGER, "remove", "id", false).setMinValue(1),
                        phraseOpt(OptionType.STRING, "remove", "text", false).setMaxLength(100),
                    ),
                    phraseSub("list"),
                ),
            ),
        Jda.message(ANALYZE_MENU_NAME)
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL),
    )

    override fun handles(name: String): Boolean = name == "scanner" || name == ANALYZE_MENU_NAME

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val gateway = JdaScannerGateway(app.jda, e.member)
        val analyzeDeps = AnalyzeDeps(app.scanner, app.scanRepo, gateway, app.tr, app.imageText)
        val now = nowUnix()
        if (e.name == ANALYZE_MENU_NAME) {
            requireLevel(app, cx, MENU_LEVEL)
            val target = (e as? MessageContextInteractionEvent)?.target ?: throw ModException("err-analyze-message-unavailable")
            val req = requestFromMenu(analyzeDeps, cx.guildId, analyzeMessageOf(target), now)
            replyEmbed(e, analyzeReply(analyzeDeps, cx.locale, cx.guildId, e.user.idLong, req, now))
            return
        }
        // A grouped subcommand is addressed as `<group> <sub>` (the display name `/help` uses), e.g. `phrase add`.
        val sub = e.subcommandName?.let { s -> e.subcommandGroup?.let { "$it $s" } ?: s }
        requireLevel(app, cx, scannerRequiredLevel(sub))
        if (sub == "analyze") {
            val attachments = listOf("attachment", "attachment2", "attachment3")
                .mapNotNull { e.getOption(it)?.asAttachment }
                .map { AnalyzeAttachment(it.fileName, it.contentType, it.size.toLong(), it.url) }
            val opts = AnalyzeOptions(e.getOption("text")?.asString, e.getOption("message")?.asString, attachments)
            val req = requestFromOptions(analyzeDeps, cx.guildId, e.channelIdLong, e.idLong, opts, now)
            replyEmbed(e, analyzeReply(analyzeDeps, cx.locale, cx.guildId, e.user.idLong, req, now))
            return
        }
        val deps = ScannerDeps(app.scanRepo, app.scanStats, app.scanner, app.tr, gateway, app.customPhrases)
        when (val reply = runScannerSub(deps, cx.guildId, e.user.idLong, cx.locale, sub ?: throw ModException.Discord("no subcommand"), JdaOptions(e), now)) {
            is ScannerReply.Text -> e.hook.editOriginal(reply.text).setAllowedMentions(emptyList()).submit().await()
            is ScannerReply.Embed -> replyEmbed(e, reply.embed)
        }
    }

    private suspend fun replyEmbed(e: GenericCommandInteractionEvent, embed: MessageEmbed) {
        e.hook.editOriginalEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
    }
}
