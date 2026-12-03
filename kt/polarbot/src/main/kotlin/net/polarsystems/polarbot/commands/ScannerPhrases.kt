package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.CUSTOM_PHRASES_MAX
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MAX_CHARS
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MAX_NORMALIZED_CHARS
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MAX_WEIGHT
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MIN_CHARS
import net.polarsystems.polarbot.db.CUSTOM_PHRASE_MIN_WEIGHT
import net.polarsystems.polarbot.db.CustomPhrase
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.inlineCode
import net.polarsystems.scan.isBuiltInPhrase
import net.polarsystems.scan.normalizePhrase

// /scanner phrase add|remove|list (0.5.0, D6): the server's own scam phrases (Admin). Stored in `custom_phrases` with the
// scanner's own phrase normalisation, so what is matched is exactly what the duplicate check compared.

/** Characters of a phrase shown in `/scanner phrase list` (50 lines of this stay under the embed description limit). */
private const val LIST_PHRASE_SHOWN = 50

private const val LIST_COLOUR = 0x4FA3D1

private fun codePoints(s: String) = s.codePointCount(0, s.length)

/**
 * Why [text] cannot be added as a phrase of [weight] to a server that has [existing], or `null` if it can. [normalized] is
 * `normalizePhrase(text.trim())`. Mirrors the checks of `CustomPhrasesRepo.add`, with translated messages.
 */
internal fun phraseAddError(text: String, normalized: String, weight: Long, existing: List<CustomPhrase>): ModException? {
    val n = codePoints(text)
    return when {
        n !in CUSTOM_PHRASE_MIN_CHARS..CUSTOM_PHRASE_MAX_CHARS -> ModException("err-scanner-phrase-length")
        text.any { it.isISOControl() } -> ModException("err-scanner-phrase-control")
        weight !in CUSTOM_PHRASE_MIN_WEIGHT..CUSTOM_PHRASE_MAX_WEIGHT -> ModException("err-scanner-phrase-weight")
        normalized.codePoints().filter { it != ' '.code }.count() < CUSTOM_PHRASE_MIN_CHARS -> ModException("err-scanner-phrase-short")
        // NFKC can expand a character (ligatures); such a phrase is refused rather than stored.
        codePoints(normalized) > CUSTOM_PHRASE_MAX_NORMALIZED_CHARS -> ModException("err-scanner-phrase-length")
        // One short word ("the", "you") would match ordinary chat: it takes a word of 4+ characters or two words.
        normalized.split(' ').let { w -> w.size < 2 && codePoints(w[0]) < 4 } -> ModException("err-scanner-phrase-single")
        isBuiltInPhrase(normalized) -> ModException("err-scanner-phrase-builtin")
        existing.any { it.normalized == normalized } -> ModException("err-scanner-phrase-duplicate")
        existing.size >= CUSTOM_PHRASES_MAX -> ModException("err-scanner-phrase-cap", mapOf("max" to CUSTOM_PHRASES_MAX.toString()))
        else -> null
    }
}

/** The `/scanner phrase list` embed (pure, for tests). */
internal fun phraseListEmbed(d: ScannerDeps, loc: Locale, phrases: List<CustomPhrase>): MessageEmbed {
    val tr = d.tr
    val title = tr.t(loc, "scanner-phrase-list-title", mapOf("count" to phrases.size.toLong(), "max" to CUSTOM_PHRASES_MAX.toLong()))
    val lines = phrases.map {
        tr.t(
            loc, "scanner-phrase-list-line",
            mapOf("id" to it.id, "weight" to it.weight.toLong(), "phrase" to inlineCode(shown(it.text), LIST_PHRASE_SHOWN + 2)),
        )
    }
    return EmbedBuilder()
        .setTitle(fitUtf16(title, MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(LIST_COLOUR)
        .setDescription(fitUtf16(lines.joinToString("\n"), MessageEmbed.DESCRIPTION_MAX_LENGTH))
        .build()
}

private fun shown(text: String): String =
    if (codePoints(text) <= LIST_PHRASE_SHOWN) text else text.substring(0, text.offsetByCodePoints(0, LIST_PHRASE_SHOWN - 1)) + "…"

/** Runs one `phrase …` subcommand ([sub] is `phrase add`, `phrase remove` or `phrase list`; the level was checked by the caller). */
internal suspend fun runPhraseSub(
    d: ScannerDeps,
    guild: Long,
    user: Long,
    loc: Locale,
    sub: String,
    o: ScannerOptions,
    now: Long = nowUnix(),
): ScannerReply {
    val tr = d.tr
    when (sub) {
        "phrase add" -> {
            val text = (o.string("text") ?: throw ModException.Discord("missing option `text`")).trim()
            val weight = o.long("weight") ?: throw ModException.Discord("missing option `weight`")
            // The normaliser is linear, but never feed it more than a refused phrase's worth of text.
            val normalized = if (codePoints(text) in 1..CUSTOM_PHRASE_MAX_CHARS) normalizePhrase(text) else ""
            phraseAddError(text, normalized, weight, dbIo { d.phrases.list(guild) })?.let { throw it }
            val id = try {
                dbIo { d.phrases.add(guild, text, normalized, weight.toInt(), now) }
            } catch (e: IllegalArgumentException) {
                // Lost a race (a second admin added the same phrase, or the 50th): name the reason from the fresh list.
                throw phraseAddError(text, normalized, weight, dbIo { d.phrases.list(guild) }) ?: ModException("err-scanner-phrase-invalid")
            }
            changed(d, guild, user, "phrase add")
            val count = dbIo { d.phrases.list(guild) }.size
            return ScannerReply.Text(
                tr.t(
                    loc, "scanner-phrase-added",
                    mapOf("id" to id, "phrase" to inlineCode(normalized, CUSTOM_PHRASE_MAX_CHARS + 2), "weight" to weight, "count" to count.toLong(), "max" to CUSTOM_PHRASES_MAX.toLong()),
                ),
            )
        }
        "phrase remove" -> {
            val id = o.long("id")
            val typed = o.string("text")?.trim()?.takeIf { it.isNotEmpty() }
            if (id == null && typed == null) throw ModException("err-scanner-phrase-none")
            val all = dbIo { d.phrases.list(guild) }
            val found = if (id != null) {
                all.firstOrNull { it.id == id }
            } else {
                val n = if (codePoints(typed!!) <= CUSTOM_PHRASE_MAX_CHARS * 4) normalizePhrase(typed) else ""
                all.firstOrNull { n.isNotEmpty() && it.normalized == n }
            } ?: throw ModException("err-scanner-phrase-not-found")
            if (!dbIo { d.phrases.remove(guild, found.id) }) throw ModException("err-scanner-phrase-not-found")
            changed(d, guild, user, "phrase remove")
            return ScannerReply.Text(
                tr.t(loc, "scanner-phrase-removed", mapOf("id" to found.id, "phrase" to inlineCode(shown(found.text), LIST_PHRASE_SHOWN + 2))),
            )
        }
        "phrase list" -> {
            val all = dbIo { d.phrases.list(guild) }
            if (all.isEmpty()) return ScannerReply.Text(tr.t(loc, "scanner-phrase-list-empty"))
            return ScannerReply.Embed(phraseListEmbed(d, loc, all))
        }
        else -> throw ModException.Discord("unknown /scanner subcommand `$sub`")
    }
}
