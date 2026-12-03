package net.polarsystems.polarbot.raid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.db.RaidRepo
import net.polarsystems.polarbot.db.RaidSettings
import net.polarsystems.polarbot.db.RaidState
import net.polarsystems.polarbot.logging.isModActionLogged
import net.polarsystems.polarbot.moderation.AUDIT_REASON_MAX
import net.polarsystems.polarbot.moderation.LockGateway
import net.polarsystems.polarbot.moderation.LockService
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.ServerLockResult
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.polarbot.permissions.PingRoles
import net.polarsystems.polarbot.scanner.ScanGateway
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.raid.RaidService")

/** The audit log reason of a raid mode server lock. */
const val RAID_AUDIT_REASON = "PolarBot raid mode"

private const val SETTINGS_TTL_MS = 60_000L

/** Who turned raid mode on or off by hand; `null` where a report says "automatic". */
data class RaidActor(val id: Long, val name: String)

/** What turning raid mode on did. [lock] is `null` when no lock was attempted ([lockAttempted] false) or when it failed. */
data class RaidStartReport(
    /** `false`: raid mode was already on. */
    val started: Boolean,
    /** Milliseconds since the epoch. */
    val startedAt: Long,
    val lockAttempted: Boolean,
    val lock: ServerLockResult?,
    /** The alert card was posted (needs a log channel). */
    val cardPosted: Boolean,
)

/** What ending raid mode did. [ended] is `false` when it was not on (or the card belonged to an earlier raid: [stale]). */
data class RaidEndReport(
    val ended: Boolean,
    val stale: Boolean = false,
    val unlocked: Int = 0,
    val gone: Int = 0,
    /** Channels that could not be fully restored; they stay stored, `/unlock server:True` retries. */
    val partial: Int = 0,
)

/** What the "Lock server" button did: raid mode is on since [startedAt] (ms); [lock] is `null` if locking failed. */
data class RaidLockReport(val lock: ServerLockResult?, val startedAt: Long)

data class RaidStatus(
    val settings: RaidSettings,
    val state: RaidState?,
    val serverLocked: Boolean,
    val detectionsDay: Long,
    val detectionsWeek: Long,
)

/**
 * Raid mode (decision D4, ruling U7): feeds member joins to the [RaidDetector]. A detected wave is always recorded and
 * alerted (card in the log channel). With auto-lock on, raid mode starts and the server is locked; with it off the alert
 * carries "Lock server" and "Dismiss" and raid mode does NOT start, so a dismissed alert never silences later waves (only
 * the detector's cooldown applies). "Lock server" and `/raid on` start raid mode and lock. The raid state
 * (`raid_state`, started_at in milliseconds) is the database's, so it survives a restart; whether the server is locked is
 * the lock table's (`channel_locks.server_wide`, via [LockService.serverLocked]). Everything slow runs in the caller's
 * coroutine, never on the JDA thread. One operation at a time per guild; [LockService] has its own per-guild mutex and
 * is never called from inside one of its own operations.
 *
 * The alert card goes to the log channel whatever the log level (it is a security alert); turning raid mode on or off also
 * posts a moderation log embed (who, channels locked or restored) when the log level covers moderator actions. Without a
 * log channel nothing is posted, but the wave is still recorded and the server still locked according to the settings.
 */
