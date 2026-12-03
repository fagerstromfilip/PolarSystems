package net.polarsystems.polarbot.logging

import net.dv8tion.jda.api.entities.EmbedType
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.moderation.EMBED_FIELD_MAX
import net.polarsystems.polarbot.moderation.formatDuration
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars
import java.time.Duration

/*
 * `LogEvent` to embed (Rust `logging/format.rs`). Pure; truncates to Discord limits, user text in code blocks, never
 * pings anyone.
 *
 * User-provided text (content, names, reasons, codes, ...) only ever appears inside a code block or inline code, with
 * backticks replaced by U+02CB so it cannot close the block. Ids are rendered as mentions, which never ping inside an
 * embed. Every embed stays below [EVENT_EMBED_MAX] characters, so [pack] can always fit at least two per message.
 *
 * Rust counts Unicode scalar values, JDA's [EmbedBuilder] validates UTF-16 units and throws when over (a 1024-code-point
 * block of emoji is 2048 units). The goldens are Rust's code point cuts, so the embed is built with JDA's public,
 * unchecked constructors instead of the builder: [toEmbed] never throws and equals Rust for every input. What Discord
 * itself counts for astral text is not known here; the sender (not this file) deals with a rejected post.
 */

/** Discord: embed title. */
internal const val TITLE_MAX = 256

/** Discord: embed field name. */
internal const val FIELD_NAME_MAX = 256

/** Discord: fields per embed. */
internal const val FIELDS_MAX = 25

/** Discord: total characters of all embeds in one message. */
const val MESSAGE_EMBEDS_TOTAL_MAX = 6000

/** Discord: embeds per message. */
const val MESSAGE_EMBEDS_MAX = 10

/** Upper bound for one event's embed (checked by tests), so a message holds at least two. */
const val EVENT_EMBED_MAX = 3000

/** User text in the description (message content). */
private const val TEXT_MAX = 1500

/** Short user text in inline code (names, codes, statuses). */
internal const val INLINE_MAX = 100

/** Markdown around a code block: "```\n" + "\n```". */
private const val BLOCK_OVERHEAD = 8

/** Byte length of ", ..." (Rust `MORE.len()`, bytes not chars; kept for parity of where the list is cut). */
private const val MORE_BYTES = 5

/** One colour per level (1..=10). */
private val COLOURS = intArrayOf(
    0xE53935, 0xFB8C00, 0xFDD835, 0x8E24AA, 0x43A047, 0x1E88E5, 0x00897B, 0x546E7A, 0x90A4AE, 0xB0BEC5,
)

internal fun colourOfLevel(level: Int): Int = COLOURS[level.coerceIn(1, 10) - 1]

fun toEmbed(event: LogEvent): MessageEmbed {
    // A full message is several embeds; this is the first.
    if (event is LogEvent.FullMessage || (event is LogEvent.Own && event.inner is LogEvent.FullMessage)) return toEmbeds(event).first()
    val level = minLevel(event)
    val d = Draft()
    build(event, d)
    return d.finish(colourOfLevel(level), level)
}

/**
 * The embeds of [event]: one, except a [LogEvent.FullMessage] (its text is split over up to [FULL_MESSAGE_TEXT_EMBEDS]
 * embeds plus one for attachments and the like, so at most [FULL_MESSAGE_MAX_EMBEDS] per event whatever the text length;
 * what does not fit is cut with a "truncated" note). [LogEvent.Own] of a full message too.
 */
fun toEmbeds(event: LogEvent): List<MessageEmbed> = when {
    event is LogEvent.FullMessage -> fullMessageEmbeds(event, own = false)
    event is LogEvent.Own && event.inner is LogEvent.FullMessage -> fullMessageEmbeds(event.inner, own = true)
    else -> listOf(toEmbed(event))
}

/**
 * How many embeds [toEmbeds] makes of [event] (without formatting it; the text length is counted before defanging, so
 * this is an estimate that can differ by one for a text at a chunk border).
 */
internal fun embedCount(event: LogEvent): Int {
    val m = when {
        event is LogEvent.FullMessage -> event
        event is LogEvent.Own && event.inner is LogEvent.FullMessage -> event.inner
        else -> return 1
    }
    val per = FULL_MESSAGE_CHUNK - BLOCK_OVERHEAD
    val chars = m.content.codePointCount(0, m.content.length)
    val textEmbeds = ((minOf(chars, per * FULL_MESSAGE_TEXT_EMBEDS) + per - 1) / per).coerceAtLeast(1)
    return textEmbeds + if (m.extras.isEmpty) 0 else 1
}

