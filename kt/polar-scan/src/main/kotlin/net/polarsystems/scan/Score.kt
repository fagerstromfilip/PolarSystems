package net.polarsystems.scan

import kotlin.math.exp
import kotlin.math.floor

/** Log-odds prior before any signal. */
const val PRIOR: Float = -4.0f

/** Floor for a threat-list or guild-blocked domain (the default delete threshold). */
const val LISTED_FLOOR: Int = 90

/** Floor for a hacked-account burst (the default punish threshold). */
const val BURST_FLOOR: Int = 97

/** Floor for a critical scam phrase outside a discussion about scams. */
const val CRITICAL_FLOOR: Int = 90

/**
 * `sigmoid(PRIOR + sum of weights) * 100` with floors: threat list, guild block or critical phrase
 * give at least 90, a hacked burst at least 97. Non-finite weights and every [SignalKind.AdultDomain]
 * are ignored. All arithmetic is f32 like Rust's; the result is in `0..=100`.
 */
fun fuse(signals: List<Signal>): Int {
    var sum = PRIOR
    var minScore = 0
    for (s in signals) {
        if (s.kind == SignalKind.AdultDomain) continue
        if (s.weight.isFinite()) sum += s.weight
        minScore = maxOf(
            minScore,
            when (s.kind) {
                SignalKind.ThreatListDomain, SignalKind.GuildBlockedDomain -> LISTED_FLOOR
                SignalKind.CriticalPhrase -> CRITICAL_FLOOR
                SignalKind.HackedAccountBurst -> BURST_FLOOR
                else -> 0
            },
        )
    }
    val p = 1.0f / (1.0f + exp(-sum))
    val scaled = (p * 100.0f).coerceIn(0.0f, 100.0f)
    // Rust's f32::round rounds half away from zero (kotlin.math.round is half-even).
    val f = floor(scaled)
    val rounded = if (scaled - f >= 0.5f) f + 1.0f else f
    return maxOf(rounded.toInt().coerceIn(0, 100), minScore)
}
