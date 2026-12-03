package net.polarsystems.polarbot.commands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.MyNotes
import net.polarsystems.polarbot.db.NOTE_RETENTION_SECS
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.MY_DATA_LIMIT
import net.polarsystems.polarbot.db.PUNISHMENT_RETENTION_SECS
import net.polarsystems.polarbot.db.PrivacyRepo
import net.polarsystems.polarbot.db.PunishmentRecord
import net.polarsystems.polarbot.db.TICKET_RETENTION_SECS
import net.polarsystems.polarbot.db.TicketRecord
import net.polarsystems.polarbot.db.TicketStatus
import net.polarsystems.polarbot.db.TicketsRepo
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.inlineCode
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars

// /privacy info|my-data (Rust commands/privacy.rs). Works in guilds and in DMs with the bot (Rust DM_COMMANDS).

/** Public privacy policy (Rust `privacy::PRIVACY_URL`; `/about` links the docs page, a different constant). */
const val PRIVACY_POLICY_URL = "https://polarsystems.net/privacy"

/** Punishment history retention in days, as shown to users. */
const val RETENTION_DAYS: Long = PUNISHMENT_RETENTION_SECS / (24 * 60 * 60)

private const val REASON_MAX = 100
private const val NOTE_TEXT_MAX = 300
private const val NOTES_BUDGET = 3900

/** Description size of each of the two `/privacy my-data` embeds when both are sent (titles and footers add under 500 each). */
private const val SHARED_DESCRIPTION_MAX = 2500
/** The same when all three embeds are sent. */
private const val THREE_DESCRIPTION_MAX = 1400
private const val GUILD_NAME_MAX = 100
private const val BLURPLE = 0x5865F2

/** The translated `/privacy info` text. */
fun privacyInfoBody(tr: Translator, loc: Locale): String = tr.t(
    loc, "privacy-info-body",
    mapOf("days" to RETENTION_DAYS, "policy" to PRIVACY_POLICY_URL, "source" to SOURCE_URL, "contact" to CONTACT_EMAIL),
)

internal fun privacyKindKey(kind: ModActionKind): String = when (kind) {
    ModActionKind.BAN -> "privacy-kind-ban"
    ModActionKind.UNBAN -> "privacy-kind-unban"
    ModActionKind.KICK -> "privacy-kind-kick"
    ModActionKind.TIMEOUT -> "privacy-kind-timeout"
    ModActionKind.UNTIMEOUT -> "privacy-kind-untimeout"
    ModActionKind.WARN -> "privacy-kind-warn"
}

/**
 * `/privacy my-data` embed for [records] (newest first; [total] rows are stored in all). [guildName] resolves
 * cached guild names; unknown guilds are shown by id.
 */
