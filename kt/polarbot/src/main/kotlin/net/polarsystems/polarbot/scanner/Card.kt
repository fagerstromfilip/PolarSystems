package net.polarsystems.polarbot.scanner

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.moderation.EMBED_FIELD_MAX
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.scan.Reason

/*
 * Modlog card for a flagged message (port of `scanner/card.rs`). The card is the only record of a flag.
 *
 * The card carries everything its buttons need: the button state in the custom id, the guild and channel in the embed URL
 * (a channel link), the message in a jump-link field (while it exists), and the content and domains in code-block fields,
 * read back by [readCard]. User text is escaped (backticks and `@` get a zero-width space) and never pings: only the mod
 * role may be mentioned, and only for punish or hacked.
 *
 * Everything here is JDA-free: [Card] and friends are plain data that `JdaCards.kt` converts.
 */

/** Most reasons shown on a card. */
const val MAX_REASONS = 8

/** Longest shown reason argument (a domain, a phrase, masked link text). */
private const val MAX_REASON_ARG = 100

/** Most domains on a card (and read back from it). */
const val MAX_DOMAINS = 20
private const val ZWSP = '​'

/** Marks a risky domain line in the domains field (domains are ASCII, so it cannot collide). */
private const val RISKY_MARK = "⚠ "
private const val LINK_PREFIX = "https://discord.com/channels/"

private const val RED = 0xE53935
private const val ORANGE = 0xFB8C00
private const val YELLOW = 0xFDD835

/** Everything a card shows (Rust `card::CardInput`). */
data class CardInput(
    val guildId: Long,
    val channelId: Long,
    /** Set while the message still exists (jump link). */
    val messageId: Long?,
    val authorId: Long,
    val score: Int,
    val action: ScanAction,
    val content: String,
    val reasons: List<Reason>,
    val domains: List<String>,
    /** The subset of [domains] with a domain signal of their own; only these are blocked when a moderator confirms the card as scam. */
    val riskyDomains: List<String>,
    /** Further flagged messages of the same author merged into this card (deleted too). Rust `u32`. */
    val extraMessages: Long = 0,
    /** Pinged only for punish or hacked. */
    val pingRoles: List<Long>,
    /** Failure text shown on the card when the action failed. */
    val actionError: String?,
    /** A timeout or ban is in place: the card gets an Undo button. */
    val undoable: Boolean,
)

/** Builds and posts one card to the guild's log channel. Throws when Discord refuses the post; the queue then backs off. */
fun interface CardSink {
    suspend fun post(channelId: Long, locale: Locale, input: CardInput)
}

/** [CardSink] that renders with [buildCard] and posts through the gateway ([gateway] is read per post: JDA exists only once connected). */
class GatewayCardSink(private val gateway: () -> ScanGateway, private val tr: Translator) : CardSink {
    override suspend fun post(channelId: Long, locale: Locale, input: CardInput) {
        gateway().postCard(channelId, buildCard(tr, locale, input))
    }
}

enum class ButtonStyle { PRIMARY, SECONDARY, SUCCESS, DANGER }

data class ComponentButton(val customId: String?, val label: String, val style: ButtonStyle, val disabled: Boolean = false)

/** An action row of buttons (the only component kind the scanner uses). */
data class ComponentRow(val buttons: List<ComponentButton>)

data class EmbedFieldData(val name: String, val value: String, val inline: Boolean = false)

/** The parts of an embed a card uses. */
data class CardEmbed(
    val title: String? = null,
    val url: String? = null,
    val color: Int? = null,
    val fields: List<EmbedFieldData> = emptyList(),
)

/** A rendered card: the message content (mod-role ping or null), embed, buttons and the only role it may mention. */
data class Card(
    val content: String?,
    val embed: CardEmbed,
    val rows: List<ComponentRow>,
    /** Allowed mentions: nothing but these roles (the mod role, only for punish/hacked). */
    val mentionRoles: List<Long>,
)

/** What [readCard] gets back from a card embed. */
data class CardData(
    val guildId: Long,
    val channelId: Long,
    val messageId: Long?,
    /** The (possibly truncated) message text, unescaped. */
    val content: String,
    val domains: List<String>,
    /** The domains marked risky on the card. */
    val riskyDomains: List<String>,
)

private fun colour(action: ScanAction): Int = when (action) {
    ScanAction.LOG -> YELLOW
    ScanAction.DELETE -> ORANGE
    else -> RED
}

internal fun actionKey(action: ScanAction, undoable: Boolean): String = when (action) {
    ScanAction.LOG -> "scan-card-action-log"
    ScanAction.DELETE -> "scan-card-action-del"
    ScanAction.TIMEOUT -> "scan-card-action-to"
    ScanAction.KICK -> "scan-card-action-kick"
    ScanAction.BAN -> "scan-card-action-ban"
    ScanAction.HACKED -> if (undoable) "scan-card-action-hack-timeout" else "scan-card-action-hack"
}

