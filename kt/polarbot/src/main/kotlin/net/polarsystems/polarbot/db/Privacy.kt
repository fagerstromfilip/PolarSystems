package net.polarsystems.polarbot.db

/** Most rows `/privacy my-data` shows. */
const val MY_DATA_LIMIT = 25

data class PunishmentRecord(
    val guild: Long,
    val kind: ModActionKind,
    val reason: String?,
    /** Unix seconds. */
    val createdAt: Long,
)

/**
 * Every stored row about one user: `mod_actions` where they are the target, plus `warnings` where they are the
 * user. `/warn` writes a `warn` mod action *and* a warning row, so warn mod actions are skipped here and each
 * warning is listed once, from `warnings`. Columns: `(guild_id, action, reason, created_at, tiebreak)`.
 */
private const val MY_ROWS = """SELECT guild_id, action, reason, created_at, id AS tiebreak
           FROM mod_actions
          WHERE target_id = ? AND action <> 'warn'
         UNION ALL
         SELECT guild_id, 'warn', reason, created_at, id
           FROM warnings
          WHERE user_id = ?"""

class PrivacyRepo(private val db: Db) {
    /**
     * The caller's punishment-history rows across all guilds, newest first: `(total count, at most [limit] rows)`.
     * Only rows whose target/user is [user].
     */
    fun myPunishments(user: Long, limit: Int = MY_DATA_LIMIT): Pair<Long, List<PunishmentRecord>> = db.read { c ->
        val total = c.queryOne("SELECT COUNT(*) FROM ($MY_ROWS)", user, user) { it.getLong(1) }!!
        val rows = c.queryList(
            "SELECT guild_id, action, reason, created_at FROM ($MY_ROWS) ORDER BY created_at DESC, tiebreak DESC LIMIT ?",
            user, user, limit,
        ) { rs ->
            val action = rs.getString(2)
            val kind = ModActionKind.parse(action) ?: throw CorruptRowException("mod_actions.action: \"$action\"")
            PunishmentRecord(idFromDb(rs.getLong(1), "guild_id"), kind, rs.getString(3), rs.getLong(4))
        }
        total.coerceAtLeast(0) to rows
    }
}
