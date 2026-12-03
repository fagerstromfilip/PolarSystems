package net.polarsystems.polarbot.db

import net.polarsystems.polarbot.permissions.Level
import java.sql.Connection
import org.slf4j.LoggerFactory

class RolesRepo(private val db: Db) {
    private val log = LoggerFactory.getLogger(RolesRepo::class.java)

    /** `null` removes the mapping. */
    fun setRoleLevel(guild: Long, role: Long, level: Level?) {
        db.tx { setRoleLevel(it, guild, role, level) }
    }

    /** [setRoleLevel] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun setRoleLevel(c: Connection, guild: Long, role: Long, level: Level?) {
        if (level != null) {
            c.execute(
                """INSERT INTO role_levels (guild_id, role_id, level) VALUES (?, ?, ?)
                   ON CONFLICT(guild_id, role_id) DO UPDATE SET level = excluded.level""",
                guild, role, level.asI64(),
            )
        } else {
            c.execute("DELETE FROM role_levels WHERE guild_id = ? AND role_id = ?", guild, role)
        }
    }

    /** Ordered by role id. One bad row must not lock a guild out of its mappings: it is skipped (logged). */
    fun roleLevels(guild: Long): List<Pair<Long, Level>> {
        val rows = db.read { c ->
            c.queryList("SELECT role_id, level FROM role_levels WHERE guild_id = ? ORDER BY role_id", guild) {
                it.getLong(1) to it.getLong(2)
            }
        }
        return rows.mapNotNull { (role, level) ->
            try {
                val id = idFromDb(role, "role_levels.role_id")
                val l = Level.fromI64(level) ?: throw CorruptRowException("role_levels.level: $level")
                id to l
            } catch (e: CorruptRowException) {
                log.warn("skipping invalid role_levels row guild={} error={}", guild, e.message)
                null
            }
        }
    }
}