/** Text of a full message per embed (code points, fences included). */
internal const val FULL_MESSAGE_CHUNK = 1500

/** Embeds that carry the text of a full message. */
internal const val FULL_MESSAGE_TEXT_EMBEDS = 3

/** Most embeds one event becomes: the text embeds plus one with attachments, embeds, stickers and poll. */
const val FULL_MESSAGE_MAX_EMBEDS = FULL_MESSAGE_TEXT_EMBEDS + 1

private fun fullMessageEmbeds(m: LogEvent.FullMessage, own: Boolean): List<MessageEmbed> {
    val level = minLevel(m)
    val colour = colourOfLevel(level)
    val chars = defang(m.content).codePoints().toArray()
    val per = FULL_MESSAGE_CHUNK - BLOCK_OVERHEAD
    val shown = minOf(chars.size, per * FULL_MESSAGE_TEXT_EMBEDS)
    val truncated = chars.size > shown
    val chunks = (0 until maxOf(1, (shown + per - 1) / per)).map { i ->
        String(chars, i * per, minOf(per, shown - i * per).coerceAtLeast(0))
    }
    val out = ArrayList<MessageEmbed>(FULL_MESSAGE_MAX_EMBEDS)
    chunks.forEachIndexed { i, text ->
        val d = Draft()
        if (i == 0) {
            d.title(if (m.edited) "log-title-message-edit" else "log-title-message")
            d.user("log-field-author", m.authorId)
            d.channel(m.channelId)
            d.message(m.messageId)
            if (m.edited) d.field("log-field-before", m.before?.let { codeBlock(it, EMBED_FIELD_MAX) } ?: logT("log-not-cached"), false)
            if (own) d.field("log-field-actor", logT("log-actor-own"), true)
        } else {
            d.title("log-title-message-part", mapOf("part" to (i + 1)))
        }
        var description = codeBlock(text, FULL_MESSAGE_CHUNK)
        if (truncated && i == chunks.lastIndex) description += "\n" + logT("log-truncated")
        d.description = description
        out += d.finish(colour, level)
    }
    val x = m.extras
    if (!x.isEmpty) {
        val d = Draft()
        d.title("log-title-message-details")
        if (x.attachments.isNotEmpty()) d.field("log-field-attachments", attachmentLines(x.attachments), false)
        if (x.embedTitles.isNotEmpty()) d.field("log-field-embeds", embedsSummary(x.embedTitles), false)
        if (x.stickers.isNotEmpty()) d.field("log-field-stickers", joinLimited(x.stickers.map(::inlineCode), 500), false)
        x.pollQuestion?.let {
            d.field("log-field-poll", codeBlock((listOf(it) + x.pollOptions.map { o -> "- $o" }).joinToString("\n"), 800), false)
        }
        out += d.finish(colour, level)
    }
    return out
}

/** `name` (size) then the URL as inline code on its own line (plain text in a code span: Discord does not unfurl it). */
private fun attachmentLines(list: List<AttachmentInfo>): String {
    val out = StringBuilder()
    var n = 0
    for (a in list) {
        val line = "${inlineCode(a.name)} (${humanSize(a.size)})\n`${truncateChars(defang(a.url).replace('\n', ' '), 300)}`"
        if (out.length + line.length + 40 > EMBED_FIELD_MAX) break
        if (out.isNotEmpty()) out.append('\n')
        out.append(line)
        n++
    }
    if (n < list.size) out.append("\n").append(logT("log-and-more", mapOf("n" to (list.size - n))))
    return out.toString()
}

private fun embedsSummary(titles: List<String?>): String {
    val named = titles.filterNotNull().filter { it.isNotBlank() }.map(::inlineCode)
    val head = logT("log-embeds-count", mapOf("n" to titles.size))
    return if (named.isEmpty()) head else head + ": " + joinLimited(named, 700)
}

internal fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}

private fun cps(s: String): Int = s.codePointCount(0, s.length)

