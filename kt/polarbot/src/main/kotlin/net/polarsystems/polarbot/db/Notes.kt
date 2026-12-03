package net.polarsystems.polarbot.db

/** Longest note, in Unicode code points. */
const val NOTE_MAX_CHARS = 1000

/** Moderator notes are kept this long, then purged by the hourly job. */
const val NOTE_RETENTION_SECS: Long = 180L * 24 * 60 * 60

/** Most notes [NotesRepo.list] returns. */
const val NOTES_LIST_LIMIT = 25

data class ModNote(
    val id: Long,
    val guild: Long,
    val user: Long,
    val author: Long,
    val text: String,
    /** Unix seconds. */
    val createdAt: Long,
)

/** A note about a user as shown to them by `/privacy my-data`. */
data class NoteRecord(val guild: Long, val text: String, val createdAt: Long)

/** What is stored about one user in `mod_notes`: notes about them (newest first, capped) and how many they wrote. */
data class MyNotes(val aboutTotal: Long, val about: List<NoteRecord>, val authoredTotal: Long)

private fun java.sql.ResultSet.toNote() = ModNote(
    id = getLong(1),
    guild = idFromDb(getLong(2), "mod_notes.guild_id"),
    user = idFromDb(getLong(3), "mod_notes.user_id"),
    author = idFromDb(getLong(4), "mod_notes.author_id"),
    text = getString(5),
    createdAt = getLong(6),
)

/** `/note` (`mod_notes`, migration 0009). Notes about a user are moderator records: see `docs/site/src/privacy.md`. */
class NotesRepo(private val db: Db) {
    /** Stores a note and returns its id. [text] is trimmed; blank or longer than [NOTE_MAX_CHARS] throws [IllegalArgumentException]. */
    fun add(guild: Long, user: Long, author: Long, text: String, now: Long = nowUnix()): Long {
        val t = text.trim()
        require(t.isNotEmpty()) { "a note cannot be empty" }
        require(t.codePointCount(0, t.length) <= NOTE_MAX_CHARS) { "a note is at most $NOTE_MAX_CHARS characters" }
        return db.tx { c ->
            c.execute(
                "INSERT INTO mod_notes (guild_id, user_id, author_id, text, created_at) VALUES (?, ?, ?, ?, ?)",
                guild, user, author, t, now,
            )
            c.lastInsertRowid()
        }
    }

    /** Newest first; [limit] clamped to 1..=[NOTES_LIST_LIMIT]. */
    fun list(guild: Long, user: Long, limit: Int = NOTES_LIST_LIMIT): List<ModNote> = db.read { c ->
        c.queryList(
            """SELECT id, guild_id, user_id, author_id, text, created_at FROM mod_notes
               WHERE guild_id = ? AND user_id = ?
               ORDER BY created_at DESC, id DESC
               LIMIT ?""",
            guild, user, limit.coerceIn(1, NOTES_LIST_LIMIT),
        ) { it.toNote() }
    }

    /** Note [id] of [guild]; `null` when it does not exist (or belongs to another guild). */
    fun get(guild: Long, id: Long): ModNote? = db.read { c ->
        c.queryOne(
            "SELECT id, guild_id, user_id, author_id, text, created_at FROM mod_notes WHERE guild_id = ? AND id = ?",
            guild, id,
        ) { it.toNote() }
    }

    fun count(guild: Long, user: Long): Long = db.read { c ->
        c.queryOne("SELECT COUNT(*) FROM mod_notes WHERE guild_id = ? AND user_id = ?", guild, user) { it.getLong(1) }!!
    }

    /** Notes added in [guild] since unix second [since] (for the weekly report). */
    fun countSince(guild: Long, since: Long): Long = db.read { c ->
        c.queryOne("SELECT COUNT(*) FROM mod_notes WHERE guild_id = ? AND created_at >= ?", guild, since) { it.getLong(1) }!!
    }

    /** Notes added in [guild] from unix second [from] (inclusive) to [to] (exclusive). */
    fun countBetween(guild: Long, from: Long, to: Long): Long = db.read { c ->
        c.queryOne("SELECT COUNT(*) FROM mod_notes WHERE guild_id = ? AND created_at >= ? AND created_at < ?", guild, from, to) { it.getLong(1) }!!
    }

    /** Deletes note [id] of [guild]; false when it does not exist (or belongs to another guild). */
    fun remove(guild: Long, id: Long): Boolean = db.tx { c ->
        c.execute("DELETE FROM mod_notes WHERE guild_id = ? AND id = ?", guild, id) > 0
    }

    /** `/privacy my-data`: the notes about [user] in every guild ([limit] clamped to 1..=[MY_DATA_LIMIT]) and how many notes they wrote. */
    fun myNotes(user: Long, limit: Int = MY_DATA_LIMIT): MyNotes = db.read { c ->
        val total = c.queryOne("SELECT COUNT(*) FROM mod_notes WHERE user_id = ?", user) { it.getLong(1) }!!
        val rows = c.queryList(
            "SELECT guild_id, text, created_at FROM mod_notes WHERE user_id = ? ORDER BY created_at DESC, id DESC LIMIT ?",
            user, limit.coerceIn(1, MY_DATA_LIMIT),
        ) { NoteRecord(idFromDb(it.getLong(1), "mod_notes.guild_id"), it.getString(2), it.getLong(3)) }
        val authored = c.queryOne("SELECT COUNT(*) FROM mod_notes WHERE author_id = ?", user) { it.getLong(1) }!!
        MyNotes(total, rows, authored)
    }

    /** Deletes notes older than [NOTE_RETENTION_SECS]; returns the rows deleted. */
    fun purge(nowUnix: Long): Int = db.tx { c ->
        c.execute("DELETE FROM mod_notes WHERE created_at < ?", nowUnix - NOTE_RETENTION_SECS)
    }
}
