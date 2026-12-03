package net.polarsystems.polarbot.db

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/** How often punishment history older than 180 days is purged (Rust `PURGE_INTERVAL`); the same pass drops `scan_stats` rows and raid events older than 30 days and mod notes older than 180 days and tickets closed more than 180 days ago. */
const val PURGE_INTERVAL_MS: Long = 60L * 60 * 1000

/**
 * What happens to stored data when the bot loses a guild, a channel or a role (Rust `events.rs`), plus the
 * hourly purge. Every method logs failures and never throws: one bad event must not break the listener.
 */
class Lifecycle(
    db: Db,
    private val requestVisibilitySync: (Long) -> Unit = {},
    private val now: () -> Long = ::nowUnix,
) {
    private val log = LoggerFactory.getLogger(Lifecycle::class.java)
    private val guilds = GuildsRepo(db)
    private val roles = RolesRepo(db)
    private val modLog = ModLogRepo(db)
    private val stats = ScanStatsRepo(db)
    private val notes = NotesRepo(db)
    private val raids = RaidRepo(db)
    private val locks = LocksRepo(db)
    private val tickets = TicketsRepo(db)
    private val welcome = WelcomeRepo(db)
    private val menus = RoleMenusRepo(db)

    /** The bot was removed from [guildId] (not an outage: callers must skip `GuildUnavailableEvent`). */
    fun onGuildLeave(guildId: Long) {
        try {
            guilds.deleteGuild(guildId)
            log.info("left guild, data deleted guild={}", guildId)
        } catch (e: Exception) {
            log.error("failed to delete guild data guild={} error={}", guildId, e.toString())
        }
    }

    /**
     * A deleted channel stops being the log channel and loses its stored lock. [afterCleared] runs only once the clear has committed and removed
     * the channel (so a cache refilled by it cannot see the deleted channel again), as Rust invalidates after the write.
     */
    fun onChannelDelete(guildId: Long, channelId: Long, afterCleared: () -> Unit = {}) {
        // A locked channel's stored overwrite has nothing left to restore; unlock-all must not trip over the row.
        try {
            if (locks.remove(guildId, channelId)) log.info("locked channel deleted guild={} channel={}", guildId, channelId)
        } catch (e: Exception) {
            log.error("failed to drop a deleted channel's lock guild={} error={}", guildId, e.toString())
        }
        // A deleted channel can no longer hold a role menu or receive the welcome message.
        try {
            val dropped = menus.deleteChannel(guildId, channelId)
            if (dropped > 0) log.info("channel with role menus deleted guild={} channel={} menus={}", guildId, channelId, dropped)
            if (welcome.clearChannelIf(guildId, channelId)) log.info("welcome channel deleted guild={} channel={}", guildId, channelId)
        } catch (e: Exception) {
            log.error("failed to drop a deleted channel's role menus or welcome channel guild={} error={}", guildId, e.toString())
        }
        // Tickets whose panel channel is gone can no longer be reached through it: close them (a thread that went with the channel is closed here too).
        try {
            val closed = tickets.closeByPanelChannel(guildId, channelId, now())
            if (closed > 0) log.info("panel channel deleted, tickets closed guild={} channel={} tickets={}", guildId, channelId, closed)
        } catch (e: Exception) {
            log.error("failed to close the tickets of a deleted channel guild={} error={}", guildId, e.toString())
        }
        try {
            if (guilds.clearLogChannelIf(guildId, channelId)) {
                log.info("log channel deleted guild={} channel={}", guildId, channelId)
                afterCleared()
            }
        } catch (e: Exception) {
            log.error("failed to clear log channel guild={} error={}", guildId, e.toString())
        }
    }

    /** A deleted role loses its level mapping; when it had one, the command visibility is re-synced. */
    fun onRoleDelete(guildId: Long, roleId: Long) {
        // The role also stops being the welcome auto-role and leaves every role menu (the menu's message keeps showing it until the menu changes; choosing it then does nothing).
        try {
            if (welcome.clearAutoroleIf(guildId, roleId)) log.info("deleted role was the welcome auto-role guild={} role={}", guildId, roleId)
            val dropped = menus.deleteRoleEverywhere(guildId, roleId)
            if (dropped > 0) log.info("deleted role removed from role menus guild={} role={} rows={}", guildId, roleId, dropped)
        } catch (e: Exception) {
            log.error("cannot drop a deleted role from the welcome auto-role or role menus guild={} role={} error={}", guildId, roleId, e.toString())
        }
        try {
            if (roles.roleLevels(guildId).none { it.first == roleId }) return
            roles.setRoleLevel(guildId, roleId, null)
            log.info("deleted role removed from the level mapping guild={} role={}", guildId, roleId)
            requestVisibilitySync(guildId)
        } catch (e: Exception) {
            log.error("cannot remove a deleted role's level guild={} role={} error={}", guildId, roleId, e.toString())
        }
    }

    /** One purge pass; returns the rows deleted (0 on failure, which is logged). */
    fun purgeOnce(): Int = purgeHistory() + purgeScanStats() + purgeNotes() + purgeRaidEvents() + purgeTickets()

    private fun purgeHistory(): Int = try {
        modLog.purgePunishmentHistory(now()).also {
            if (it > 0) log.info("purged old punishment history rows={}", it)
        }
    } catch (e: Exception) {
        log.error("punishment history purge failed error={}", e.toString())
        0
    }

    // Own try block: a failure of one purge must not skip the other.
    private fun purgeScanStats(): Int = try {
        stats.purgeScanStats(now()).also {
            if (it > 0) log.info("purged old scan stats rows={}", it)
        }
    } catch (e: Exception) {
        log.error("scan stats purge failed error={}", e.toString())
        0
    }

    private fun purgeNotes(): Int = try {
        notes.purge(now()).also {
            if (it > 0) log.info("purged old mod notes rows={}", it)
        }
    } catch (e: Exception) {
        log.error("mod notes purge failed error={}", e.toString())
        0
    }

    private fun purgeTickets(): Int = try {
        tickets.purge(now()).also {
            if (it > 0) log.info("purged old closed tickets rows={}", it)
        }
    } catch (e: Exception) {
        log.error("tickets purge failed error={}", e.toString())
        0
    }

    private fun purgeRaidEvents(): Int = try {
        raids.purgeEvents(now()).also {
            if (it > 0) log.info("purged old raid events rows={}", it)
        }
    } catch (e: Exception) {
        log.error("raid events purge failed error={}", e.toString())
        0
    }

    /** Purges right away, then every [intervalMs], until [scope] or the returned job is cancelled. */
    fun startPurgeJob(scope: CoroutineScope, intervalMs: Long = PURGE_INTERVAL_MS): Job = scope.launch {
        while (true) {
            ensureActive()
            withContext(Dispatchers.IO) { purgeOnce() }
            delay(intervalMs)
        }
    }
}
