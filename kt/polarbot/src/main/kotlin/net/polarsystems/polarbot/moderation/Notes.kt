package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.ModNote
import net.polarsystems.polarbot.db.NOTE_MAX_CHARS
import net.polarsystems.polarbot.db.NotesRepo
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * `/note add|list|remove` (0.5.0, D5): moderator notes about a user, per guild. Mod level, checked in the bot.
 *
 * Rulings: any Mod of the guild may remove any note of that guild (not only their own; mods are a team and a wrong or
 * stale note should not wait for its author), and every removal is logged. Note ids are global in the database, so a
 * note of another guild is "not found" here: every query is scoped by the guild. The modlog embed (log level 2) names
 * the moderator, the user and the note id but never the note text: the log channel is outside the 180-day retention, and
 * `/note list` and `/lookup` already show the text to moderators.
 */
private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.moderation.Notes")

/** Most UTF-16 units of one note in `/note list`, code span included (the stored note is longer: up to 1000 characters); the list also stops at [LIST_BUDGET]. */
const val LIST_NOTE_CHARS = 400

/** Characters of the list embed description the notes may fill (the limit is 4096). */
private const val LIST_BUDGET = 3900
private const val BLUE_GREY = 0x78909C

/** What a `/note` subcommand answers with. */
sealed interface NoteReply {
    data class Text(val text: String) : NoteReply
    data class Embed(val embed: MessageEmbed) : NoteReply
}

/** Everything `/note` needs besides the invoker and Discord: [post] delivers the modlog embed (see [postInBackground]). */
class NoteEnv(val deps: ModDeps, val notes: NotesRepo, val post: suspend (channel: Long, embed: MessageEmbed) -> Unit)

private suspend fun <T> noteDb(block: () -> T): T = try {
    withContext(Dispatchers.IO) { block() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw ModException.Db(e)
}

private fun modEmbed(tr: Translator, loc: Locale, titleKey: String, actor: ModActor, note: ModNote, showAuthor: Boolean): MessageEmbed {
    fun t(key: String) = tr.t(loc, key)
    val b = EmbedBuilder()
        .setTitle(t(titleKey))
        .setColor(BLUE_GREY)
        .addField(t("modlog-field-target"), "<@${note.user}>", true)
        .addField(t("modlog-field-moderator"), "<@${actor.userId}>", true)
        .addField(t("modlog-field-note-id"), "#${note.id}", true)
    if (showAuthor) b.addField(t("modlog-field-note-author"), "<@${note.author}>", true)
    return b.setTimestamp(Instant.now()).build()
}

/** `/note add`: level -> validate -> store -> modlog embed. Returns the confirmation. */
suspend fun executeNoteAdd(env: NoteEnv, settings: GuildSettings, actor: ModActor, user: Long, text: String): String {
    val tr = env.deps.tr
    val loc = settings.locale
    requireMod(env.deps, settings.guildId, actor)
    val t = text.trim()
    if (t.isEmpty()) throw ModException("err-note-empty")
    if (t.codePointCount(0, t.length) > NOTE_MAX_CHARS) throw ModException("err-note-too-long", mapOf("max" to NOTE_MAX_CHARS.toString()))
    val id = noteDb { env.notes.add(settings.guildId, user, actor.userId, t) }
    log.info("note added guild={} moderator={} user={} id={}", settings.guildId, actor.userId, user, id)
    val note = ModNote(id, settings.guildId, user, actor.userId, t, 0)
    postInBackground(env.deps, settings, modEmbed(tr, loc, "modlog-title-note-add", actor, note, false), env.post)
    return tr.t(loc, "note-added", mapOf("id" to id, "user" to "<@$user>"))
}

/**
 * `/note list`: the newest notes about [user] in this guild, as an embed that fits Discord's limits (long notes are
 * shortened to [LIST_NOTE_CHARS] characters, and the list stops when the description is full; the footer says how many
 * are shown).
 */
suspend fun executeNoteList(env: NoteEnv, settings: GuildSettings, actor: ModActor, user: Long, userName: String): NoteReply {
    val tr = env.deps.tr
    val loc = settings.locale
    requireMod(env.deps, settings.guildId, actor)
    val (total, notes) = noteDb { env.notes.count(settings.guildId, user) to env.notes.list(settings.guildId, user) }
    if (notes.isEmpty()) return NoteReply.Text(tr.t(loc, "note-list-empty", mapOf("user" to "<@$user>")))
    val lines = ArrayList<String>()
    var used = 0
    for (n in notes) {
        val line = "`#${n.id}` <t:${n.createdAt}:d> · <@${n.author}>\n${inlineCode(n.text, LIST_NOTE_CHARS)}"
        val cost = line.length + 2
        if (lines.isNotEmpty() && used + cost > LIST_BUDGET) break
        lines += line
        used += cost
    }
    val title = tr.t(loc, "note-list-title", mapOf("user" to userName, "count" to total))
    val b = EmbedBuilder()
        .setTitle(fitUtf16(truncateChars(title, MessageEmbed.TITLE_MAX_LENGTH), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(BLUE_GREY)
        .setDescription(fitUtf16(lines.joinToString("\n\n"), MessageEmbed.DESCRIPTION_MAX_LENGTH))
    if (total > lines.size) {
        b.setFooter(fitUtf16(tr.t(loc, "note-list-more", mapOf("shown" to lines.size, "count" to total)), MessageEmbed.TEXT_MAX_LENGTH))
    }
    return NoteReply.Embed(b.build())
}

/** `/note remove`: level -> the note must belong to this guild -> delete -> modlog embed. */
suspend fun executeNoteRemove(env: NoteEnv, settings: GuildSettings, actor: ModActor, id: Long): String {
    val tr = env.deps.tr
    val loc = settings.locale
    requireMod(env.deps, settings.guildId, actor)
    val note = noteDb { env.notes.get(settings.guildId, id) } ?: throw ModException("err-note-not-found")
    // `remove` is guild-scoped too; false means another moderator removed it in the meantime.
    if (!noteDb { env.notes.remove(settings.guildId, id) }) throw ModException("err-note-not-found")
    log.info("note removed guild={} moderator={} user={} author={} id={}", settings.guildId, actor.userId, note.user, note.author, id)
    postInBackground(env.deps, settings, modEmbed(tr, loc, "modlog-title-note-remove", actor, note, true), env.post)
    return tr.t(loc, "note-removed", mapOf("id" to id))
}
