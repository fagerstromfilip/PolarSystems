package net.polarsystems.polarbot.db

import java.security.MessageDigest

/** A paired PolarManager (`manager_links`, migration 0012). */
data class ManagerLink(
    val linkId: String,
    val guild: Long,
    val managerName: String,
    val tokenSha256: String,
    val caps: List<String>,
    val createdBy: Long,
    val createdAt: Long,
    val lastSeen: Long? = null,
)

fun sha256Hex(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

class ManagerLinksRepo(private val db: Db) {
    private val cols = "link_id, guild_id, manager_name, token_sha256, caps, created_by, created_at, last_seen"

    private fun java.sql.ResultSet.row() = ManagerLink(
        getString(1), idFromDb(getLong(2), "manager_links.guild_id"), getString(3), getString(4),
        getString(5).split(',').filter { it.isNotEmpty() }, getLong(6), getLong(7), longOrNull(8),
    )

    fun get(linkId: String): ManagerLink? = db.read { c -> c.queryOne("SELECT $cols FROM manager_links WHERE link_id = ?", linkId) { it.row() } }
    fun forGuild(guild: Long): ManagerLink? = db.read { c -> c.queryOne("SELECT $cols FROM manager_links WHERE guild_id = ?", guild) { it.row() } }

    /** Stores [l]; false when the guild already has a link (one per guild). */
    fun add(l: ManagerLink): Boolean = db.tx { c ->
        c.execute("INSERT OR IGNORE INTO manager_links ($cols) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", l.linkId, l.guild, l.managerName, l.tokenSha256, l.caps.joinToString(","), l.createdBy, l.createdAt, l.lastSeen) > 0
    }

    fun touch(linkId: String, now: Long) { db.tx { c -> c.execute("UPDATE manager_links SET last_seen = ? WHERE link_id = ?", now, linkId) } }
    fun delete(linkId: String): Boolean = db.tx { c -> c.execute("DELETE FROM manager_links WHERE link_id = ?", linkId) > 0 }
}