fun myDataEmbed(
    tr: Translator,
    loc: Locale,
    total: Long,
    records: List<PunishmentRecord>,
    descriptionMax: Int = MessageEmbed.DESCRIPTION_MAX_LENGTH,
    guildName: (Long) -> String?,
): MessageEmbed {
    val count = total.toString()
    val title = tr.t(loc, "privacy-my-data-title", mapOf("count" to count))
    val lines = records.map { r ->
        val guild = guildName(r.guild)?.let { truncateChars(it, GUILD_NAME_MAX) }
            ?: tr.t(loc, "privacy-my-data-unknown-guild", mapOf("id" to r.guild.toString()))
        val reason = r.reason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }?.let { truncateChars(it, REASON_MAX) }
            ?: tr.t(loc, "privacy-my-data-no-reason")
        "<t:${r.createdAt}:d> **${tr.t(loc, privacyKindKey(r.kind))}** · $guild\n$reason"
    }
    val footer = StringBuilder()
    if (total > records.size) {
        footer.append(tr.t(loc, "privacy-my-data-more", mapOf("shown" to records.size.toString(), "count" to count))).append('\n')
    }
    footer.append(tr.t(loc, "privacy-my-data-footer", mapOf("days" to RETENTION_DAYS)))
    val description = truncateChars(lines.joinToString("\n\n"), descriptionMax)
    return EmbedBuilder()
        .setTitle(fitUtf16(truncateChars(title, MessageEmbed.TITLE_MAX_LENGTH), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(BLURPLE)
        .setDescription(fitUtf16(description, descriptionMax))
        .setFooter(fitUtf16(truncateChars(footer.toString(), MessageEmbed.TEXT_MAX_LENGTH), MessageEmbed.TEXT_MAX_LENGTH))
        .build()
}

/**
 * The notes moderators wrote about the caller (`mod_notes`, newest first; [MyNotes.aboutTotal] rows are stored in all),
 * like the punishment embed: server, date and text, not the moderator. A line in the footer says how many notes the
 * caller wrote themselves when they are a moderator.
 */
fun myNotesEmbed(tr: Translator, loc: Locale, notes: MyNotes, descriptionMax: Int = NOTES_BUDGET, guildName: (Long) -> String?): MessageEmbed {
    val count = notes.aboutTotal.toString()
    val title = tr.t(loc, "privacy-my-notes-title", mapOf("count" to count))
    // Newest first until the description is full, so the "latest N of M" line is true.
    val lines = ArrayList<String>()
    var used = 0
    for (n in notes.about) {
        val guild = guildName(n.guild)?.let { truncateChars(it, GUILD_NAME_MAX) }
            ?: tr.t(loc, "privacy-my-data-unknown-guild", mapOf("id" to n.guild.toString()))
        val line = "<t:${n.createdAt}:d> · $guild\n${inlineCode(n.text, NOTE_TEXT_MAX)}"
        if (lines.isNotEmpty() && used + line.length + 2 > descriptionMax) break
        lines += line
        used += line.length + 2
    }
    val footer = StringBuilder()
    if (notes.aboutTotal > lines.size) {
        footer.append(tr.t(loc, "privacy-my-data-more", mapOf("shown" to lines.size.toString(), "count" to count))).append('\n')
    }
    footer.append(tr.t(loc, "privacy-my-notes-footer", mapOf("days" to NOTE_RETENTION_SECS / (24 * 60 * 60))))
    if (notes.authoredTotal > 0) {
        footer.append('\n').append(tr.t(loc, "privacy-my-notes-authored", mapOf("count" to notes.authoredTotal)))
    }
    val description = truncateChars(lines.joinToString("\n\n"), MessageEmbed.DESCRIPTION_MAX_LENGTH)
    return EmbedBuilder()
        .setTitle(fitUtf16(truncateChars(title, MessageEmbed.TITLE_MAX_LENGTH), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(BLURPLE)
        .setDescription(fitUtf16(description.ifEmpty { "-" }, descriptionMax))
        .setFooter(fitUtf16(truncateChars(footer.toString(), MessageEmbed.TEXT_MAX_LENGTH), MessageEmbed.TEXT_MAX_LENGTH))
        .build()
}

/**
 * The tickets the caller opened (`tickets`, newest first; [total] rows are stored in all): date, server and status, plus the close date
 * and reason. Never message content (none is stored).
 */
fun myTicketsEmbed(tr: Translator, loc: Locale, total: Long, records: List<TicketRecord>, descriptionMax: Int, guildName: (Long) -> String?): MessageEmbed {
    val count = total.toString()
    val title = tr.t(loc, "privacy-my-tickets-title", mapOf("count" to count))
    val lines = ArrayList<String>()
    var used = 0
    for (r in records) {
        val guild = guildName(r.guild)?.let { truncateChars(it, GUILD_NAME_MAX) }
            ?: tr.t(loc, "privacy-my-data-unknown-guild", mapOf("id" to r.guild.toString()))
        val head = if (r.status == TicketStatus.OPEN || r.closedAt == null) {
            tr.t(loc, "privacy-my-tickets-open", mapOf("opened" to "<t:${r.openedAt}:d>", "guild" to guild))
        } else {
            tr.t(loc, "privacy-my-tickets-closed", mapOf("opened" to "<t:${r.openedAt}:d>", "guild" to guild, "closed" to "<t:${r.closedAt}:d>"))
        }
        val reason = r.closeReason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }
            ?.let { "\n" + tr.t(loc, "privacy-my-tickets-reason", mapOf("reason" to truncateChars(it, REASON_MAX))) } ?: ""
        val line = head + reason
        // Newest first until the description is full, so the "latest N of M" line is true.
        if (lines.isNotEmpty() && used + line.length + 2 > descriptionMax) break
        lines += line
        used += line.length + 2
    }
    val footer = StringBuilder()
    if (total > lines.size) {
        footer.append(tr.t(loc, "privacy-my-data-more", mapOf("shown" to lines.size.toString(), "count" to count))).append('\n')
    }
    footer.append(tr.t(loc, "privacy-my-tickets-footer", mapOf("days" to TICKET_RETENTION_SECS / (24 * 60 * 60))))
    return EmbedBuilder()
        .setTitle(fitUtf16(truncateChars(title, MessageEmbed.TITLE_MAX_LENGTH), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(BLURPLE)
        .setDescription(fitUtf16(lines.joinToString("\n\n").ifEmpty { "-" }, descriptionMax))
        .setFooter(fitUtf16(truncateChars(footer.toString(), MessageEmbed.TEXT_MAX_LENGTH), MessageEmbed.TEXT_MAX_LENGTH))
        .build()
}

/** What `/privacy my-data` answers: the empty text, or one embed each for the punishment history, the notes and the tickets (each only when there is something). */
sealed interface PrivacyReply {
    data class Text(val text: String) : PrivacyReply
    data class Embeds(val embeds: List<MessageEmbed>) : PrivacyReply
}

/**
 * Only ever [user]'s own rows (`PrivacyRepo.myPunishments`, `NotesRepo.myNotes`, `TicketsRepo.myTickets`), across every server. A database failure
 * is `err-internal`. Notes written by the caller (not about them) are only counted, like moderator ids in `mod_actions`.
 */
suspend fun myDataReply(
    repo: PrivacyRepo,
    notesRepo: NotesRepo,
    ticketsRepo: TicketsRepo,
    tr: Translator,
    loc: Locale,
    user: Long,
    guildName: (Long) -> String?,
): PrivacyReply {
    val (punishments, notes, tickets) = try {
        withContext(Dispatchers.IO) { Triple(repo.myPunishments(user, MY_DATA_LIMIT), notesRepo.myNotes(user, MY_DATA_LIMIT), ticketsRepo.myTickets(user, MY_DATA_LIMIT)) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModException.Db(e)
    }
    val (total, records) = punishments
    val (ticketTotal, ticketRecords) = tickets
    // One message holds at most 6000 characters of embeds in all: when several are sent they share the budget.
    val sections = listOf(records.isNotEmpty(), notes.aboutTotal > 0, ticketRecords.isNotEmpty()).count { it }
    val share = when (sections) {
        3 -> THREE_DESCRIPTION_MAX
        2 -> SHARED_DESCRIPTION_MAX
        else -> null
    }
    val embeds = listOfNotNull(
        if (records.isEmpty()) null else myDataEmbed(tr, loc, total, records, share ?: MessageEmbed.DESCRIPTION_MAX_LENGTH, guildName),
        if (notes.aboutTotal == 0L) null else myNotesEmbed(tr, loc, notes, share ?: NOTES_BUDGET, guildName),
        if (ticketRecords.isEmpty()) null else myTicketsEmbed(tr, loc, ticketTotal, ticketRecords, share ?: NOTES_BUDGET, guildName),
    )
    return if (embeds.isEmpty()) PrivacyReply.Text(tr.t(loc, "privacy-my-data-empty")) else PrivacyReply.Embeds(embeds)
}

object PrivacyCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("privacy", CommandDefs.desc("cmd-privacy-desc"))
            .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                SubcommandData("info", CommandDefs.desc("cmd-privacy-info-desc")),
                SubcommandData("my-data", CommandDefs.desc("cmd-privacy-my-data-desc")),
            ),
    )

    override fun handles(name: String): Boolean = name == "privacy"

    override suspend fun handle(app: App, cx: GuildCx) = run(app, cx.event, cx.locale)

    override suspend fun handleDm(app: App, cx: DmCx) = run(app, cx.event, cx.locale)

    /** Shared by the guild and DM paths; both edit the ephemeral deferred reply. */
    private suspend fun run(app: App, e: GenericCommandInteractionEvent, locale: Locale) {
        when (e.subcommandName) {
            "info" -> e.hook.editOriginal(privacyInfoBody(app.tr, locale)).setAllowedMentions(emptyList()).submit().await()
            "my-data" -> {
                when (val reply = myDataReply(app.privacy, app.notes, app.tickets, app.tr, locale, e.user.idLong) { app.jda.getGuildById(it)?.name }) {
                    is PrivacyReply.Text -> e.hook.editOriginal(reply.text).setAllowedMentions(emptyList()).submit().await()
                    is PrivacyReply.Embeds -> e.hook.editOriginalEmbeds(reply.embeds).setAllowedMentions(emptyList()).submit().await()
                }
            }
            else -> throw ModException.Discord("unknown /privacy subcommand ${e.subcommandName}")
        }
    }
}
