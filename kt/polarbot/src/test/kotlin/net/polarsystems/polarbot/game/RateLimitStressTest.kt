package net.polarsystems.polarbot.game

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The limiter is shared by every server's event queue: hammer it from many threads (also past the 1000-key sweep). */
class RateLimitStressTest {
    @Test
    fun manyThreadsNeverFailAndNeverExceedTheLimit() {
        val limit = RateLimit(5, 60_000) { System.currentTimeMillis() }
        val pool = Executors.newFixedThreadPool(8)
        val errors = AtomicInteger()
        val allowedOnSharedKey = AtomicInteger()
        repeat(8) { t ->
            pool.execute {
                try {
                    repeat(3000) { i ->
                        limit.allow((t * 100_000 + i).toLong())
                        if (limit.allow(-1)) allowedOnSharedKey.incrementAndGet()
                    }
                } catch (e: Throwable) { errors.incrementAndGet() }
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
        assertEquals(0, errors.get())
        assertEquals(5, allowedOnSharedKey.get())
    }
}
