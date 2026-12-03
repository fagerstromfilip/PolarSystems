package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.MAX_LOG_LEVEL
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong

/** How long a guild's log settings are trusted (milliseconds). */
const val LOG_SETTINGS_TTL_MS = 60_000L

/** Above this many cached guilds, expired entries are swept on insert. */
private const val SWEEP_ABOVE = 10_000

/** What a guild logs, and where (port of `gateway_log::LogTarget`). */
data class LogTarget(val level: Int, val channel: Long?, val everything: Boolean = false) {
    /** The level that counts: nothing is logged without a log channel; with log-everything it is 10 whatever [level] is. */
    val effectiveLevel: Int get() = if (channel == null) 0 else if (everything) MAX_LOG_LEVEL else level

    /** `/config log-everything` is on and there is a log channel: the extras of [LogEvent.requiresEverything] are posted. */
    val everythingActive: Boolean get() = everything && channel != null

    companion object {
        val OFF = LogTarget(0, null)
    }
}

/**
 * Per-guild log level and channel, cached for [LOG_SETTINGS_TTL_MS] (port of `LogSettingsCache`). Invalidated by
 * `/config log-level`, `/config log-channel`, `/config log-everything`, `/setup` and a deleted log channel. [clock] is monotonic milliseconds.
 */
class LogSettingsCache(
    private val load: suspend (Long) -> GuildSettings,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    constructor(guilds: GuildsRepo, clock: () -> Long = { System.nanoTime() / 1_000_000 }) :
        this({ guild -> withContext(Dispatchers.IO) { guilds.settings(guild) } }, clock)

    private val log = LoggerFactory.getLogger(LogSettingsCache::class.java)
    private val lock = Any()
    private val guilds = HashMap<Long, Pair<LogTarget, Long>>()

    /** Bumped by every [invalidate]; a load that started before a bump is not cached. */
    private val epoch = AtomicLong()

    /** The cached settings if fresh; never touches the database. */
    fun peek(guild: Long): LogTarget? = synchronized(lock) {
        guilds[guild]?.takeIf { clock() - it.second < LOG_SETTINGS_TTL_MS }?.first
    }

    /** The guild's settings, from the cache or the database. A database error logs nothing for this event (and is not cached). */
    suspend fun get(guild: Long): LogTarget {
        peek(guild)?.let { return it }
        val startEpoch = epoch.get()
        return try {
            val s = load(guild)
            val target = LogTarget(s.logLevel, s.logChannelId, s.logEverything)
            synchronized(lock) {
                if (epoch.get() == startEpoch) {
                    if (guilds.size >= SWEEP_ABOVE) guilds.entries.removeIf { clock() - it.value.second >= LOG_SETTINGS_TTL_MS }
                    guilds[guild] = target to clock()
                }
            }
            target
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("log settings unavailable; event not logged guild={} error={}", guild, e.toString())
            LogTarget.OFF
        }
    }

    /** Forgets the guild's settings; call after every change of its log level or channel. */
    fun invalidate(guild: Long) {
        epoch.incrementAndGet()
        synchronized(lock) { guilds.remove(guild) }
    }
}
