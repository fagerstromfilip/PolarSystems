package net.polarsystems.polarbot.db

import java.sql.Connection
import java.sql.ResultSet
import java.time.Duration

enum class ModActionKind(val wire: String) {
    BAN("ban"),
    UNBAN("unban"),
    KICK("kick"),
    TIMEOUT("timeout"),
    UNTIMEOUT("untimeout"),
    WARN("warn"),
    ;

    /** "ban" | "unban" | "kick" | "timeout" | "untimeout" | "warn" */
    fun asStr(): String = wire

    companion object {
        val ALL: List<ModActionKind> = entries.toList()
        fun parse(s: String): ModActionKind? = entries.firstOrNull { it.wire == s }
    }
}

data class NewModAction(
    val guild: Long,
    val moderator: Long,
    val target: Long,
    val kind: ModActionKind,
    val reason: String? = null,
    val duration: Duration? = null,
)

data class ModAction(
    val id: Long,
    val guild: Long,
    val moderator: Long,
    val target: Long,
    val kind: ModActionKind,
    val reason: String?,
    val duration: Duration?,
    /** Unix seconds. */
    val createdAt: Long,
)

data class Warning(
    val id: Long,
    val guild: Long,
    val user: Long,
    val moderator: Long,
    val reason: String,
    /** Unix seconds. */
    val createdAt: Long,
)

data class PunishmentSummary(
    /** Per kind in [ModActionKind.ALL] order, zero counts left out. */
    val counts: List<Pair<ModActionKind, Int>> = emptyList(),
    /** Newest first. */
    val recent: List<ModAction> = emptyList(),
) {
    fun count(kind: ModActionKind): Int = counts.firstOrNull { it.first == kind }?.second ?: 0
}

/** What the moderators did in a period (`mod_actions` aggregates; no targets, no reasons). */
data class ModActionSummary(
    /** Per kind in [ModActionKind.ALL] order, zero counts left out. */
    val byKind: List<Pair<ModActionKind, Long>> = emptyList(),
    /** Per moderator id, most actions first (ties by id). */
    val byModerator: List<Pair<Long, Long>> = emptyList(),
) {
    val total: Long get() = byKind.sumOf { it.second }
    fun count(kind: ModActionKind): Long = byKind.firstOrNull { it.first == kind }?.second ?: 0
}

/** Most warnings [ModLogRepo.warnings] returns; [ModLogRepo.warningCount] gives the total. */
const val WARNINGS_LIMIT = 25

/** Punishment-history rows (`mod_actions`, `warnings`) are kept this long. */
const val PUNISHMENT_RETENTION_SECS: Long = 180L * 24 * 60 * 60

private const val ACTION_COLUMNS = "id, guild_id, moderator_id, target_id, action, reason, duration_secs, created_at"

private fun modActionFromRow(rs: ResultSet): ModAction {
    val action = rs.getString(5)
    val kind = ModActionKind.parse(action) ?: throw CorruptRowException("mod_actions.action: \"$action\"")
    val duration = rs.longOrNull(7)?.let {
        if (it < 0) throw CorruptRowException("mod_actions.duration_secs: $it")
        Duration.ofSeconds(it)
    }
    return ModAction(
        id = rs.getLong(1),
        guild = idFromDb(rs.getLong(2), "mod_actions.guild_id"),
        moderator = idFromDb(rs.getLong(3), "mod_actions.moderator_id"),
        target = idFromDb(rs.getLong(4), "mod_actions.target_id"),
        kind = kind,
        reason = rs.getString(6),
        duration = duration,
        createdAt = rs.getLong(8),
    )
}

private fun insertAction(c: Connection, a: NewModAction): Long {
    c.execute(
        """INSERT INTO mod_actions (guild_id, moderator_id, target_id, action, reason, duration_secs, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?)""",
        a.guild, a.moderator, a.target, a.kind.wire, a.reason, a.duration?.seconds, nowUnix(),
    )
    return c.lastInsertRowid()
}

private fun insertWarning(c: Connection, guild: Long, user: Long, moderator: Long, reason: String): Long {
    c.execute(
        "INSERT INTO warnings (guild_id, user_id, moderator_id, reason, created_at) VALUES (?, ?, ?, ?, ?)",
        guild, user, moderator, reason, nowUnix(),
    )
    return c.lastInsertRowid()
}

class ModLogRepo(private val db: Db) {
    fun insertModAction(a: NewModAction): Long = db.tx { insertAction(it, a) }

    /** `/warn`: the mod action and the warning in one transaction (both or neither). Returns `(modActionId, warningId)`. */
    fun recordWarning(a: NewModAction): Pair<Long, Long> = db.tx { c ->
        val actionId = insertAction(c, a)
        val warningId = insertWarning(c, a.guild, a.target, a.moderator, a.reason ?: "")
        actionId to warningId
    }