/** Breaks every backtick run and every mention: a zero-width space after each `` ` `` and `@`. */
fun escapeUserText(s: String): String {
    val out = StringBuilder(s.length + 8)
    for (c in s) {
        out.append(c)
        if (c == '`' || c == '@') out.append(ZWSP)
    }
    return out.toString()
}

/** Reverses [escapeUserText]. */
fun unescapeUserText(s: String): String {
    val out = StringBuilder(s.length)
    var prev: Char? = null
    for (c in s) {
        if (c == ZWSP && (prev == '`' || prev == '@')) {
            prev = null
            continue
        }
        out.append(c)
        prev = c
    }
    return out.toString()
}

/** Rust counts `char`s, JDA counts UTF-16 units: a value must satisfy both. */
private fun fit(s: String, max: Int): String = fitUtf16(truncateChars(s, max), max)

private const val FENCES = 8 // "```\n" + "\n```"

/** A code block holding [text] (escaped), at most [EMBED_FIELD_MAX] chars in all. */
fun codeBlock(text: String): String = "```\n${fit(escapeUserText(text), EMBED_FIELD_MAX - FENCES)}\n```"

/** The body of a [codeBlock], unescaped; `null` if [value] is not one. */
private fun codeBlockBody(value: String): String? {
    if (!value.startsWith("```\n")) return null
    val rest = value.removePrefix("```\n")
    if (!rest.endsWith("\n```")) return null
    return unescapeUserText(rest.removeSuffix("\n```"))
}

fun channelLink(guild: Long, channel: Long): String = "$LINK_PREFIX${uns(guild)}/${uns(channel)}"

fun jumpLink(guild: Long, channel: Long, message: Long): String = "$LINK_PREFIX${uns(guild)}/${uns(channel)}/${uns(message)}"

/** Ids are Rust `u64`: printed and parsed unsigned (a Discord snowflake never reaches 2^63, so this is the plain decimal). */
internal fun uns(id: Long): String = java.lang.Long.toUnsignedString(id)

/** Guild, channel and (for a jump link) message of a Discord link. */
data class LinkIds(val guild: Long, val channel: Long, val message: Long?)

/** Strict parse of a [channelLink] or [jumpLink]: canonical decimal non-zero ids only. */
fun parseLink(s: String): LinkIds? {
    if (!s.startsWith(LINK_PREFIX)) return null
    val parts = s.removePrefix(LINK_PREFIX).split('/')
    return when (parts.size) {
        2 -> LinkIds(parseId(parts[0]) ?: return null, parseId(parts[1]) ?: return null, null)
        3 -> LinkIds(parseId(parts[0]) ?: return null, parseId(parts[1]) ?: return null, parseId(parts[2]) ?: return null)
        else -> null
    }
}

/** A reason argument, shown as inline code (no markdown, no mentions, one line). */
private fun reasonArg(v: String): String {
    val clean = StringBuilder()
    v.codePoints().forEach { cp ->
        when {
            cp == '`'.code -> clean.append('\'')
            Character.getType(cp) == Character.CONTROL.toInt() -> clean.append(' ')
            else -> clean.appendCodePoint(cp)
        }
    }
    return "`${fit(rustTrim(clean.toString()), MAX_REASON_ARG)}`"
}

private fun reasonsValue(tr: Translator, locale: Locale, reasons: List<Reason>): String {
    val out = StringBuilder()
    for (reason in reasons.take(MAX_REASONS)) {
        val args = reason.args.associate { (k, v) -> k to reasonArg(v) }
        val line = fit("• ${tr.t(locale, reason.key, args)}", EMBED_FIELD_MAX / MAX_REASONS - 1)
        if (out.isNotEmpty()) out.append('\n')
        out.append(line)
    }
    return if (out.isEmpty()) tr.t(locale, "scan-card-no-reasons") else out.toString()
}

/** Whole domain lines in a code block, as many as fit: risky domains first (marked with [RISKY_MARK]), then the others. */
private fun domainsValue(domains: List<String>, risky: List<String>): String {
    val lines = risky.filter { it in domains }.map { RISKY_MARK + escapeUserText(it) } +
        domains.filter { it !in risky }.map { escapeUserText(it) }
    val body = StringBuilder()
    for (line in lines.take(MAX_DOMAINS)) {
        if (body.length + line.length + 1 > EMBED_FIELD_MAX - FENCES) break
        if (body.isNotEmpty()) body.append('\n')
        body.append(line)
    }
    return "```\n$body\n```"
}

private fun buttons(tr: Translator, locale: Locale, input: CardInput): List<ComponentRow> {
    val row = ArrayList<ComponentButton>(3)
    fun add(verb: ButtonVerb, key: String, style: ButtonStyle) {
        val id = CardButton(verb, input.authorId, input.action, input.score).toCustomId()
        row.add(button(id, tr.t(locale, key), style))
    }
    add(ButtonVerb.YES, "scan-card-btn-yes", ButtonStyle.DANGER)
    add(ButtonVerb.NO, "scan-card-btn-no", ButtonStyle.SUCCESS)
    if (input.undoable) add(ButtonVerb.UNDO, "scan-card-btn-undo", ButtonStyle.SECONDARY)
    return listOf(ComponentRow(row))
}

