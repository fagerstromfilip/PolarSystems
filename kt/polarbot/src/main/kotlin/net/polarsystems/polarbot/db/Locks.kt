package net.polarsystems.polarbot.db

enum class OverwriteTarget(val wire: String) {
    ROLE("role"),
    MEMBER("member"),
    ;

    companion object {
        fun parse(s: String): OverwriteTarget? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * One permission overwrite a lock touched. [hadOverwrite] false: there was none ([prevAllow]/[prevDeny] are 0 and
 * unlock deletes the overwrite). Permission sets are Discord permission bit sets (non-negative). @everyone is the
 * [OverwriteTarget.ROLE] whose id is the guild id.
 */
data class OverwriteBackup(
    val targetId: Long,
    val targetType: OverwriteTarget,
    val hadOverwrite: Boolean,
    val prevAllow: Long = 0,
    val prevDeny: Long = 0,
)

/** A locked channel and everything its lock touched, so `/unlock` restores each overwrite exactly. */
data class ChannelLock(
    val guild: Long,
    val channel: Long,
    val overwrites: List<OverwriteBackup>,
    /** Locked by a server lock (raid mode or `/lock server`): the source of truth for "the server is locked". */
    val serverWide: Boolean = false,
    /** Unix seconds; 0 when passed to [LocksRepo.lock] means "now". */
    val lockedAt: Long = 0,
)

/**
 * `channel_locks` and `channel_lock_overwrites` (migration 0009). Callers store the lock BEFORE changing Discord, so an
 * interrupted lock can still be undone. A guild's rows are removed by [GuildsRepo.deleteGuild], a deleted channel's by
 * [Lifecycle.onChannelDelete].
 */
class LocksRepo(private val db: Db) {
    /**
     * Stores [lock] and all its overwrites atomically unless the channel already has a lock row: a second lock must not
     * replace the stored previous state with the already-locked one. Returns whether it was stored.
     */
    fun lock(lock: ChannelLock, now: Long = nowUnix()): Boolean {
        validate(lock)
        return db.tx { c ->
            val inserted = c.execute(
                "INSERT OR IGNORE INTO channel_locks (guild_id, channel_id, server_wide, locked_at) VALUES (?, ?, ?, ?)",
                lock.guild, lock.channel, lock.serverWide.toInt(), if (lock.lockedAt != 0L) lock.lockedAt else now,
            ) > 0
            if (inserted) {
                for (o in lock.overwrites) {
                    c.execute(
                        """INSERT INTO channel_lock_overwrites
                           (guild_id, channel_id, target_id, target_type, had_overwrite, prev_allow, prev_deny)
                           VALUES (?, ?, ?, ?, ?, ?, ?)""",
                        lock.guild, lock.channel, o.targetId, o.targetType.wire, o.hadOverwrite.toInt(), o.prevAllow, o.prevDeny,
                    )
                }
            }
            inserted
        }
    }

    private fun validate(lock: ChannelLock) {
        require(lock.overwrites.isNotEmpty()) { "a lock records at least one overwrite" }
        require(lock.overwrites.map { it.targetId }.toSet().size == lock.overwrites.size) { "one backup per target" }
        for (o in lock.overwrites) {
            require(o.targetId > 0) { "invalid target id" }
            require(o.prevAllow >= 0 && o.prevDeny >= 0) { "permission sets cannot be negative" }
            require(o.hadOverwrite || (o.prevAllow == 0L && o.prevDeny == 0L)) { "no overwrite means no previous permissions" }
        }
    }

    /**
     * A lock is ACTIVE while the backup of @everyone (target id = guild id) exists: that overwrite is what denies the
     * channel. Leftovers of a partly failed unlock (other targets only) are not a lock.
     */
    fun isLocked(guild: Long, channel: Long): Boolean = db.read { c ->
        c.queryOne("SELECT 1 FROM channel_lock_overwrites WHERE guild_id = ? AND channel_id = ? AND target_id = ?", guild, channel, guild) { it.getLong(1) } != null
    }

    /**
     * Like [lock], but leftovers of an unfinished unlock do not count as a lock: unless the channel is [isLocked], the
     * backups are merged into the existing rows, the OLDER backup of a target winning (it is the real original), and
     * the lock takes the NEW lock's `server_wide` flag (a moderator's deliberate lock must not be undone by ending raid
     * mode). Returns the target ids whose backups this call inserted (the others were already stored), or `null`
     * (nothing written) when the channel is actively locked.
     */
    fun lockOrMerge(lock: ChannelLock, now: Long = nowUnix()): Set<Long>? {
        validate(lock)
        return db.tx { c ->
            val active = c.queryOne("SELECT 1 FROM channel_lock_overwrites WHERE guild_id = ? AND channel_id = ? AND target_id = ?", lock.guild, lock.channel, lock.guild) { it.getLong(1) } != null
            if (active) return@tx null
            c.execute(
                "INSERT OR IGNORE INTO channel_locks (guild_id, channel_id, server_wide, locked_at) VALUES (?, ?, ?, ?)",
                lock.guild, lock.channel, lock.serverWide.toInt(), if (lock.lockedAt != 0L) lock.lockedAt else now,
            )
            c.execute("UPDATE channel_locks SET server_wide = ? WHERE guild_id = ? AND channel_id = ?", lock.serverWide.toInt(), lock.guild, lock.channel)
            val inserted = LinkedHashSet<Long>()
            for (o in lock.overwrites) {
                val n = c.execute(
                    """INSERT OR IGNORE INTO channel_lock_overwrites
                       (guild_id, channel_id, target_id, target_type, had_overwrite, prev_allow, prev_deny)
                       VALUES (?, ?, ?, ?, ?, ?, ?)""",
                    lock.guild, lock.channel, o.targetId, o.targetType.wire, o.hadOverwrite.toInt(), o.prevAllow, o.prevDeny,
                )
                if (n > 0) inserted += o.targetId
            }
            inserted
        }
    }

    fun get(guild: Long, channel: Long): ChannelLock? = db.read { c ->
        c.queryList("$SELECT WHERE guild_id = ? AND channel_id = ?", guild, channel, map = ::headRow)
            .firstOrNull()?.let { withOverwrites(c, it) }
    }

    /** The guild's locks, by channel id (whether or not the channel still exists); only server-wide ones when [serverWideOnly]. */
    fun list(guild: Long, serverWideOnly: Boolean = false): List<ChannelLock> = db.read { c ->
        c.queryList(
            "$SELECT WHERE guild_id = ?${if (serverWideOnly) " AND server_wide = 1" else ""} ORDER BY channel_id",
            guild, map = ::headRow,
        ).map { withOverwrites(c, it) }
    }

    /** True when any server-wide lock of the guild is active (see [isLocked]; leftovers of a partial unlock do not count). */
    fun serverLocked(guild: Long): Boolean = db.read { c ->
        c.queryOne(
            """SELECT 1 FROM channel_locks l WHERE l.guild_id = ? AND l.server_wide = 1 AND EXISTS
               (SELECT 1 FROM channel_lock_overwrites o WHERE o.guild_id = l.guild_id AND o.channel_id = l.channel_id AND o.target_id = l.guild_id) LIMIT 1""",
            guild,
        ) { it.getLong(1) } != null
    }

    /** Deletes the lock and its overwrites (after they were restored, or the channel is gone); false when there was none. */
    fun remove(guild: Long, channel: Long): Boolean = db.tx { c ->
        c.execute("DELETE FROM channel_lock_overwrites WHERE guild_id = ? AND channel_id = ?", guild, channel)
        c.execute("DELETE FROM channel_locks WHERE guild_id = ? AND channel_id = ?", guild, channel) > 0
    }

    /**
     * Forgets the backups of [targets] after their overwrites were restored (or never changed, or their role/member is
     * gone), so a partly failed unlock keeps only what is still to restore. The lock row goes with the last backup;
     * returns whether it is gone.
     */
    fun removeOverwrites(guild: Long, channel: Long, targets: Collection<Long>): Boolean = db.tx { c ->
        for (t in targets) {
            c.execute("DELETE FROM channel_lock_overwrites WHERE guild_id = ? AND channel_id = ? AND target_id = ?", guild, channel, t)
        }
        val left = c.queryOne("SELECT 1 FROM channel_lock_overwrites WHERE guild_id = ? AND channel_id = ? LIMIT 1", guild, channel) { it.getLong(1) } != null
        if (!left) c.execute("DELETE FROM channel_locks WHERE guild_id = ? AND channel_id = ?", guild, channel)
        !left
    }

    private fun headRow(rs: java.sql.ResultSet) = ChannelLock(
        guild = idFromDb(rs.getLong(1), "channel_locks.guild_id"),
        channel = idFromDb(rs.getLong(2), "channel_locks.channel_id"),
        overwrites = emptyList(),
        serverWide = rs.getLong(3) != 0L,
        lockedAt = rs.getLong(4),
    )

    private fun withOverwrites(c: java.sql.Connection, head: ChannelLock): ChannelLock = head.copy(
        overwrites = c.queryList(
            """SELECT target_id, target_type, had_overwrite, prev_allow, prev_deny FROM channel_lock_overwrites
               WHERE guild_id = ? AND channel_id = ? ORDER BY target_id""",
            head.guild, head.channel,
        ) {
            val type = it.getString(2)
            OverwriteBackup(
                idFromDb(it.getLong(1), "channel_lock_overwrites.target_id"),
                OverwriteTarget.parse(type) ?: throw CorruptRowException("channel_lock_overwrites.target_type: \"$type\""),
                it.getLong(3) != 0L, it.getLong(4), it.getLong(5),
            )
        },
    )

    private companion object {
        const val SELECT = "SELECT guild_id, channel_id, server_wide, locked_at FROM channel_locks"
        fun Boolean.toInt() = if (this) 1 else 0
    }
}
