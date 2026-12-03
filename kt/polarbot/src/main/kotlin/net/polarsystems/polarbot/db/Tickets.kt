package net.polarsystems.polarbot.db

/** A closed ticket is kept this long after it was closed, then purged by the hourly job. */
const val TICKET_RETENTION_SECS: Long = 180L * 24 * 60 * 60

/** Longest close reason, in Unicode code points (the column allows 200). */
const val TICKET_REASON_MAX_CHARS = 200

enum class TicketStatus(val wire: String) {
    OPEN("open"),
    CLOSED("closed"),
    ;

    companion object {
        fun parse(s: String): TicketStatus? = entries.firstOrNull { it.wire == s }
    }
}

/** A ticket as stored: ids, status and times only, never message content. Times are unix seconds. */
data class Ticket(
    val id: Long,
    val guild: Long,
    val panelChannel: Long,
    val thread: Long,
    val opener: Long,
    val status: TicketStatus,
    val openedAt: Long,
    val closedAt: Long?,
    val closeReason: String?,
)

/** A ticket as `/privacy my-data` shows it (the caller's own). */
data class TicketRecord(val guild: Long, val status: TicketStatus, val openedAt: Long, val closedAt: Long?, val closeReason: String?)

/** What [TicketsRepo.open] did. */
sealed interface TicketOpen {
    data class Opened(val id: Long) : TicketOpen

    /** The member already has an open ticket (its thread id). */
    data class AlreadyOpen(val thread: Long) : TicketOpen
}

private fun java.sql.ResultSet.toTicket() = Ticket(
    id = getLong(1),
    guild = idFromDb(getLong(2), "tickets.guild_id"),
    panelChannel = idFromDb(getLong(3), "tickets.panel_channel_id"),
    thread = idFromDb(getLong(4), "tickets.thread_id"),
    opener = idFromDb(getLong(5), "tickets.opener_id"),
    status = TicketStatus.parse(getString(6)) ?: throw CorruptRowException("tickets.status: \"${getString(6)}\""),
    openedAt = getLong(7),
    closedAt = longOrNull(8),
    closeReason = getString(9),
)

private const val TICKET_COLUMNS = "id, guild_id, panel_channel_id, thread_id, opener_id, status, opened_at, closed_at, close_reason"

/**
 * Tickets (`tickets`, migration 0010). Personal data: the opener's id (see `docs/site/src/privacy.md`); never message content.
 * A closed ticket is purged [TICKET_RETENTION_SECS] after it was closed. At most one open ticket per member and guild.
 */
class TicketsRepo(private val db: Db) {
    /**
     * Records a ticket whose thread already exists. [TicketOpen.AlreadyOpen] (writing nothing) when [opener] has an open ticket in [guild];
     * the unique index makes that race-free.
     */
    fun open(guild: Long, panelChannel: Long, thread: Long, opener: Long, now: Long = nowUnix()): TicketOpen = db.tx { c ->
        val open = c.queryOne("SELECT thread_id FROM tickets WHERE guild_id = ? AND opener_id = ? AND status = 'open'", guild, opener) { it.getLong(1) }
        if (open != null) return@tx TicketOpen.AlreadyOpen(open)
        c.execute(
            "INSERT INTO tickets (guild_id, panel_channel_id, thread_id, opener_id, status, opened_at) VALUES (?, ?, ?, ?, 'open', ?)",
            guild, panelChannel, thread, opener, now,
        )
        TicketOpen.Opened(c.lastInsertRowid())
    }

    /** The open ticket of [opener] in [guild], if any. */
    fun openFor(guild: Long, opener: Long): Ticket? = db.read { c ->
        c.queryOne("SELECT $TICKET_COLUMNS FROM tickets WHERE guild_id = ? AND opener_id = ? AND status = 'open'", guild, opener) { it.toTicket() }
    }

    /** The ticket whose thread is [thread] in [guild] (open or closed); `null` for another guild's thread or a thread that is no ticket. */
    fun byThread(guild: Long, thread: Long): Ticket? = db.read { c ->
        c.queryOne("SELECT $TICKET_COLUMNS FROM tickets WHERE guild_id = ? AND thread_id = ?", guild, thread) { it.toTicket() }
    }

    /** Drops a ticket row whose thread could not be created or was deleted; false when there was none. */
    fun discard(guild: Long, thread: Long): Boolean = db.tx { c ->
        c.execute("DELETE FROM tickets WHERE guild_id = ? AND thread_id = ?", guild, thread) > 0
    }

    /**
     * Marks the open ticket in [thread] closed with [reason] (trimmed, at most [TICKET_REASON_MAX_CHARS] characters; blank is none).
     * Returns the ticket as it was, or `null` when there is no open ticket in that thread of [guild].
     */
    fun close(guild: Long, thread: Long, reason: String?, now: Long = nowUnix()): Ticket? {
        val r = reason?.trim()?.takeIf { it.isNotEmpty() }
        require(r == null || r.codePointCount(0, r.length) <= TICKET_REASON_MAX_CHARS) { "a close reason is at most $TICKET_REASON_MAX_CHARS characters" }
        return db.tx { c ->
            val t = c.queryOne(
                "SELECT $TICKET_COLUMNS FROM tickets WHERE guild_id = ? AND thread_id = ? AND status = 'open'", guild, thread,
            ) { it.toTicket() } ?: return@tx null
            c.execute("UPDATE tickets SET status = 'closed', closed_at = ?, close_reason = ? WHERE id = ?", now, r, t.id)
            t
        }
    }

    /** Closes the open tickets whose panel is in [channel] (the channel was deleted); returns how many. */
    fun closeByPanelChannel(guild: Long, channel: Long, now: Long = nowUnix()): Int = db.tx { c ->
        c.execute("UPDATE tickets SET status = 'closed', closed_at = ? WHERE guild_id = ? AND panel_channel_id = ? AND status = 'open'", now, guild, channel)
    }

    /** Open tickets of [guild] (for status displays). */
    fun openCount(guild: Long): Long = db.read { c ->
        c.queryOne("SELECT COUNT(*) FROM tickets WHERE guild_id = ? AND status = 'open'", guild) { it.getLong(1) }!!
    }

    /** `/privacy my-data`: the tickets [user] opened in every guild, newest first (at most [limit], clamped to 1..=[MY_DATA_LIMIT]), and how many there are. */
    fun myTickets(user: Long, limit: Int = MY_DATA_LIMIT): Pair<Long, List<TicketRecord>> = db.read { c ->
        val total = c.queryOne("SELECT COUNT(*) FROM tickets WHERE opener_id = ?", user) { it.getLong(1) }!!
        val rows = c.queryList(
            "SELECT guild_id, status, opened_at, closed_at, close_reason FROM tickets WHERE opener_id = ? ORDER BY opened_at DESC, id DESC LIMIT ?",
            user, limit.coerceIn(1, MY_DATA_LIMIT),
        ) {
            TicketRecord(
                idFromDb(it.getLong(1), "tickets.guild_id"),
                TicketStatus.parse(it.getString(2)) ?: throw CorruptRowException("tickets.status: \"${it.getString(2)}\""),
                it.getLong(3), it.longOrNull(4), it.getString(5),
            )
        }
        total to rows
    }

    /** Deletes tickets closed more than [TICKET_RETENTION_SECS] before [nowUnix]; returns the rows deleted. Open tickets are never purged. */
    fun purge(nowUnix: Long): Int = db.tx { c ->
        c.execute("DELETE FROM tickets WHERE status = 'closed' AND closed_at < ?", nowUnix - TICKET_RETENTION_SECS)
    }
}