/** Characters Discord counts towards [MESSAGE_EMBEDS_TOTAL_MAX] (Rust counts scalar values, so do we). */
fun embedChars(e: MessageEmbed): Int =
    (e.title?.let(::cps) ?: 0) +
        (e.description?.let(::cps) ?: 0) +
        e.fields.sumOf { cps(it.name.orEmpty()) + cps(it.value.orEmpty()) } +
        (e.footer?.text?.let(::cps) ?: 0) +
        (e.author?.name?.let(::cps) ?: 0)

/** Splits [embeds] (in order) into messages of at most [MESSAGE_EMBEDS_MAX] embeds and [MESSAGE_EMBEDS_TOTAL_MAX] characters. */
fun pack(embeds: List<MessageEmbed>): List<List<MessageEmbed>> {
    val out = ArrayList<List<MessageEmbed>>()
    var cur = ArrayList<MessageEmbed>()
    var curChars = 0
    for (e in embeds) {
        val chars = embedChars(e)
        if (cur.isNotEmpty() && (cur.size >= MESSAGE_EMBEDS_MAX || curChars + chars > MESSAGE_EMBEDS_TOTAL_MAX)) {
            out += cur
            cur = ArrayList()
            curChars = 0
        }
        curChars += chars
        cur += e
    }
    if (cur.isNotEmpty()) out += cur
    return out
}

// ---------------------------------------------------------------------------------------------
// Building blocks
// ---------------------------------------------------------------------------------------------

private class FieldData(val name: String, val value: String, val inline: Boolean)

private class Draft {
    var title: String = ""
    var description: String? = null
    val fields = ArrayList<FieldData>()

    fun title(key: String, args: Map<String, Any> = emptyMap()) {
        title = logT(key, args)
    }

    fun field(key: String, value: String, inline: Boolean) {
        // Values are built to fit; this is the last line of defence (plain text only, so a cut never breaks a code
        // block: block values are already within the limit).
        fields += FieldData(
            truncateChars(logT(key), FIELD_NAME_MAX),
            truncateChars(value, EMBED_FIELD_MAX),
            inline,
        )
    }

    fun user(key: String, id: Long) = field(key, userMention(id), true)

    fun maybeUser(key: String, id: Long?) = field(key, if (id == null) logT("log-unknown") else userMention(id), true)

    fun channel(id: Long) = field("log-field-channel", channelMention(id), true)

    fun message(id: Long) = field("log-field-message", "`$id`", true)

    fun score(score: Int) = field("log-field-score", score.toString(), true)

    fun reason(reason: String?) {
        val r = reason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }
        field("log-field-reason", if (r != null) codeBlock(r, EMBED_FIELD_MAX) else logT("log-no-reason"), false)
    }

    fun reasons(reasons: List<String>) {
        val value = if (reasons.isEmpty()) logT("log-none") else codeBlock(reasons.joinToString("\n"), EMBED_FIELD_MAX)
        field("log-field-reasons", value, false)
    }

    fun finish(colour: Int, level: Int): MessageEmbed {
        val title = truncateChars(title, TITLE_MAX)
        val footer = MessageEmbed.Footer(logT("log-footer", mapOf("level" to level)), null, null)
        val shown = fields.take(FIELDS_MAX).map { MessageEmbed.Field(it.name, it.value, it.inline, false) }
        val units = title.length + (description?.length ?: 0) + footer.text.orEmpty().length +
            shown.sumOf { it.name.orEmpty().length + it.value.orEmpty().length }
        return MessageEmbed(
            null, title, description, EmbedType.RICH, null, colour, null, null, null, null, footer, null, shown, units,
        )
    }
}

internal fun logT(key: String, args: Map<String, Any> = emptyMap()): String = CommandDefs.translator.t(Locale.EN, key, args)

/** Replaces backticks so user text cannot close the code span it is in. */
private fun defang(s: String): String = s.replace('`', 'ˋ')

/** User text as a code block of at most [max] chars (including the fences). */
internal fun codeBlock(text: String, max: Int): String {
    if (rustTrim(text).isEmpty()) return logT("log-empty")
    val clean = defang(text)
    val inner = truncateChars(clean, (max - BLOCK_OVERHEAD).coerceAtLeast(0))
    return "```\n$inner\n```"
}