class RaidService(
    private val raids: RaidRepo,
    private val guilds: GuildsRepo,
    private val pingRoles: PingRoles,
    private val lockService: LockService,
    private val lockGateway: (Long) -> LockGateway?,
    private val cards: ScanGateway,
    private val tr: Translator,
    private val detector: RaidDetector = RaidDetector(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallMs: () -> Long = { System.currentTimeMillis() },
) {
    private val mutexes = ConcurrentHashMap<Long, Mutex>()
    private val settingsLoads = ConcurrentHashMap<Long, Mutex>()
    private val settingsCache = ConcurrentHashMap<Long, Pair<RaidSettings, Long>>()

    private suspend fun <T> exclusive(guild: Long, block: suspend () -> T): T =
        mutexes.computeIfAbsent(guild) { Mutex() }.withLock { block() }

    private suspend fun <T> io(block: () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModException.Db(e)
    }

    private fun cached(guild: Long): RaidSettings? = settingsCache[guild]?.let { (s, at) -> if (clock() - at < SETTINGS_TTL_MS) s else null }

    /** The guild's settings, cached for a minute (one load at a time per guild); `/raid settings` calls [invalidate]. */
    suspend fun settings(guild: Long): RaidSettings {
        cached(guild)?.let { return it }
        return settingsLoads.computeIfAbsent(guild) { Mutex() }.withLock {
            cached(guild) ?: io { raids.settings(guild) }.also { settingsCache[guild] = it to clock() }
        }
    }

    fun invalidate(guild: Long) {
        settingsCache.remove(guild)
    }

    /** The bot left [guild]: its window, cache and lock objects go (the stored rows go with `Lifecycle.onGuildLeave`). */
    fun forget(guild: Long) {
        detector.forget(guild)
        settingsCache.remove(guild)
        mutexes.remove(guild)
        settingsLoads.remove(guild)
    }

    /** After a restart: guilds in raid mode keep it (no new alert for them). */
    suspend fun restore() {
        try {
            for (state in io { raids.activeRaids() }) detector.markActive(state.guild)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("could not read the active raids", e)
        }
    }

    /**
     * One member joined [guild] ([accountCreatedAtMs]: when their account was made). Never throws except for cancellation.
     * Call it off the JDA thread (it may read the database).
     */
    suspend fun onJoin(guild: Long, accountCreatedAtMs: Long, nowMs: Long = System.currentTimeMillis()) {
        try {
            val s = settings(guild)
            val young = nowMs - accountCreatedAtMs < YOUNG_ACCOUNT_MS
            val wave = detector.onJoin(guild, young, s.joins, s.windowSecs) ?: return
            log.info("raid wave detected guild={} joins={} window_secs={} auto_lock={}", guild, wave.joins, s.windowSecs, s.autoLock)
            if (s.autoLock) activate(guild, s, wave.joins, null) else alertOnly(guild, s, wave.joins)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("raid detection failed guild={}", guild, e)
        }
    }

    /** `/raid on`: raid mode on and the server locked (a manual switch locks whatever the auto-lock setting says). */
    suspend fun startManual(guild: Long, by: RaidActor): RaidStartReport = activate(guild, settings(guild), joins = null, by = by)

    /** Records a wave and posts the alert without starting raid mode (auto-lock off). Bookkeeping failures are only logged. */
    private suspend fun alertOnly(guild: Long, s: RaidSettings, joins: Int) = exclusive(guild) {
        val nowMs = wallMs()
        if (bestEffort("read the raid state", guild) { raids.state(guild) } != null) {
            detector.markActive(guild) // raid mode is already on: no second alert
            return@exclusive
        }
        bestEffort("record the raid wave", guild) { raids.recordDetection(guild, joins, nowMs / 1000) }
        postAlert(guild, RaidCardInput(guild, nowMs, joins, s.windowSecs, null, false, null, emptyList()))
    }

    private suspend fun <T> bestEffort(what: String, guild: Long, block: () -> T): T? = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("could not {} guild={} error={}", what, guild, e.toString())
        null
    }

    /**
     * Starts raid mode and locks the server: a detected wave (auto-lock on, [by] `null`) or `/raid on`. If starting fails,
     * the detector's mark is rolled back so detection keeps working. A failing bookkeeping step or card post does not undo it.
     */
    private suspend fun activate(guild: Long, s: RaidSettings, joins: Int?, by: RaidActor?): RaidStartReport = exclusive(guild) {
        try {
            val now = wallMs()
            val started = io { raids.start(guild, now) }
            detector.markActive(guild)
            if (!started) {
                // Already on: only make sure the server is locked, for a manual request.
                val startedAt = io { raids.state(guild) }?.startedAt ?: now
                val lockResult = if (by != null && !lockService.serverLocked(guild)) doLock(guild) else null
                return@exclusive RaidStartReport(false, startedAt, by != null, lockResult, cardPosted = false)
            }
            if (joins != null) bestEffort("record the raid wave", guild) { raids.recordDetection(guild, joins, now / 1000) }
            val result = doLock(guild)
            val posted = postAlert(guild, RaidCardInput(guild, now, joins, s.windowSecs, by?.id, true, result, emptyList()))
            postModlog(guild, raidModlogEmbed(tr, Locale.EN, on = true, by = by?.id, count = result?.locked ?: 0))
            RaidStartReport(true, now, true, result, posted)
        } catch (e: Throwable) {
            detector.reset(guild)
            throw e
        }
    }

    private suspend fun doLock(guild: Long): ServerLockResult? {
        val gw = lockGateway(guild) ?: run {
            log.warn("raid lock skipped: guild not available guild={}", guild)
            return null
        }
        return try {
            lockService.lockServer(gw, guild, RAID_AUDIT_REASON)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("raid server lock failed guild={}", guild, e)
            null
        }
    }

    /** Posts the alert card to the log channel (needs one); every failure is logged, never thrown. Returns whether it was posted. */
    private suspend fun postAlert(guild: Long, input: RaidCardInput): Boolean {
        return try {
            val settings = io { guilds.settings(guild) }
            val channel = settings.logChannelId
            if (channel == null) {
                log.warn("raid alert not posted: the server has no log channel guild={}", guild)
                return false
            }
            val pings = pingRoles.pingRoles(guild)
            cards.postCard(channel, buildRaidCard(tr, settings.locale, input.copy(pingRoles = pings)))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to post the raid alert guild={} error={}", guild, e.toString())
            false
        }
    }

    /** A moderation log entry (raid mode on or off); needs a log channel and a log level that covers moderator actions. */
    private suspend fun postModlog(guild: Long, embed: net.dv8tion.jda.api.entities.MessageEmbed) {
        try {
            val settings = io { guilds.settings(guild) }
            val channel = settings.logChannelId ?: return
            if (!isModActionLogged(settings.effectiveLogLevel)) return
            lockGateway(guild)?.postModlog(channel, embed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to post the raid modlog entry guild={} error={}", guild, e.toString())
        }
    }

    /**
     * Ends raid mode: restores the server lock if there is one (the lock table is the truth), then clears the state.
     * [expectedStartedAt] (a card's raid) leaves a newer raid alone: the report is [RaidEndReport.stale]. A failing
     * unlock throws and leaves raid mode on, so it can be retried.
     */
    suspend fun end(guild: Long, by: RaidActor?, expectedStartedAt: Long? = null): RaidEndReport = exclusive(guild) {
        val state = io { raids.state(guild) }
        if (state == null) {
            detector.clearActive(guild) // a cooldown after a plain alert is left alone
            return@exclusive RaidEndReport(ended = false, stale = expectedStartedAt != null)
        }
        if (expectedStartedAt != null && state.startedAt != expectedStartedAt) return@exclusive RaidEndReport(ended = false, stale = true)
        var unlocked = 0
        var gone = 0
        var partial = 0
        if (lockService.serverLocked(guild)) {
            val gw = lockGateway(guild) ?: throw ModException.Discord("guild $guild is not available to unlock")
            val r = lockService.unlockServer(gw, guild, endReason(by?.name))
            unlocked = r.unlocked
            gone = r.gone
            partial = r.partial
        }
        io { raids.end(guild) }
        detector.reset(guild)
        log.info("raid mode ended guild={} unlocked={} gone={} partial={}", guild, unlocked, gone, partial)
        postModlog(guild, raidModlogEmbed(tr, Locale.EN, on = false, by = by?.id, count = unlocked))
        RaidEndReport(true, false, unlocked, gone, partial)
    }

    /** The "Lock server" button: starts raid mode if it is not on, then locks the server. */
    suspend fun lockNow(guild: Long, by: RaidActor): RaidLockReport = exclusive(guild) {
        try {
            val now = wallMs()
            val started = io { raids.start(guild, now) }
            detector.markActive(guild)
            val startedAt = if (started) now else io { raids.state(guild) }?.startedAt ?: now
            val lock = doLock(guild)
            if (started) postModlog(guild, raidModlogEmbed(tr, Locale.EN, on = true, by = by.id, count = lock?.locked ?: 0))
            RaidLockReport(lock, startedAt)
        } catch (e: Throwable) {
            detector.clearActive(guild)
            throw e
        }
    }

    suspend fun status(guild: Long, now: Long = wallMs() / 1000): RaidStatus {
        val s = settings(guild)
        val locked = lockService.serverLocked(guild)
        return io {
            RaidStatus(s, raids.state(guild), locked, raids.detectionsSince(guild, now - 86_400), raids.detectionsSince(guild, now - 7 * 86_400))
        }
    }

    /** Whether raid mode is on for [guild] (database). */
    suspend fun state(guild: Long): RaidState? = io { raids.state(guild) }

    private fun endReason(name: String?): String =
        truncateChars(if (name == null) "$RAID_AUDIT_REASON ended" else "$RAID_AUDIT_REASON ended by $name", AUDIT_REASON_MAX)
}