fun button(customId: String, label: String, style: ButtonStyle) = ComponentButton(customId, label, style)

fun buildCard(tr: Translator, locale: Locale, input: CardInput): Card {
    fun t(key: String) = tr.t(locale, key)
    val action = StringBuilder(tr.t(locale, actionKey(input.action, input.undoable)))
    if (input.extraMessages > 0) {
        action.append('\n').append(tr.t(locale, "scan-card-more-messages", mapOf("count" to input.extraMessages)))
    }
    input.actionError?.let { action.append('\n').append(tr.t(locale, "scan-card-action-failed", mapOf("error" to it))) }
    val fields = ArrayList<EmbedFieldData>()
    fields += EmbedFieldData(t("scan-card-field-action"), fit(action.toString(), EMBED_FIELD_MAX), true)
    fields += EmbedFieldData(t("scan-card-field-author"), "<@${uns(input.authorId)}> (`${uns(input.authorId)}`)", true)
    fields += EmbedFieldData(t("scan-card-field-channel"), "<#${uns(input.channelId)}>", true)
    input.messageId?.let { fields += EmbedFieldData(t("scan-card-field-message"), jumpLink(input.guildId, input.channelId, it)) }
    fields += EmbedFieldData(t("scan-card-field-content"), codeBlock(input.content))
    fields += EmbedFieldData(t("scan-card-field-reasons"), reasonsValue(tr, locale, input.reasons))
    if (input.domains.isNotEmpty()) fields += EmbedFieldData(t("scan-card-field-domains"), domainsValue(input.domains, input.riskyDomains))

    val ping = input.pingRoles.takeIf { input.action.isPunishment }.orEmpty()
    return Card(
        content = ping.takeIf { it.isNotEmpty() }?.joinToString(" ") { "<@&${uns(it)}>" },
        embed = CardEmbed(
            title = tr.t(locale, "scan-card-title", mapOf("score" to input.score)),
            url = channelLink(input.guildId, input.channelId),
            color = colour(input.action),
            fields = fields,
        ),
        rows = buttons(tr, locale, input),
        mentionRoles = ping,
    )
}

internal fun cardField(tr: Translator, locale: Locale, embed: CardEmbed, key: String): String? {
    val name = tr.t(locale, key)
    return embed.fields.firstOrNull { it.name == name }?.value
}

/** Reads a card back. `null` if the embed is not a scanner card (no channel link). */
fun readCard(tr: Translator, locale: Locale, embed: CardEmbed): CardData? {
    val link = parseLink(embed.url ?: return null) ?: return null
    if (link.message != null) return null
    val messageId = cardField(tr, locale, embed, "scan-card-field-message")
        ?.let { parseLink(it) }
        ?.takeIf { it.guild == link.guild && it.channel == link.channel }
        ?.message
    val content = cardField(tr, locale, embed, "scan-card-field-content")?.let { codeBlockBody(it) } ?: ""
    val domains = ArrayList<String>()
    val risky = ArrayList<String>()
    cardField(tr, locale, embed, "scan-card-field-domains")?.let { codeBlockBody(it) }?.let { body ->
        for (raw in body.split('\n')) {
            val line = rustTrim(raw)
            if (line.isEmpty()) continue
            if (domains.size >= MAX_DOMAINS) break
            if (line.startsWith(RISKY_MARK)) {
                val d = rustTrim(line.removePrefix(RISKY_MARK))
                risky.add(d)
                domains.add(d)
            } else {
                domains.add(line)
            }
        }
    }
    return CardData(link.guild, link.channel, messageId, content, domains, risky)
}

/** Every button disabled. */
fun disableButtons(rows: List<ComponentRow>): List<ComponentRow> =
    rows.map { r -> ComponentRow(r.buttons.map { it.copy(disabled = true) }) }

/** A card (or follow-up) is handled once no enabled `scan:` button is left on it. */
fun isHandled(rows: List<ComponentRow>): Boolean =
    rows.none { r -> r.buttons.any { !it.disabled && it.customId?.startsWith(CUSTOM_ID_PREFIX) == true } }

/** The card after a button press: all buttons disabled and a "Handled by <@mod>: …" field. */
fun markHandled(
    tr: Translator,
    locale: Locale,
    embed: CardEmbed,
    rows: List<ComponentRow>,
    moderator: Long,
    outcome: String,
): Pair<CardEmbed, List<ComponentRow>> {
    val text = tr.t(locale, "scan-card-handled", mapOf("moderator" to "<@${uns(moderator)}>", "outcome" to outcome))
    // Discord allows 25 fields; a card has at most 8.
    val fields = if (embed.fields.size < 25) {
        embed.fields + EmbedFieldData(tr.t(locale, "scan-card-field-handled"), fit(text, EMBED_FIELD_MAX))
    } else {
        embed.fields
    }
    return embed.copy(fields = fields) to disableButtons(rows)
}