/** Short user text as one line of inline code (at most [INLINE_MAX] chars). */
internal fun inlineCode(text: String): String {
    val clean = buildString {
        val d = defang(text)
        var i = 0
        while (i < d.length) {
            val cp = d.codePointAt(i)
            // Rust `char::is_control`: general category Cc.
            append(if (Character.getType(cp) == Character.CONTROL.toInt()) " " else String(Character.toChars(cp)))
            i += Character.charCount(cp)
        }
    }
    if (rustTrim(clean).isEmpty()) return logT("log-empty")
    return "`${truncateChars(clean, INLINE_MAX - 2)}`"
}

private fun maybeInline(text: String?): String = if (text == null) logT("log-none") else inlineCode(text)

private fun userMention(id: Long): String = "<@$id> (`$id`)"

private fun channelMention(id: Long): String = "<#$id>"

private fun roles(ids: List<Long>): String =
    if (ids.isEmpty()) logT("log-none") else joinLimited(ids.map { "<@&$it>" }, EMBED_FIELD_MAX)

/** Joins whole items with ", " and ends with "..." if not all of them fit in [max] chars. */
internal fun joinLimited(items: List<String>, max: Int): String {
    val more = ", …"
    val out = StringBuilder()
    var len = 0
    for (item in items) {
        val sep = if (out.isEmpty()) 0 else 2
        val n = cps(item)
        if (len + sep + n + MORE_BYTES > max) {
            out.append(if (out.isEmpty()) "…" else more)
            return out.toString()
        }
        if (sep > 0) out.append(", ")
        out.append(item)
        len += sep + n
    }
    return out.toString()
}

private fun duration(secs: Long): String = formatDuration(Duration.ofSeconds(secs), Locale.EN, CommandDefs.translator)

private fun scannerKey(a: ScannerPunishment) = when (a) {
    ScannerPunishment.DELETE -> "log-scanner-delete"
    ScannerPunishment.TIMEOUT -> "log-scanner-timeout"
    ScannerPunishment.KICK -> "log-scanner-kick"
    ScannerPunishment.BAN -> "log-scanner-ban"
    ScannerPunishment.HACKED -> "log-scanner-hacked"
}

private fun objectKey(o: GuildObject) = when (o) {
    GuildObject.ROLE -> "log-object-role"
    GuildObject.CHANNEL -> "log-object-channel"
    GuildObject.GUILD -> "log-object-guild"
    GuildObject.EMOJI -> "log-object-emoji"
    GuildObject.STICKER -> "log-object-sticker"
    GuildObject.WEBHOOK -> "log-object-webhook"
}

private fun changeKey(c: ChangeKind) = when (c) {
    ChangeKind.CREATE -> "log-change-create"
    ChangeKind.UPDATE -> "log-change-update"
    ChangeKind.DELETE -> "log-change-delete"
}

private fun voiceKey(v: VoiceChange) = when (v) {
    VoiceChange.JOIN -> "log-title-voice-join"
    VoiceChange.LEAVE -> "log-title-voice-leave"
    VoiceChange.MOVE -> "log-title-voice-move"
    VoiceChange.MUTE -> "log-title-voice-mute"
    VoiceChange.UNMUTE -> "log-title-voice-unmute"
    VoiceChange.DEAFEN -> "log-title-voice-deafen"
    VoiceChange.UNDEAFEN -> "log-title-voice-undeafen"
}

// ---------------------------------------------------------------------------------------------
// Per event
// ---------------------------------------------------------------------------------------------

