package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.ChannelRule
import net.polarsystems.polarbot.db.CustomPhrasesRepo
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.scan.Analysis
import net.polarsystems.scan.AttachmentMeta
import net.polarsystems.scan.BehaviorSnapshot
import net.polarsystems.scan.CustomPhrase
import net.polarsystems.scan.GuildLists
import net.polarsystems.scan.MessageInput
import net.polarsystems.scan.Scanner
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.ThreatIndex
import net.polarsystems.scan.Verdict
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong

/** Guild settings cache TTL. */
const val SETTINGS_TTL_MS = 60_000L

/** `recentPunishments` cache TTL per (guild, user). */
const val PUNISHMENTS_TTL_MS = 300_000L

/** How long a handled card/offer is remembered (a replayed press is refused meanwhile). */
const val HANDLED_TTL_MS = 900_000L

/** How often the behaviour tracker and the caches are swept. */
const val SWEEP_INTERVAL_MS = 60_000L

/**
 * After a punishment (timeout, kick, ban, hacked) of a user, further flags of the same user within this window only
 * delete the message: one card with a ping per incident, not one per message of a spam wave.
 */
const val REPEAT_PUNISH_WINDOW_MS = 120_000L

/** Bound on the per-user caches; when exceeded after removing expired entries, they are cleared (a miss costs one DB query). */
internal const val MAX_USER_ENTRIES = 100_000

/**
 * Everything the pipeline needs about a guild, loaded at once and cached for [SETTINGS_TTL_MS]. `/scanner` changes take
 * effect at once ([ScannerService.invalidate]); role mappings and the log channel may be up to [SETTINGS_TTL_MS] stale.
 */
data class GuildScanConfig(
    val settings: ScanSettings,
    val channelRules: Map<Long, ChannelRule> = emptyMap(),
    val exemptRoles: Set<Long> = emptySet(),
    val allow: Set<String> = emptySet(),
    val block: Set<String> = emptySet(),
    /** The server's own scam phrases (`/scanner phrase`), at most 50, in the scanner's phrase form. */
    val customPhrases: List<CustomPhrase> = emptyList(),
    val roleLevels: List<Pair<Long, Level>> = emptyList(),
    /** Where cards are posted; no card without one. */
    val logChannel: Long? = null,
    /** The guild's log level (0 effective without a [logChannel]). */
    val logLevel: Int = 0,
    val locale: Locale = Locale.EN,
) {
    fun lists() = GuildLists(allow, block, settings.allowInvites, customPhrases)

    /** The level that counts: nothing is logged without a log channel (Rust `LogTarget::effective_level`). */
    val effectiveLogLevel: Int get() = if (logChannel != null) logLevel else 0

    companion object {
        /** Defaults with no rules or lists. */
        fun defaults(guild: Long) = GuildScanConfig(ScanSettings.defaults(guild))
    }
}

/**
 * Keeps a per-user map bounded: drops entries [keep] rejects once it is full, and clears it if that is not enough.
 * Returns whether it had to clear the map.
 */
internal fun <K, V> boundUserMap(map: MutableMap<K, V>, keep: (V) -> Boolean): Boolean {
    if (map.size < MAX_USER_ENTRIES) return false
    map.values.removeIf { !keep(it) }
    if (map.size < MAX_USER_ENTRIES) return false
    map.clear()
    return true
}

private data class UserKey(val guild: Long, val user: Long)

/**
 * The live scanner: scanner core, per-guild settings cache, prior-punishment cache, repeat-punishment suppression and the
 * single-use card claim (port of `scanner/mod.rs`). The 180-day and 30-day purges are `Lifecycle`'s (R3-3).
 *
 * [threat] and [adult] are the shared indexes the list updaters swap. [clock] is monotonic milliseconds.
 */
