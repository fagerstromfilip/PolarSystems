package net.polarsystems.polarbot.commands

import net.polarsystems.polarbot.config.BOT_TUNING
import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.Member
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
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.ModNote
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.PunishmentSummary
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.db.saturatingSub
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevel
import net.polarsystems.polarbot.moderation.checkLevel
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.inlineCode
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.polarbot.scanner.snowflakeUnixSecs
import net.polarsystems.scan.BehaviorConfig
import net.polarsystems.scan.BehaviorSnapshot
import org.slf4j.LoggerFactory

// /lookup user:<member> (Mod+, ephemeral): what PolarBot already knows about a user (Rust commands/lookup.rs).
//
// Built only from data that exists anyway and stores nothing new: punishment history in this guild (180 days,
// `mod_actions`), the newest moderator notes (`mod_notes`, count and latest 3), account age (snowflake), join date and roles (the interaction's resolved member), the scanner's
// in-memory behaviour state (read-only), and a risk band derived on the fly by [assess]. The reply lists the reasons
// behind the band so mods can judge it. Works for users who left (history only). No network, DNS or WHOIS lookups.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.lookup")

/** Most recent history rows shown. */
const val RECENT_ROWS = 5

/** Moderator notes shown by `/lookup` (the newest; `/note list` has the rest). */
const val LOOKUP_NOTES = 3

/** Characters of one note's text in `/lookup`, code span included. */
private const val LOOKUP_NOTE_CHARS = 100
private const val REASON_MAX = 120
private const val FIELD_MAX = 1024
private const val TITLE_MAX = 256
private const val DAY_SECS = 86_400L
private const val COLOUR_LOW = 0x57F287
private const val COLOUR_ELEVATED = 0xFEE75C
private const val COLOUR_HIGH = 0xED4245

/** Punishments in 180 days from which the band is High. */
val HIGH_PUNISHMENTS: Int get() = BOT_TUNING["lookup.high_punishments"].toInt()

/** Accounts younger than this many days are Elevated. */
val NEW_ACCOUNT_DAYS: Long get() = BOT_TUNING["lookup.new_account_days"]

/** A join within this many hours counts as recent... */
val RECENT_JOIN_HOURS: Long get() = BOT_TUNING["lookup.recent_join_hours"]

/** ...when the account is also younger than this many days. */
val YOUNG_ACCOUNT_DAYS: Long get() = BOT_TUNING["lookup.young_account_days"]

/** Ordered Low < Elevated < High (declaration order). */
enum class RiskBand(val key: String, val colour: Int) {
    LOW("lookup-band-low", COLOUR_LOW),
    ELEVATED("lookup-band-elevated", COLOUR_ELEVATED),
    HIGH("lookup-band-high", COLOUR_HIGH),
}

/** What the band is computed from. */
data class RiskInputs(
    /** Rows in the last 180 days. */
    val bans: Int = 0,
    val kicks: Int = 0,
    val timeouts: Int = 0,
    val warnings: Int = 0,
    /** Whole days since the account was created. */
    val accountAgeDays: Long = 0,
    /** Whole hours since joining; `null` when not a member (left, or unknown). */
    val joinedHoursAgo: Long? = null,
    /** The behaviour tracker sees a flood right now. */
    val flooding: Boolean = false,
    /** The behaviour tracker sees a hacked-account burst right now. */
    val burst: Boolean = false,
)

/** One rule that fired, with the band it raises the user to. */
sealed interface RiskReason {
    val band: RiskBand

    /** The two punishment-count rules share one text. */
    sealed interface Punishments : RiskReason {
        val total: Int
    }

    /** Same link message in several channels right now (possible hacked account). */
    data object HackedBurst : RiskReason { override val band get() = RiskBand.HIGH }

    /** Banned at least once in the last 180 days (count). */
    data class Banned(val count: Int) : RiskReason { override val band get() = RiskBand.HIGH }

