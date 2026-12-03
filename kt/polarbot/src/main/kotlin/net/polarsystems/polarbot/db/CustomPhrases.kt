package net.polarsystems.polarbot.db

/** Most custom phrases a guild can have. */
const val CUSTOM_PHRASES_MAX = 50
const val CUSTOM_PHRASE_MIN_CHARS = 3
const val CUSTOM_PHRASE_MAX_CHARS = 100
const val CUSTOM_PHRASE_MAX_NORMALIZED_CHARS = 400
const val CUSTOM_PHRASE_MIN_WEIGHT = 1
const val CUSTOM_PHRASE_MAX_WEIGHT = 5

data class CustomPhrase(
    val id: Long,
    val guild: Long,
    /** What the admin typed (trimmed). */
    val text: String,
    /** The form the scanner matches. */
    val normalized: String,
    /** 1..=[CUSTOM_PHRASE_MAX_WEIGHT]. */
    val weight: Int,
    /** Unix seconds. */
    val createdAt: Long,
)

/** `/scanner phrase` (`custom_phrases`, migration 0009): a guild's own scam phrases. Guild settings, not personal data. */
class CustomPhrasesRepo(private val db: Db) {
    /**
     * Stores a phrase and returns its id. [text] is trimmed and must be [CUSTOM_PHRASE_MIN_CHARS]..=[CUSTOM_PHRASE_MAX_CHARS]
     * characters without control characters. [normalized] is the form the scanner matches (the caller computes it with
     * the scanner's own phrase normalisation): validity and duplicates are decided on it, so a phrase that normalises to
     * under [CUSTOM_PHRASE_MIN_CHARS] letters or digits (only punctuation, say) or to the same text as an existing one (a
     * homoglyph, different case or spacing) is rejected. [weight] 1..=5; at most [CUSTOM_PHRASES_MAX] per guild.
     * Anything else throws [IllegalArgumentException].
     */
    fun add(guild: Long, text: String, normalized: String, weight: Int, now: Long = nowUnix()): Long {
        val t = text.trim()
        require(t.codePointCount(0, t.length) in CUSTOM_PHRASE_MIN_CHARS..CUSTOM_PHRASE_MAX_CHARS) {
            "a phrase is $CUSTOM_PHRASE_MIN_CHARS to $CUSTOM_PHRASE_MAX_CHARS characters"
        }
        require(t.none { it.isISOControl() }) { "a phrase cannot contain control characters" }
        val n = normalized.trim()
        require(n.codePoints().filter { it != ' '.code }.count() >= CUSTOM_PHRASE_MIN_CHARS) {
            "a phrase needs at least $CUSTOM_PHRASE_MIN_CHARS letters or digits"
        }
        require(n.codePointCount(0, n.length) <= CUSTOM_PHRASE_MAX_NORMALIZED_CHARS) { "that phrase is too long" }
        require(weight in CUSTOM_PHRASE_MIN_WEIGHT..CUSTOM_PHRASE_MAX_WEIGHT) {
            "the weight is $CUSTOM_PHRASE_MIN_WEIGHT to $CUSTOM_PHRASE_MAX_WEIGHT"
        }
        return db.tx { c ->
            val have = c.queryOne("SELECT COUNT(*) FROM custom_phrases WHERE guild_id = ?", guild) { it.getLong(1) }!!
            require(have < CUSTOM_PHRASES_MAX) { "a server can have at most $CUSTOM_PHRASES_MAX custom phrases" }
            val dup = c.queryOne("SELECT 1 FROM custom_phrases WHERE guild_id = ? AND normalized = ?", guild, n) { it.getLong(1) }
            require(dup == null) { "that phrase already exists" }
            c.execute(
                "INSERT INTO custom_phrases (guild_id, text, normalized, weight, created_at) VALUES (?, ?, ?, ?, ?)",
                guild, t, n, weight, now,
            )
            c.lastInsertRowid()
        }
    }

    /** Oldest first. */
    fun list(guild: Long): List<CustomPhrase> = db.read { c ->
        c.queryList(
            "SELECT id, guild_id, text, normalized, weight, created_at FROM custom_phrases WHERE guild_id = ? ORDER BY id",
            guild,
        ) {
            CustomPhrase(
                it.getLong(1), idFromDb(it.getLong(2), "custom_phrases.guild_id"), it.getString(3),
                it.getString(4), it.getInt(5), it.getLong(6),
            )
        }
    }

    /** Deletes phrase [id] of [guild]; false when it does not exist. */
    fun remove(guild: Long, id: Long): Boolean = db.tx { c ->
        c.execute("DELETE FROM custom_phrases WHERE guild_id = ? AND id = ?", guild, id) > 0
    }
}
