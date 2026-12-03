package net.polarsystems.manager.ratelimit

import net.polarsystems.proto.ClientName

// Token buckets, one per client name (Rust `ratelimit.rs`), kept across reconnects so reconnecting does not reset the
// budget. Times are monotonic nanoseconds.

class TokenBucket(perSec: Long, burst: Long, private var last: Long) {
    private val capacity = maxOf(burst, 1).toDouble()
    private val refillPerSec = maxOf(perSec, 1).toDouble()
    private var tokens = capacity

    /** Takes [n] tokens if available. */
    fun tryTake(n: Long, now: Long): Boolean {
        val elapsed = maxOf(0L, now - last) / 1e9
        last = now
        tokens = minOf(tokens + elapsed * refillPerSec, capacity)
        if (tokens >= n) {
            tokens -= n
            return true
        }
        return false
    }
}

class RateLimits {
    private val buckets = HashMap<ClientName, TokenBucket>()

    /** Takes [n] tokens from [client]'s bucket (created full on first use). */
    fun check(client: ClientName, perSec: Long, burst: Long, n: Long = 1, now: Long = System.nanoTime()): Boolean =
        synchronized(buckets) { buckets.getOrPut(client) { TokenBucket(perSec, burst, now) }.tryTake(n, now) }
}
