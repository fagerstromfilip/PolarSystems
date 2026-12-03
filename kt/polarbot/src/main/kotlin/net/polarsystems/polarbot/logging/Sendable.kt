package net.polarsystems.polarbot.logging

import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.polarbot.moderation.fitUtf16

// Discord's (and JDA's) limits count UTF-16 units. `toEmbed` and `pack` keep Rust's code point counts (the goldens), so
// astral-heavy text can exceed them; the send path calls [sendableMessages] to make every message acceptable (R4-5).

const val SEND_TITLE_MAX = 256
const val SEND_DESCRIPTION_MAX = 4096
const val SEND_FIELD_NAME_MAX = 256
const val SEND_FIELD_VALUE_MAX = 1024
const val SEND_FOOTER_MAX = 2048
const val SEND_AUTHOR_MAX = 256
const val SEND_FIELDS_MAX = 25
const val SEND_EMBEDS_TOTAL_MAX = 6000
const val SEND_EMBEDS_MAX = 10

/** Characters Discord counts towards the 6000 limit, in UTF-16 units. */
fun embedUnits(e: MessageEmbed): Int =
    (e.title?.length ?: 0) +
        (e.description?.length ?: 0) +
        e.fields.sumOf { it.name.orEmpty().length + it.value.orEmpty().length } +
        (e.footer?.text?.length ?: 0) +
        (e.author?.name?.length ?: 0)

private class Part(var text: String, val max: Int)

/**
 * [e] with every part cut (by UTF-16 unit, with a trailing `…`, never inside a surrogate pair) to Discord's per-part
 * limit, at most 25 fields, and the whole embed cut to 6000 units by shortening its longest part. Equal to [e] when it
 * already fits. Never throws.
 */
fun fitEmbed(e: MessageEmbed): MessageEmbed {
    val title = Part(e.title.orEmpty(), SEND_TITLE_MAX)
    val description = Part(e.description.orEmpty(), SEND_DESCRIPTION_MAX)
    val footer = Part(e.footer?.text.orEmpty(), SEND_FOOTER_MAX)
    val author = Part(e.author?.name.orEmpty(), SEND_AUTHOR_MAX)
    val fieldSrc = e.fields.take(SEND_FIELDS_MAX)
    val names = fieldSrc.map { Part(it.name.orEmpty(), SEND_FIELD_NAME_MAX) }
    val values = fieldSrc.map { Part(it.value.orEmpty(), SEND_FIELD_VALUE_MAX) }
    val parts = listOf(title, description, footer, author) + names + values
    for (p in parts) p.text = fitUtf16(p.text, p.max)
    var total = parts.sumOf { it.text.length }
    // Over the total: shorten the longest part by the excess (at least to the lone ellipsis). Each round shrinks at
    // least one part, and a part of one unit is never the longest while another is longer, so this ends.
    var rounds = 0
    while (total > SEND_EMBEDS_TOTAL_MAX && rounds++ < 1000) {
        val longest = parts.maxBy { it.text.length }
        val len = longest.text.length
        if (len <= 1) break
        longest.text = fitUtf16(longest.text, maxOf(1, len - (total - SEND_EMBEDS_TOTAL_MAX)))
        total = parts.sumOf { it.text.length }
    }
    val unchanged = fieldSrc.size == e.fields.size && title.text == e.title.orEmpty() &&
        description.text == e.description.orEmpty() && footer.text == e.footer?.text.orEmpty() &&
        author.text == e.author?.name.orEmpty() &&
        fieldSrc.indices.all { names[it].text == fieldSrc[it].name.orEmpty() && values[it].text == fieldSrc[it].value.orEmpty() }
    if (unchanged) return e
    val newFooter = e.footer?.let { MessageEmbed.Footer(footer.text, it.iconUrl, it.proxyIconUrl) }
    val newAuthor = e.author?.let { MessageEmbed.AuthorInfo(author.text, it.url, it.iconUrl, it.proxyIconUrl) }
    val newFields = fieldSrc.indices.map {
        MessageEmbed.Field(names[it].text, values[it].text, fieldSrc[it].isInline, false)
    }
    return MessageEmbed(
        e.url,
        e.title?.let { title.text },
        e.description?.let { description.text },
        e.type,
        e.timestamp,
        e.colorRaw,
        e.thumbnail,
        e.siteProvider,
        newAuthor,
        e.videoInfo,
        newFooter,
        e.image,
        newFields,
        total,
    )
}

/**
 * Regroups [chunks] (from [pack], which counts code points) into messages JDA and Discord accept: every embed fitted by
 * [fitEmbed], at most 10 embeds and 6000 UTF-16 units per message, order kept. An over-total chunk is split further;
 * nothing is dropped.
 */
fun sendableMessages(chunks: List<List<MessageEmbed>>): List<List<MessageEmbed>> {
    val out = ArrayList<List<MessageEmbed>>()
    for (chunk in chunks) {
        var cur = ArrayList<MessageEmbed>()
        var curUnits = 0
        for (raw in chunk) {
            val e = fitEmbed(raw)
            val units = embedUnits(e)
            if (cur.isNotEmpty() && (cur.size >= SEND_EMBEDS_MAX || curUnits + units > SEND_EMBEDS_TOTAL_MAX)) {
                out += cur
                cur = ArrayList()
                curUnits = 0
            }
            curUnits += units
            cur += e
        }
        if (cur.isNotEmpty()) out += cur
    }
    return out
}