    /** Bans, kicks, timeouts and warnings in the last 180 days (total). */
    data class ManyPunishments(override val total: Int) : Punishments { override val band get() = RiskBand.HIGH }

    /** Flooding right now. */
    data object Flood : RiskReason { override val band get() = RiskBand.ELEVATED }

    /** 1-2 punishments in the last 180 days (total). */
    data class SomePunishments(override val total: Int) : Punishments { override val band get() = RiskBand.ELEVATED }

    /** Account younger than [NEW_ACCOUNT_DAYS] (age in days). */
    data class NewAccount(val days: Long) : RiskReason { override val band get() = RiskBand.ELEVATED }

    /** Joined less than [RECENT_JOIN_HOURS] ago with an account younger than [YOUNG_ACCOUNT_DAYS] (hours since joining). */
    data class RecentJoinYoungAccount(val hours: Long) : RiskReason { override val band get() = RiskBand.ELEVATED }
}

internal fun RiskReason.text(tr: Translator, loc: Locale): String = when (this) {
    RiskReason.HackedBurst -> tr.t(loc, "lookup-reason-burst")
    is RiskReason.Banned -> tr.t(loc, "lookup-reason-banned", mapOf("count" to count.toLong()))
    is RiskReason.Punishments -> tr.t(loc, "lookup-reason-punishments", mapOf("count" to total.toLong()))
    RiskReason.Flood -> tr.t(loc, "lookup-reason-flood")
    is RiskReason.NewAccount -> tr.t(loc, "lookup-reason-new-account", mapOf("days" to days))
    is RiskReason.RecentJoinYoungAccount ->
        tr.t(loc, "lookup-reason-recent-join", mapOf("hours" to hours, "days" to YOUNG_ACCOUNT_DAYS))
}

/**
 * The risk band and the rules that produced it (strongest first). The rule:
 *
 * - **High** if any of: a hacked-account burst in the tracker right now; a ban in the last 180 days;
 *   [HIGH_PUNISHMENTS] or more punishments (bans, kicks, timeouts, warnings) in the last 180 days.
 * - **Elevated** if any of: flooding right now; 1-2 punishments in the last 180 days; an account younger than
 *   [NEW_ACCOUNT_DAYS] days; joined less than [RECENT_JOIN_HOURS] h ago with an account younger than
 *   [YOUNG_ACCOUNT_DAYS] days.
 * - **Low** otherwise.
 *
 * Unbans and lifted timeouts are not counted. Nothing here is stored.
 */
fun assess(i: RiskInputs): Pair<RiskBand, List<RiskReason>> {
    val total = (i.bans.toLong() + i.kicks + i.timeouts + i.warnings).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val reasons = mutableListOf<RiskReason>()
    if (i.burst) reasons += RiskReason.HackedBurst
    if (i.bans > 0) reasons += RiskReason.Banned(i.bans)
    if (total >= HIGH_PUNISHMENTS) reasons += RiskReason.ManyPunishments(total)
    else if (total > 0) reasons += RiskReason.SomePunishments(total)
    if (i.flooding) reasons += RiskReason.Flood
    val joined = i.joinedHoursAgo
    if (i.accountAgeDays < NEW_ACCOUNT_DAYS) reasons += RiskReason.NewAccount(maxOf(i.accountAgeDays, 0))
    else if (joined != null && joined < RECENT_JOIN_HOURS && i.accountAgeDays < YOUNG_ACCOUNT_DAYS) {
        reasons += RiskReason.RecentJoinYoungAccount(maxOf(joined, 0))
    }
    // Stable sort: High before Elevated, otherwise insertion order (Rust `sort_by_key(Reverse(band))`).
    val sorted = reasons.sortedByDescending { it.band }
    val band = sorted.maxOfOrNull { it.band } ?: RiskBand.LOW
    return band to sorted
}

/** The member part of a lookup (`null` in [LookupData.member] when not a member). */
data class MemberInfo(val joinedAt: Long?, val roleCount: Int, val highestRole: Long?)

