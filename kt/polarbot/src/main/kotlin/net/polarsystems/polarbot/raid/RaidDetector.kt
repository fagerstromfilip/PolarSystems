package net.polarsystems.polarbot.raid

/** An account younger than this counts double towards a join wave. */
const val YOUNG_ACCOUNT_MS: Long = 7L * 24 * 60 * 60 * 1000

/**
 * After a wave was reported, joins are ignored for this long even if raid mode was never switched on (the database
 * failed, say), so one wave cannot alert twice. Raid mode ending ([RaidDetector.reset]) clears it at once.
 */
const val ALERT_COOLDOWN_MS: Long = 10L * 60 * 1000

/**
 * No threshold exceeds 100 and every join weighs at least 1, so only the newest 100 joins can ever decide.
 * This bounds the memory of one guild.
 */
const val MAX_TRACKED_JOINS = 100

/** Guilds with no join for this long are dropped (the longest window is 600 s). */
private const val IDLE_DROP_MS: Long = 10L * 60 * 1000

/** Every this many joins, idle guilds are swept (no timer needed). */
private const val SWEEP_EVERY = 256

/** A detected join wave: how many members joined inside the window. */
data class Detection(val joins: Int)

/**
 * The join-wave detector (decision D4): per guild a bounded sliding window of recent joins. A wave is [threshold] points
 * within [windowSecs]: a join is 1 point, a join of an account younger than [YOUNG_ACCOUNT_MS] is 2. It fires once: the guild
 * is then quiet until [reset] (raid mode ended) or [ALERT_COOLDOWN_MS], and [markActive] keeps it quiet while raid mode is on.
 *
 * Pure and in memory; [clock] is monotonic milliseconds. Thread-safe.
 */
class RaidDetector(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Join(val at: Long, val points: Int)

    private class State {
        val joins = ArrayDeque<Join>()
        var active = false
        var firedAt: Long? = null
        var lastJoinAt = 0L
    }

    private val lock = Any()
    private val guilds = HashMap<Long, State>()
    private var sinceSweep = 0

    /** Records one join; returns the wave if this join completed one. */
    fun onJoin(guild: Long, young: Boolean, threshold: Int, windowSecs: Int): Detection? = synchronized(lock) {
        val now = clock()
        if (++sinceSweep >= SWEEP_EVERY) sweep(now)
        val state = guilds.getOrPut(guild) { State() }
        state.lastJoinAt = now
        if (state.active) return null
        val firedAt = state.firedAt
        if (firedAt != null) {
            if (now - firedAt < ALERT_COOLDOWN_MS) return null
            state.firedAt = null
        }
        val windowMs = windowSecs * 1000L
        while (state.joins.isNotEmpty() && now - state.joins.first().at >= windowMs) state.joins.removeFirst()
        state.joins.addLast(Join(now, if (young) 2 else 1))
        if (state.joins.size > MAX_TRACKED_JOINS) state.joins.removeFirst()
        if (state.joins.sumOf { it.points } < threshold) return null
        val wave = Detection(state.joins.size)
        state.joins.clear()
        state.firedAt = now
        wave
    }

    /** Raid mode is on for [guild] (at startup for a stored raid, or when one starts): joins are ignored until [reset]. */
    fun markActive(guild: Long) = synchronized(lock) {
        val state = guilds.getOrPut(guild) { State() }
        state.active = true
        state.joins.clear()
        state.lastJoinAt = clock()
    }

    /** Raid mode is no longer on: clears the active mark only (a cooldown after an alert stays). */
    fun clearActive(guild: Long) = synchronized(lock) {
        if (guilds[guild]?.active == true) guilds.remove(guild)
        Unit
    }

    /** Raid mode ended: forgets the window and the quiet period, so a new wave is detected afresh. */
    fun reset(guild: Long) = synchronized(lock) { guilds.remove(guild); Unit }

    /** The bot left the guild. */
    fun forget(guild: Long) = reset(guild)

    private fun sweep(now: Long) {
        sinceSweep = 0
        guilds.values.removeIf { !it.active && now - it.lastJoinAt >= IDLE_DROP_MS }
    }

    /** Guilds held (tests). */
    internal fun guildCount(): Int = synchronized(lock) { guilds.size }

    /** Joins held for [guild] (tests). */
    internal fun tracked(guild: Long): Int = synchronized(lock) { guilds[guild]?.joins?.size ?: 0 }
}
