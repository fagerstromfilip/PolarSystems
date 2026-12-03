package net.polarsystems.web.limit

enum class ActionClass { SIGNIN, SIGNUP, EMAIL_SEND, CODE_VERIFY, STEP_UP, GENERAL }

data class Rule(val capacity: Int, val refillPerMinute: Double)

sealed interface Decision {
    data object Allowed : Decision
    data class Limited(val retryAfterSecs: Long) : Decision
}

/** Longest retry hint ever returned: one day. */
const val MAX_RETRY_SECS = 86_400L

/**
 * In-memory token buckets keyed by string. Each [ActionClass] has its own map bounded to [maxKeys] with
 * least-recently-used eviction, so a flood in one class cannot evict the keys of another. [clock] is unix ms.
 */
class Buckets(private val clock: () -> Long, private val maxKeys: Int = 100_000) {
    private class State(var tokens: Double, var at: Long)

    private val maps = ActionClass.entries.associateWith {
        object : LinkedHashMap<String, State>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, State>) = size > maxKeys
        }
    }

    fun take(cls: ActionClass, key: String, rule: Rule): Decision {
        val map = maps.getValue(cls)
        return synchronized(map) { take(map, key, rule) }
    }

    /** Gives back one token taken earlier (a mail that failed to send), never above the capacity. */
    fun refund(cls: ActionClass, key: String, rule: Rule) {
        val map = maps.getValue(cls)
        synchronized(map) { map[key]?.let { it.tokens = minOf(rule.capacity.toDouble(), it.tokens + 1.0) } }
    }

    private fun take(map: MutableMap<String, State>, key: String, rule: Rule): Decision {
        val now = clock()
        val s = map.getOrPut(key) { State(rule.capacity.toDouble(), now) }
        s.tokens = minOf(rule.capacity.toDouble(), s.tokens + maxOf(0L, now - s.at) / 60_000.0 * rule.refillPerMinute)
        s.at = now
        return if (s.tokens >= 1.0) {
            s.tokens -= 1.0
            Decision.Allowed
        } else if (rule.refillPerMinute <= 0.0) {
            Decision.Limited(MAX_RETRY_SECS)
        } else {
            Decision.Limited(minOf(MAX_RETRY_SECS, maxOf(1L, Math.ceil((1.0 - s.tokens) / rule.refillPerMinute * 60.0).toLong())))
        }
    }
}