data class LookupData(
    val user: Long,
    val accountCreatedAt: Long,
    val member: MemberInfo?,
    val history: PunishmentSummary,
    /** Total moderator notes about the user in this guild, and the newest [LOOKUP_NOTES] of them. */
    val noteCount: Long,
    val notes: List<ModNote>,
    val behavior: BehaviorSnapshot?,
    val band: RiskBand,
    val reasons: List<RiskReason>,
)

/** Reads everything (DB and tracker, both read-only) and assesses the band. */
suspend fun gather(scanner: ScannerService, modLog: ModLogRepo, notesRepo: NotesRepo, guild: Long, user: Long, member: MemberInfo?, now: Long): LookupData {
    val history = dbIo { modLog.punishmentSummary(guild, user, now, RECENT_ROWS) }
    val (noteCount, notes) = dbIo { notesRepo.count(guild, user) to notesRepo.list(guild, user, LOOKUP_NOTES) }
    // A user who left has no live behaviour worth showing (and the tracker forgets them).
    val behavior = if (member != null) scanner.behaviorSnapshot(guild, user, now) else null
    val accountCreatedAt = snowflakeUnixSecs(user)
    val inputs = RiskInputs(
        bans = history.count(ModActionKind.BAN),
        kicks = history.count(ModActionKind.KICK),
        timeouts = history.count(ModActionKind.TIMEOUT),
        warnings = history.count(ModActionKind.WARN),
        // Saturating like Rust: a garbage timestamp must not wrap around into a huge positive age.
        accountAgeDays = now.saturatingSub(accountCreatedAt) / DAY_SECS,
        joinedHoursAgo = member?.joinedAt?.let { now.saturatingSub(it) / 3600 },
        flooding = behavior?.flooding == true,
        burst = behavior?.burst == true,
    )
    val (band, reasons) = assess(inputs)
    return LookupData(user, accountCreatedAt, member, history, noteCount, notes, behavior, band, reasons)
}

/** The member's highest role by `(position, id)` among the cached roles (those not in the cache are not known to JDA). */
internal fun highestRole(member: Member): Long? =
    member.roles.maxWithOrNull(compareBy({ it.positionRaw }, { it.idLong }))?.idLong

private fun kindKey(kind: ModActionKind) = "lookup-kind-${kind.wire}"

private fun historyText(tr: Translator, loc: Locale, h: PunishmentSummary): String {
    if (h.counts.isEmpty()) return tr.t(loc, "lookup-history-none")
    val counts = h.counts.joinToString(" · ") { (kind, n) -> "${tr.t(loc, kindKey(kind))} × $n" }
    return (listOf(counts) + h.recent.map { recentLine(tr, loc, it) }).joinToString("\n")
}

private fun recentLine(tr: Translator, loc: Locale, a: ModAction): String {
    val reason = a.reason?.trim()?.takeIf { it.isNotEmpty() }?.let { truncateChars(it, REASON_MAX) } ?: tr.t(loc, "modlog-no-reason")
    return "<t:${a.createdAt}:d> **${tr.t(loc, kindKey(a.kind))}** · <@${a.moderator}> · $reason"
}

private fun notesText(tr: Translator, loc: Locale, data: LookupData): String {
    if (data.noteCount == 0L) return tr.t(loc, "lookup-notes-none")
    val head = tr.t(loc, "lookup-notes-count", mapOf("count" to data.noteCount))
    val lines = data.notes.map { "`#${it.id}` <t:${it.createdAt}:d> · <@${it.author}>\n${inlineCode(it.text, LOOKUP_NOTE_CHARS)}" }
    return (listOf(head) + lines).joinToString("\n")
}