    /** Newest first; [limit] clamped to 1..=25. */
    fun modActions(guild: Long, target: Long?, limit: Int): List<ModAction> {
        val lim = limit.coerceIn(1, 25)
        return db.read { c ->
            c.queryList(
                """SELECT $ACTION_COLUMNS FROM mod_actions
                   WHERE guild_id = ? AND (? IS NULL OR target_id = ?)
                   ORDER BY created_at DESC, id DESC
                   LIMIT ?""",
                guild, target, target, lim,
                map = ::modActionFromRow,
            )
        }
    }

    /** Actions in [guild] with `created_at` from [from] (inclusive) to [to] (exclusive), by kind and by moderator (weekly report). */
    fun actionSummary(guild: Long, from: Long, to: Long): ModActionSummary = db.read { c ->
        val kinds = c.queryList(
            "SELECT action, COUNT(*) FROM mod_actions WHERE guild_id = ? AND created_at >= ? AND created_at < ? GROUP BY action",
            guild, from, to,
        ) { rs -> rs.getString(1) to rs.getLong(2) }.associate { it }
        val mods = c.queryList(
            """SELECT moderator_id, COUNT(*) AS n FROM mod_actions WHERE guild_id = ? AND created_at >= ? AND created_at < ?
               GROUP BY moderator_id ORDER BY n DESC, moderator_id""",
            guild, from, to,
        ) { rs -> rs.getLong(1) to rs.getLong(2) }.mapNotNull { (id, n) ->
            // A row with an id that is not a valid snowflake must not fail the whole report; it is left out of the list.
            runCatching { idFromDb(id, "mod_actions.moderator_id") }.getOrNull()?.let { it to n }
        }
        ModActionSummary(
            ModActionKind.ALL.mapNotNull { k -> kinds[k.wire]?.takeIf { it > 0 }?.let { k to it } },
            mods,
        )
    }

    /** Test helper (Rust `add_warning` is `#[cfg(test)]`): a warning row without a mod action. */
    internal fun addWarning(guild: Long, user: Long, moderator: Long, reason: String): Long =
        db.tx { insertWarning(it, guild, user, moderator, reason) }

    /** Total number of warnings for [user]. */
    fun warningCount(guild: Long, user: Long): Long = db.read { c ->
        c.queryOne("SELECT COUNT(*) FROM warnings WHERE guild_id = ? AND user_id = ?", guild, user) { it.getLong(1) }!!
    }

    /** Newest first, at most [WARNINGS_LIMIT]. */
    fun warnings(guild: Long, user: Long): List<Warning> = db.read { c ->
        c.queryList(
            """SELECT id, guild_id, user_id, moderator_id, reason, created_at
               FROM warnings WHERE guild_id = ? AND user_id = ?
               ORDER BY created_at DESC, id DESC
               LIMIT ?""",
            guild, user, WARNINGS_LIMIT,
        ) {
            Warning(
                id = it.getLong(1),
                guild = idFromDb(it.getLong(2), "warnings.guild_id"),
                user = idFromDb(it.getLong(3), "warnings.user_id"),
                moderator = idFromDb(it.getLong(4), "warnings.moderator_id"),
                reason = it.getString(5),
                createdAt = it.getLong(6),
            )
        }
    }

    /**
     * `/lookup`: [user]'s `mod_actions` in [guild] within the 180-day retention window: counts per kind and the
     * [recent] newest rows. Reads only.
     */
    fun punishmentSummary(guild: Long, user: Long, now: Long, recent: Int): PunishmentSummary {
        val cutoff = now - PUNISHMENT_RETENTION_SECS
        return db.read { c ->
            val rows = c.queryList(
                """SELECT action, COUNT(*) FROM mod_actions
                   WHERE guild_id = ? AND target_id = ? AND created_at >= ?
                   GROUP BY action""",
                guild, user, cutoff,
            ) { it.getString(1) to it.getLong(2) }
            val counts = ModActionKind.ALL.mapNotNull { kind ->
                val n = rows.filter { it.first == kind.wire }.sumOf { it.second }
                if (n > 0) kind to n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else null
            }
            val latest = c.queryList(
                """SELECT $ACTION_COLUMNS FROM mod_actions
                   WHERE guild_id = ? AND target_id = ? AND created_at >= ?
                   ORDER BY created_at DESC, id DESC
                   LIMIT ?""",
                guild, user, cutoff, recent,
                map = ::modActionFromRow,
            )
            PunishmentSummary(counts, latest)
        }
    }

    /** Deletes `mod_actions` and `warnings` rows older than [PUNISHMENT_RETENTION_SECS]; returns the rows deleted. */
    fun purgePunishmentHistory(nowUnix: Long): Int {
        val cutoff = nowUnix - PUNISHMENT_RETENTION_SECS
        return db.tx { c ->
            c.execute("DELETE FROM mod_actions WHERE created_at < ?", cutoff) +
                c.execute("DELETE FROM warnings WHERE created_at < ?", cutoff)
        }
    }
}
