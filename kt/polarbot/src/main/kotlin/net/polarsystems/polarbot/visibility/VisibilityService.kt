package net.polarsystems.polarbot.visibility

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import net.polarsystems.polarbot.config.WebConfig
import net.polarsystems.polarbot.web.JavaOAuthHttp
import net.polarsystems.polarbot.web.OAuthHttp
import org.slf4j.LoggerFactory

// Command visibility synced through Discord OAuth (Rust `visibility/mod.rs`). Every guild command except the
// always-visible ones is registered with `default_member_permissions = 0`; after an authorization, per-guild overrides
// let exactly the roles whose `/perms` level meets the command's requirement see it. The in-bot level check stays
// authoritative.

/** At most one sync per guild in this interval (coalesced). */
const val SYNC_MIN_INTERVAL_MS: Long = 10_000

/** A failed sync is retried this many times, with a doubling delay from [SYNC_MIN_INTERVAL_MS]. */
const val SYNC_RETRIES: Int = 3

/** Syncs running at once across all guilds (each makes one Discord call per command). */
private const val MAX_CONCURRENT_SYNCS = 2

/** Outstanding single-use OAuth states remembered at once; beyond this new callbacks are refused (fail closed). */
internal const val MAX_USED_STATES = 10_000

/** Delay before retry [n] (1-based) of a failed sync: 10 s, 20 s, 40 s, ... (capped at 64×). */
fun retryDelayMs(n: Int, base: Long = SYNC_MIN_INTERVAL_MS): Long = base shl (maxOf(n, 1) - 1).coerceAtMost(6)

/**
 * The OAuth configuration and the per-guild sync scheduler. `secrets == null` disables OAuth: no web server, no syncs,
 * `/perms authorize` says it is not configured. [runSync] performs one sync and returns `false` when it should be
 * retried (`VisibilitySyncer.runLogged`); it is called in [scope].
 */
class VisibilityService(
    val web: WebConfig,
    val secrets: OAuthSecrets?,
    private val scope: CoroutineScope,
    private val runSync: suspend (Long) -> Boolean,
    val oauthHttp: OAuthHttp = JavaOAuthHttp(),
    private val minIntervalMs: Long = SYNC_MIN_INTERVAL_MS,
) {
    private val log = LoggerFactory.getLogger(VisibilityService::class.java)

    /** Guilds with a sync task alive; the flag says another sync was requested meanwhile. */
    private val syncs = HashMap<Long, Boolean>()
    private val slots = Semaphore(MAX_CONCURRENT_SYNCS)

    /** Guilds whose stored token turned out invalid; `/perms` tells callers to re-authorize. */
    private val revoked = HashSet<Long>()

    /** Consumed OAuth states (by MAC) with their expiry, so each state works once. */
    private val usedStates = HashMap<String, Long>()

    /**
     * Marks a verified state as used. `false` when it was used before, or when too many unexpired states are
     * outstanding (fail closed). Expired entries are pruned here.
     */
    fun consumeState(mac: String, expiresAt: Long, now: Long): Boolean = synchronized(usedStates) {
        usedStates.values.removeIf { it <= now }
        if (mac in usedStates || usedStates.size >= MAX_USED_STATES) return false
        usedStates[mac] = expiresAt
        true
    }

    fun markRevoked(guild: Long) = synchronized(revoked) { revoked.add(guild) }
    fun clearRevoked(guild: Long) = synchronized(revoked) { revoked.remove(guild) }

    /** Whether the guild's authorization was found invalid since the last authorization. */
    fun isRevoked(guild: Long): Boolean = synchronized(revoked) { guild in revoked }

    /**
     * Schedules a (rate-limited, coalesced) sync for [guild]. Never blocks. At most one sync task per guild is alive;
     * a request while one runs only sets a flag, and the task runs once more after [minIntervalMs]. So any burst of
     * `/perms` changes ends in a sync that sees the final state, at most one per guild per interval.
     */
    fun requestSync(guild: Long) {
        if (secrets == null) return
        synchronized(syncs) {
            if (guild in syncs) {
                syncs[guild] = true
                return
            }
            syncs[guild] = false
        }
        scope.launch {
            var retries = 0
            try {
                while (true) {
                    val ok = slots.withPermit {
                        try {
                            runSync(guild)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            log.warn("command visibility sync failed; will retry guild={} error={}", guild, e.toString())
                            false
                        }
                    }
                    val retry = !ok && retries < SYNC_RETRIES
                    if (retry) {
                        retries++
                        delay(retryDelayMs(retries, minIntervalMs))
                    } else {
                        if (!ok) {
                            log.error(
                                "command visibility sync still failing after retries; it runs again on the next /perms " +
                                    "change or restart guild={}",
                                guild,
                            )
                        }
                        retries = 0
                        delay(minIntervalMs)
                    }
                    synchronized(syncs) {
                        if (syncs[guild] == true || (retry && guild in syncs)) {
                            syncs[guild] = false
                        } else {
                            syncs.remove(guild)
                            return@launch
                        }
                    }
                }
            } finally {
                // Cancelled (shutdown): forget the guild so the map does not claim a task that no longer runs.
                synchronized(syncs) { if (syncs[guild] != null && !scopeActive()) syncs.remove(guild) }
            }
        }
    }

    private fun scopeActive(): Boolean = scope.coroutineContext[kotlinx.coroutines.Job]?.isActive ?: true

    /** Whether a sync task for [guild] is alive (tests). */
    internal fun syncAlive(guild: Long): Boolean = synchronized(syncs) { guild in syncs }
}
