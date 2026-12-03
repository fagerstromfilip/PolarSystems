package net.polarsystems.polarbot.db

/** Most roles one menu holds (one select menu has 25 options). */
const val ROLE_MENU_MAX_ROLES = 25

const val ROLE_MENU_TITLE_MAX = 256
const val ROLE_MENU_DESCRIPTION_MAX = 2000
const val ROLE_MENU_LABEL_MAX = 100

/** One role of a menu. [emoji] is the formatted emoji (Unicode or `<:name:id>`). */
data class RoleMenuEntry(val role: Long, val label: String, val emoji: String?, val position: Int)

/** A role menu: the message that carries it and its roles in display order. */
data class RoleMenu(
    val guild: Long,
    val channel: Long,
    val message: Long,
    val title: String,
    val description: String?,
    val roles: List<RoleMenuEntry>,
)

/** What [RoleMenusRepo.addRole] did. */
enum class RoleAdd { ADDED, UPDATED, FULL, NO_MENU }

/** `/rolemenu` (`role_menus`, `role_menu_roles`, migration 0010): server settings, not personal data. A menu is addressed by guild AND message id, so another guild's id is "not found". */
class RoleMenusRepo(private val db: Db) {
    /** Stores a new menu (no roles yet). Blank or oversized text throws [IllegalArgumentException]. */
    fun create(guild: Long, channel: Long, message: Long, title: String, description: String?, now: Long = nowUnix()) {
        val t = title.trim()
        val d = description?.trim()?.takeIf { it.isNotEmpty() }
        require(t.isNotEmpty() && t.codePointCount(0, t.length) <= ROLE_MENU_TITLE_MAX) { "a menu title is 1 to $ROLE_MENU_TITLE_MAX characters" }
        require(d == null || d.codePointCount(0, d.length) <= ROLE_MENU_DESCRIPTION_MAX) { "a menu description is at most $ROLE_MENU_DESCRIPTION_MAX characters" }
        db.tx { c ->
            c.execute(
                "INSERT INTO role_menus (message_id, guild_id, channel_id, title, description, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                message, guild, channel, t, d, now,
            )
        }
    }

    /** The menu of [guild] on [message], with its roles; `null` when there is none (or it belongs to another guild). */
    fun menu(guild: Long, message: Long): RoleMenu? = db.read { c ->
        val head = c.queryOne(
            "SELECT channel_id, title, description FROM role_menus WHERE guild_id = ? AND message_id = ?", guild, message,
        ) { Triple(idFromDb(it.getLong(1), "role_menus.channel_id"), it.getString(2), it.getString(3)) } ?: return@read null
        val roles = c.queryList(
            "SELECT role_id, label, emoji, position FROM role_menu_roles WHERE guild_id = ? AND message_id = ? ORDER BY position, role_id",
            guild, message,
        ) { RoleMenuEntry(idFromDb(it.getLong(1), "role_menu_roles.role_id"), it.getString(2), it.getString(3), it.getInt(4)) }
        RoleMenu(guild, head.first, message, head.second, head.third, roles)
    }

    /** Every menu of [guild], by message id. */
    fun menus(guild: Long): List<RoleMenu> {
        val ids = db.read { c -> c.queryList("SELECT message_id FROM role_menus WHERE guild_id = ? ORDER BY message_id", guild) { it.getLong(1) } }
        return ids.mapNotNull { menu(guild, it) }
    }

    /** Adds [role] with [label] (trimmed, at most [ROLE_MENU_LABEL_MAX] characters) and [emoji], or updates it when it is already in the menu. */
    fun addRole(guild: Long, message: Long, role: Long, label: String, emoji: String?): RoleAdd {
        val l = label.trim()
        require(l.isNotEmpty() && l.codePointCount(0, l.length) <= ROLE_MENU_LABEL_MAX) { "a label is 1 to $ROLE_MENU_LABEL_MAX characters" }
        return db.tx { c ->
            val exists = c.queryOne("SELECT 1 FROM role_menus WHERE guild_id = ? AND message_id = ?", guild, message) { 1 }
            if (exists == null) return@tx RoleAdd.NO_MENU
            val updated = c.execute(
                "UPDATE role_menu_roles SET label = ?, emoji = ? WHERE message_id = ? AND guild_id = ? AND role_id = ?",
                l, emoji, message, guild, role,
            )
            if (updated > 0) return@tx RoleAdd.UPDATED
            val count = c.queryOne("SELECT COUNT(*) FROM role_menu_roles WHERE message_id = ?", message) { it.getLong(1) }!!
            if (count >= ROLE_MENU_MAX_ROLES) return@tx RoleAdd.FULL
            val next = c.queryOne("SELECT COALESCE(MAX(position) + 1, 0) FROM role_menu_roles WHERE message_id = ?", message) { it.getLong(1) }!!
            c.execute(
                "INSERT INTO role_menu_roles (message_id, guild_id, role_id, label, emoji, position) VALUES (?, ?, ?, ?, ?, ?)",
                message, guild, role, l, emoji, next,
            )
            RoleAdd.ADDED
        }
    }

    /** Removes [role] from the menu; false when it was not in it. */
    fun removeRole(guild: Long, message: Long, role: Long): Boolean = db.tx { c ->
        c.execute("DELETE FROM role_menu_roles WHERE guild_id = ? AND message_id = ? AND role_id = ?", guild, message, role) > 0
    }

    /** Deletes the menu and its roles; false when there was none. */
    fun deleteMenu(guild: Long, message: Long): Boolean = db.tx { c ->
        c.execute("DELETE FROM role_menu_roles WHERE guild_id = ? AND message_id = ?", guild, message)
        c.execute("DELETE FROM role_menus WHERE guild_id = ? AND message_id = ?", guild, message) > 0
    }

    /** A deleted channel takes its menus with it; returns the menus dropped. */
    fun deleteChannel(guild: Long, channel: Long): Int = db.tx { c ->
        c.execute(
            "DELETE FROM role_menu_roles WHERE guild_id = ? AND message_id IN (SELECT message_id FROM role_menus WHERE guild_id = ? AND channel_id = ?)",
            guild, guild, channel,
        )
        c.execute("DELETE FROM role_menus WHERE guild_id = ? AND channel_id = ?", guild, channel)
    }

    /** A deleted role leaves every menu; returns the (menu, role) rows dropped. */
    fun deleteRoleEverywhere(guild: Long, role: Long): Int = db.tx { c ->
        c.execute("DELETE FROM role_menu_roles WHERE guild_id = ? AND role_id = ?", guild, role)
    }

    /** The menus of [guild] that contain [role] (to re-render them after it was deleted). */
    fun menusWithRole(guild: Long, role: Long): List<Long> = db.read { c ->
        c.queryList("SELECT message_id FROM role_menu_roles WHERE guild_id = ? AND role_id = ?", guild, role) { it.getLong(1) }
    }
}