class ScannerService(
    db: Db,
    val threat: SharedThreatIndex,
    val adult: SharedThreatIndex = SharedThreatIndex(ThreatIndex.empty()),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val log = LoggerFactory.getLogger(ScannerService::class.java)
    private val scanRepo = ScanRepo(db)
    private val rolesRepo = RolesRepo(db)
    private val guildsRepo = GuildsRepo(db)
    private val phrasesRepo = CustomPhrasesRepo(db)
    private val scanner = Scanner(threat = threat, adult = adult)

    private val lock = Any()
    private val guilds = HashMap<Long, Pair<GuildScanConfig, Long>>()

    /** Bumped by every [invalidate]; a load that started before a bump is not cached (it may hold the old settings). */
    private val epoch = AtomicLong()
    private val punishments = HashMap<UserKey, Pair<Int, Long>>()
    private val recentlyPunished = HashMap<UserKey, Long>()

    /** Cards whose button press is being handled right now (single use across mods). */
    private val handling = HashSet<Long>()

    /** Cards and offers whose press succeeded, by message id -> monotonic ms. Beyond Rust (R3-8): a replay is refused even if the message edit failed. */
    private val handled = HashMap<Long, Long>()

    /** Entries in the current adult-domain index. */
    val adultIndexLen: Int get() = adult.load().size

    /** Entries in the current threat index. */
    val threatIndexLen: Int get() = threat.load().size

    /** Drops the guild's cached settings and lists; call after every `/scanner` change. */
    fun invalidate(guild: Long) {
        epoch.incrementAndGet()
        synchronized(lock) { guilds.remove(guild) }
    }

    /** The guild's scanner configuration, from the cache when younger than [SETTINGS_TTL_MS]. */
    suspend fun guildConfig(guild: Long): GuildScanConfig {
        synchronized(lock) {
            guilds[guild]?.let { (cfg, at) -> if (clock() - at < SETTINGS_TTL_MS) return cfg }
        }
        val startEpoch = epoch.get()
        val cfg = withContext(Dispatchers.IO) { loadGuildConfig(guild) }
        synchronized(lock) {
            if (epoch.get() == startEpoch) guilds[guild] = cfg to clock()
        }
        return cfg
    }

    private fun loadGuildConfig(guild: Long): GuildScanConfig {
        val settings = scanRepo.scanSettings(guild)
        val (allow, block) = scanRepo.domains(guild)
        val guildSettings = guildsRepo.settings(guild)
        return GuildScanConfig(
            settings = settings,
            channelRules = scanRepo.channelRules(guild).toMap(),
            exemptRoles = scanRepo.exemptRoles(guild).toSet(),
            allow = allow,
            block = block,
            customPhrases = phrasesRepo.list(guild).map { CustomPhrase(it.normalized, it.weight) },
            roleLevels = rolesRepo.roleLevels(guild),
            logChannel = guildSettings.logChannelId,
            logLevel = guildSettings.effectiveLogLevel,
            locale = guildSettings.locale,
        )
    }

    /**
     * The author's punishment-history rows in this guild (last 180 days), cached for [PUNISHMENTS_TTL_MS]. A DB error
     * counts as 0 (logged): it only lowers the score.
     */
    suspend fun priorPunishments(guild: Long, user: Long, now: Long): Int {
        val key = UserKey(guild, user)
        synchronized(lock) {
            punishments[key]?.let { (count, at) -> if (clock() - at < PUNISHMENTS_TTL_MS) return count }
        }
        return try {
            val count = withContext(Dispatchers.IO) { scanRepo.recentPunishments(guild, user, now) }
            synchronized(lock) {
                bound(punishments) { clock() - it.second < PUNISHMENTS_TTL_MS }
                punishments[key] = count to clock()
            }
            count
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("could not count prior punishments guild={} error={}", guild, e.toString())
            0
        }
    }

    /** Forgets the cached punishment count (after a new punishment was recorded). */
    fun forgetPunishments(guild: Long, user: Long) {
        synchronized(lock) { punishments.remove(UserKey(guild, user)) }
    }

    /**
     * Marks [user] as just punished; returns `false` if they already were within [REPEAT_PUNISH_WINDOW_MS] (the caller
     * then only deletes).
     */
    fun notePunishment(guild: Long, user: Long): Boolean = synchronized(lock) {
        val key = UserKey(guild, user)
        val at = recentlyPunished[key]
        if (at != null && clock() - at < REPEAT_PUNISH_WINDOW_MS) return false
        bound(recentlyPunished) { clock() - it < REPEAT_PUNISH_WINDOW_MS }
        recentlyPunished[key] = clock()
        true
    }

    /** Runs the scanner (sync, a few ms at most). */
    fun scan(input: MessageInput, lists: GuildLists, now: Long): Verdict = scanner.scan(input, lists, now)

    /**
     * Dry run for `/scanner analyze`: the scanner's rules plus attachment metadata rules, without touching the behaviour
     * tracker.
     */
    fun analyze(input: MessageInput, attachments: List<AttachmentMeta>, lists: GuildLists, now: Long): Analysis =
        scanner.analyze(input, attachments, lists, now)

    /** What the behaviour tracker holds about a member, read-only (for `/lookup`). */
    fun behaviorSnapshot(guild: Long, user: Long, now: Long): BehaviorSnapshot? = scanner.behaviorSnapshot(guild, user, now)

    /** Users the behaviour tracker holds (tests check dry runs leave it alone). */
    internal fun trackedUsers(): Int = scanner.trackedUsers()

    /** Claims a card for one button press; `null` while another press of it is handled. The claim is released by [CardClaim.close]. */
    fun claimCard(message: Long): CardClaim? =
        if (synchronized(lock) { handling.add(message) }) CardClaim(this, message) else null

    /** Whether a press of [message] already acted within [HANDLED_TTL_MS]. */
    fun wasHandled(message: Long): Boolean = synchronized(lock) {
        val at = handled[message] ?: return false
        clock() - at < HANDLED_TTL_MS
    }

    /** Records that a press of [message] acted (call while holding its claim). */
    fun markHandled(message: Long) {
        synchronized(lock) {
            bound(handled) { clock() - it < HANDLED_TTL_MS }
            handled[message] = clock()
        }
    }

    internal fun releaseCard(message: Long) {
        synchronized(lock) { handling.remove(message) }
    }

    /** Drops expired cache entries. */
    fun sweepCaches() {
        synchronized(lock) {
            val now = clock()
            guilds.values.removeIf { now - it.second >= SETTINGS_TTL_MS }
            punishments.values.removeIf { now - it.second >= PUNISHMENTS_TTL_MS }
            handled.values.removeIf { now - it >= HANDLED_TTL_MS }
            recentlyPunished.values.removeIf { now - it >= REPEAT_PUNISH_WINDOW_MS }
        }
    }

    /** Every [SWEEP_INTERVAL_MS] the behaviour tracker and the caches are swept, until [scope] or the returned job is cancelled. */
    fun startSweeper(scope: CoroutineScope): Job = scope.launch {
        while (true) {
            delay(SWEEP_INTERVAL_MS)
            ensureActive()
            scanner.sweep(nowUnix())
            sweepCaches()
        }
    }

    private fun <K, V> bound(map: MutableMap<K, V>, keep: (V) -> Boolean) {
        val before = map.size
        if (boundUserMap(map, keep)) log.warn("scanner user cache full; cleared entries={}", before)
    }

    internal fun cachedGuildCount(): Int = synchronized(lock) { guilds.size }

}

/** A claimed card (see [ScannerService.claimCard]); close it to release the claim. */
class CardClaim internal constructor(private val service: ScannerService, private val message: Long) : AutoCloseable {
    override fun close() = service.releaseCard(message)
}