private fun behaviorText(tr: Translator, loc: Locale, data: LookupData): String {
    if (data.member == null) return tr.t(loc, "lookup-behavior-left")
    val b = data.behavior ?: return tr.t(loc, "lookup-behavior-none")
    val cfg = BehaviorConfig()
    val yesNo = { v: Boolean -> tr.t(loc, if (v) "lookup-yes" else "lookup-no") }
    return tr.t(
        loc,
        "lookup-behavior-value",
        mapOf(
            "messages" to b.recentMessages.toLong(),
            "window" to maxOf(cfg.windowSecs, cfg.floodWindowSecs),
            "recent" to b.floodWindowMessages.toLong(),
            "flood_window" to cfg.floodWindowSecs,
            "flood" to yesNo(b.flooding),
            "channels" to b.burstChannels.toLong(),
            "burst" to yesNo(b.burst),
        ),
    )
}

private fun fieldValue(value: String): String = fitUtf16(truncateChars(value, FIELD_MAX), FIELD_MAX)

fun lookupEmbed(tr: Translator, loc: Locale, name: String, data: LookupData): MessageEmbed {
    val risk = StringBuilder("**${tr.t(loc, data.band.key)}**")
    if (data.reasons.isEmpty()) risk.append('\n').append(tr.t(loc, "lookup-reason-none"))
    for (r in data.reasons) risk.append("\n• ${r.text(tr, loc)} (${tr.t(loc, r.band.key)})")
    val created = data.accountCreatedAt
    val account = tr.t(loc, "lookup-account-value", mapOf("created" to "<t:$created:D> (<t:$created:R>)"))
    val member = when (val m = data.member) {
        null -> tr.t(loc, "lookup-member-left")
        else -> {
            val joined = m.joinedAt?.let { "<t:$it:D> (<t:$it:R>)" } ?: tr.t(loc, "lookup-unknown")
            val highest = m.highestRole?.let { "<@&$it>" } ?: tr.t(loc, "lookup-none")
            tr.t(loc, "lookup-member-value", mapOf("joined" to joined, "roles" to m.roleCount.toLong(), "highest" to highest))
        }
    }
    val title = tr.t(loc, "lookup-title", mapOf("user" to name))
    return EmbedBuilder()
        .setTitle(fitUtf16(truncateChars(title, TITLE_MAX), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(data.band.colour)
        .setDescription("<@${data.user}> · `${data.user}`")
        .addField(tr.t(loc, "lookup-field-risk"), fieldValue(risk.toString()), false)
        .addField(tr.t(loc, "lookup-field-account"), fieldValue(account), true)
        .addField(tr.t(loc, "lookup-field-member"), fieldValue(member), true)
        .addField(tr.t(loc, "lookup-field-behavior"), fieldValue(behaviorText(tr, loc, data)), false)
        .addField(tr.t(loc, "lookup-field-history"), fieldValue(historyText(tr, loc, data.history)), false)
        .addField(tr.t(loc, "lookup-field-notes"), fieldValue(notesText(tr, loc, data)), false)
        .setFooter(tr.t(loc, "lookup-footer"))
        .build()
}

object LookupCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("lookup", CommandDefs.desc("cmd-lookup-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(OptionData(OptionType.USER, "user", CommandDefs.desc("cmd-lookup-opt-user-desc"), true)),
    )

    override fun handles(name: String): Boolean = name == "lookup"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        checkLevel(callerLevel(app, cx).first)
        val mapping = e.getOption("user") ?: throw ModException.Discord("lookup: no user option")
        val user = mapping.asUser
        val member = mapping.asMember?.let {
            MemberInfo(it.timeJoined.toEpochSecond(), it.roles.size, highestRole(it))
        }
        val data = gather(app.scanner, app.modLog, app.notes, cx.guildId, user.idLong, member, nowUnix())
        log.info("lookup run guild={} moderator={} command=lookup", cx.guildId, e.user.idLong)
        e.hook.editOriginalEmbeds(lookupEmbed(app.tr, cx.locale, user.name, data)).setAllowedMentions(emptyList()).submit().await()
    }
}
