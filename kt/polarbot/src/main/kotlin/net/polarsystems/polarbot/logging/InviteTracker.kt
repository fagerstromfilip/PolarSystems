package net.polarsystems.polarbot.logging

/** After a failed invite fetch because of missing access (no Manage Server), how long joins are not attributed. */
const val INVITE_NO_ACCESS_BACKOFF_MS = 60 * 60 * 1000L

/** After any other failed invite fetch. */
const val INVITE_ERROR_BACKOFF_MS = 5 * 60 * 1000L

/** Most invite codes remembered per guild. */
const val MAX_INVITES_PER_GUILD = 1000

/** The result of listing a guild's invites. */
sealed interface InviteFetch {
    /** Use counts by code (at most [MAX_INVITES_PER_GUILD]). */
    data class Ok(val uses: Map<String, Long>) : InviteFetch

    /** The fetch failed; do not try again for [backoffMs]. */
    data class Failed(val backoffMs: Long) : InviteFetch
}

fun interface InviteSource {
    /** One REST call (never on a JDA event thread). Throws only for cancellation. */
    suspend fun fetch(guild: Long): InviteFetch
}

/**
 * The one invite whose use count went up between [old] and [new] (a code missing from [old] counts from 0); `null` if
 * none or several did (Rust `attribute_invite`).
 */
fun attributeInvite(old: Map<String, Long>, new: Map<String, Long>): String? {
    val used = new.filter { (code, uses) -> uses > (old[code] ?: 0L) }
    return if (used.size == 1) used.keys.first() else null
}

private class GuildInvites {
    /** Use counts as of the last fetch; `null` before the first one. */
    var uses: MutableMap<String, Long>? = null

    /** A fetch is running (joins meanwhile stay unattributed). */
    var busy = false
    var retryAfter: Long? = null
}

/**
 * Attributes joins to invites by diffing invite use counts (Rust `InviteTracker`): one list-invites call per join, at
 * most one at a time per guild, with a back-off after failures so a raid does not become failing requests. Only guilds
 * that had a join have an entry (bounded by the guild count); [forget] drops one. [clock] is monotonic milliseconds.
 */
class InviteTracker(
    private val source: InviteSource,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Any()
    private val guilds = HashMap<Long, GuildInvites>()

    /** A new invite starts at 0 uses (so the first join through it is attributed). */
    fun created(guild: Long, code: String) {
        synchronized(lock) {
            val uses = guilds[guild]?.uses ?: return
            if (uses.size < MAX_INVITES_PER_GUILD) uses[code] = 0L
        }
    }

    fun deleted(guild: Long, code: String) {
        synchronized(lock) { guilds[guild]?.uses?.remove(code) }
    }

    fun forget(guild: Long) {
        synchronized(lock) { guilds.remove(guild) }
    }

    /** The invite a member who just joined used, if it can be told. */
    suspend fun onJoin(guild: Long): String? {
        synchronized(lock) {
            val g = guilds.getOrPut(guild) { GuildInvites() }
            if (g.busy || g.retryAfter?.let { clock() < it } == true) return null
            g.busy = true
        }
        var fetched: InviteFetch? = null
        try {
            fetched = source.fetch(guild)
        } finally {
            if (fetched == null) synchronized(lock) { guilds[guild]?.busy = false } // cancelled
        }
        return synchronized(lock) {
            val g = guilds.getOrPut(guild) { GuildInvites() }
            g.busy = false
            when (fetched) {
                is InviteFetch.Ok -> {
                    g.retryAfter = null
                    val code = g.uses?.let { attributeInvite(it, fetched.uses) }
                    g.uses = HashMap(fetched.uses)
                    code
                }
                is InviteFetch.Failed -> {
                    g.retryAfter = clock() + fetched.backoffMs
                    null
                }
                null -> null
            }
        }
    }
}