private fun build(event: LogEvent, e: Draft) {
    when (event) {
        is LogEvent.ScannerAction -> {
            val action = logT(scannerKey(event.action))
            e.title("log-title-scanner", mapOf("action" to action))
            e.user("log-field-user", event.userId)
            e.channel(event.channelId)
            e.score(event.score)
            e.reasons(event.reasons)
            event.error?.let { e.field("log-field-error", codeBlock(it, EMBED_FIELD_MAX), false) }
        }
        is LogEvent.BotModeration -> {
            e.title("log-title-bot-moderation", mapOf("action" to event.action))
            e.user("log-field-user", event.targetId)
            e.user("log-field-moderator", event.moderatorId)
            event.durationSecs?.let { e.field("log-field-duration", duration(it), true) }
            e.reason(event.reason)
        }
        is LogEvent.MessageFlagged -> {
            e.title("log-title-flagged")
            e.user("log-field-user", event.userId)
            e.channel(event.channelId)
            e.message(event.messageId)
            e.score(event.score)
            e.reasons(event.reasons)
        }
        is LogEvent.BanAdd -> {
            e.title("log-title-ban-add")
            e.user("log-field-user", event.userId)
            e.maybeUser("log-field-moderator", event.moderatorId)
            e.reason(event.reason)
        }
        is LogEvent.BanRemove -> {
            e.title("log-title-ban-remove")
            e.user("log-field-user", event.userId)
            e.maybeUser("log-field-moderator", event.moderatorId)
        }
        is LogEvent.NativeTimeout -> {
            e.title(if (event.until != null) "log-title-timeout-set" else "log-title-timeout-removed")
            e.user("log-field-user", event.userId)
            e.maybeUser("log-field-moderator", event.moderatorId)
            event.until?.let { e.field("log-field-until", "<t:$it:f>", true) }
            e.reason(event.reason)
        }
        is LogEvent.NativeKick -> {
            e.title("log-title-kick")
            e.user("log-field-user", event.userId)
            e.maybeUser("log-field-moderator", event.moderatorId)
            e.reason(event.reason)
        }
        is LogEvent.AutoModExecution -> {
            e.title("log-title-automod")
            e.user("log-field-user", event.userId)
            event.channelId?.let { e.channel(it) }
            e.field("log-field-rule", "`${event.ruleId}`", true)
            e.field("log-field-action", inlineCode(event.action), true)
            event.matchedContent?.let { e.field("log-field-matched", codeBlock(it, EMBED_FIELD_MAX), false) }
        }
        is LogEvent.MemberJoin -> {
            e.title("log-title-member-join")
            e.user("log-field-user", event.userId)
            e.field("log-field-account-created", "<t:${event.accountCreatedAt}:R>", true)
        }
        is LogEvent.MemberLeave -> {
            e.title("log-title-member-leave")
            e.user("log-field-user", event.userId)
        }
        is LogEvent.InviteCreate -> {
            e.title("log-title-invite-create")
            e.field("log-field-code", inlineCode(event.code), true)
            e.channel(event.channelId)
            e.maybeUser("log-field-inviter", event.inviterId)
            e.field("log-field-max-uses", if (event.maxUses == 0L) logT("log-unlimited") else event.maxUses.toString(), true)
            e.field("log-field-expires", if (event.maxAgeSecs == 0L) logT("log-never") else duration(event.maxAgeSecs), true)
        }
        is LogEvent.InviteDelete -> {
            e.title("log-title-invite-delete")
            e.field("log-field-code", inlineCode(event.code), true)
            e.channel(event.channelId)
        }
        is LogEvent.InviteUse -> {
            e.title("log-title-invite-use")
            e.user("log-field-user", event.userId)
            e.field("log-field-code", event.code?.let(::inlineCode) ?: logT("log-unknown"), true)
        }
        is LogEvent.MessageDelete -> {
            e.title("log-title-message-delete")
            e.maybeUser("log-field-author", event.authorId)
            e.channel(event.channelId)
            e.message(event.messageId)
            e.description = event.content?.let { codeBlock(it, TEXT_MAX) } ?: logT("log-not-cached")
        }
        is LogEvent.MessageBulkDelete -> {
            e.title("log-title-bulk-delete")
            e.channel(event.channelId)
            e.field("log-field-count", event.count.toString(), true)
        }
        is LogEvent.MessageEdit -> {
            e.title("log-title-message-edit")
            e.maybeUser("log-field-author", event.authorId)
            e.channel(event.channelId)
            e.message(event.messageId)
            e.field("log-field-before", event.before?.let { codeBlock(it, EMBED_FIELD_MAX) } ?: logT("log-not-cached"), false)
            e.field("log-field-after", codeBlock(event.after, EMBED_FIELD_MAX), false)
        }
        is LogEvent.GuildObjectChange -> {
            e.title(
                "log-title-object",
                mapOf("object" to logT(objectKey(event.objectKind)), "change" to logT(changeKey(event.change))),
            )
            event.name?.let { e.field("log-field-name", inlineCode(it), true) }
            event.id?.let { e.field("log-field-id", "`$it`", true) }
            event.detail?.let { e.field("log-field-changes", codeBlock(it, EMBED_FIELD_MAX), false) }
        }
        is LogEvent.NicknameChange -> {
            e.title("log-title-nickname")
            e.user("log-field-user", event.userId)
            e.field("log-field-before", maybeInline(event.before), true)
            e.field("log-field-after", maybeInline(event.after), true)
        }
        is LogEvent.AvatarChange -> {
            e.title("log-title-avatar")
            e.user("log-field-user", event.userId)
        }
        is LogEvent.MemberRoles -> {
            e.title("log-title-member-roles")
            e.user("log-field-user", event.userId)
            if (event.added.isNotEmpty()) e.field("log-field-added", roles(event.added), false)
            if (event.removed.isNotEmpty()) e.field("log-field-removed", roles(event.removed), false)
        }
        is LogEvent.UsernameChange -> {
            e.title("log-title-username")
            e.user("log-field-user", event.userId)
            e.field("log-field-before", maybeInline(event.before), true)
            e.field("log-field-after", inlineCode(event.after), true)
        }
        is LogEvent.Voice -> {
            e.title(voiceKey(event.change))
            e.user("log-field-user", event.userId)
            event.fromChannelId?.let { e.field("log-field-from", channelMention(it), true) }
            event.channelId?.let { e.channel(it) }
        }
        is LogEvent.Reaction -> {
            e.title(if (event.added) "log-title-reaction-add" else "log-title-reaction-remove")
            e.user("log-field-user", event.userId)
            e.channel(event.channelId)
            e.message(event.messageId)
            val emoji = event.emojiId?.let { "${inlineCode(event.emoji)} (`$it`)" } ?: inlineCode(event.emoji)
            e.field("log-field-emoji", emoji, true)
        }
        is LogEvent.ThreadChange -> {
            e.title("log-title-thread", mapOf("change" to logT(changeKey(event.change))))
            e.field("log-field-thread", channelMention(event.threadId), true)
            event.parentId?.let { e.field("log-field-parent", channelMention(it), true) }
            event.name?.let { e.field("log-field-name", inlineCode(it), true) }
        }
        is LogEvent.PinsUpdate -> {
            e.title("log-title-pins")
            e.channel(event.channelId)
        }
        is LogEvent.ScanScore -> {
            e.title("log-title-scan-score")
            e.user("log-field-user", event.userId)
            e.channel(event.channelId)
            e.message(event.messageId)
            e.score(event.score)
            e.reasons(event.reasons)
        }
        is LogEvent.MessageCreate -> {
            e.title("log-title-message")
            e.user("log-field-author", event.authorId)
            e.channel(event.channelId)
            e.message(event.messageId)
            e.description = codeBlock(event.content, TEXT_MAX)
            if (event.attachmentUrls.isNotEmpty()) {
                e.field("log-field-attachments", codeBlock(event.attachmentUrls.joinToString("\n"), EMBED_FIELD_MAX), false)
            }
        }
        is LogEvent.Presence -> {
            e.title("log-title-presence")
            e.user("log-field-user", event.userId)
            e.field("log-field-status", inlineCode(event.status), true)
            event.activity?.let { e.field("log-field-activity", inlineCode(it), true) }
        }
        is LogEvent.Typing -> {
            e.title("log-title-typing")
            e.user("log-field-user", event.userId)
            e.channel(event.channelId)
        }
        is LogEvent.Interaction -> {
            e.title("log-title-interaction")
            e.user("log-field-user", event.userId)
            event.channelId?.let { e.channel(it) }
            e.field("log-field-command", inlineCode(event.name), true)
        }
        is LogEvent.Gateway -> {
            e.title("log-title-gateway")
            e.field("log-field-event", inlineCode(event.kind), true)
        }
        is LogEvent.EverythingGateway -> {
            e.title("log-title-gateway")
            e.field("log-field-event", inlineCode(event.kind), true)
            event.channelId?.let { e.channel(it) }
            if (event.ids.isNotEmpty()) {
                e.field("log-field-ids", event.ids.joinToString("\n") { (k, v) -> "$k: `$v`" }, false)
            }
        }
        // Built by [toEmbeds] (see [toEmbed]).
        is LogEvent.FullMessage -> Unit
        is LogEvent.Own -> {
            build(event.inner, e)
            e.field("log-field-actor", logT("log-actor-own"), true)
        }
    }
}
