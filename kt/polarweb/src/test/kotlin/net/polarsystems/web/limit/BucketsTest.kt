package net.polarsystems.web.limit

import kotlin.test.Test
import kotlin.test.assertEquals

private val G = ActionClass.GENERAL

class BucketsTest {
    private var now = 1_000_000L
    private val rule = Rule(3, 6.0) // one token per 10 s

    @Test fun `limited after capacity and refills over time`() {
        val b = Buckets({ now })
        repeat(3) { assertEquals(Decision.Allowed, b.take(G, "k", rule)) }
        assertEquals(Decision.Limited(10), b.take(G, "k", rule))
        now += 5_000
        assertEquals(Decision.Limited(5), b.take(G, "k", rule))
        now += 5_000
        assertEquals(Decision.Allowed, b.take(G, "k", rule))
        assertEquals(Decision.Limited(10), b.take(G, "k", rule))
        now += 10_000_000 // never above capacity
        repeat(3) { assertEquals(Decision.Allowed, b.take(G, "k", rule)) }
        assertEquals(Decision.Limited(10), b.take(G, "k", rule))
    }

    @Test fun `keys are independent`() {
        val b = Buckets({ now })
        repeat(3) { b.take(G, "a", rule) }
        assertEquals(Decision.Allowed, b.take(G, "b", rule))
    }

    @Test fun `each action class has its own map`() {
        val b = Buckets({ now }, maxKeys = 2)
        val one = Rule(1, 0.001)
        assertEquals(Decision.Allowed, b.take(ActionClass.SIGNIN, "a", one))
        repeat(5) { b.take(ActionClass.GENERAL, "flood$it", one) } // would evict "a" from a shared map
        assertEquals(Decision.Limited(60_000), b.take(ActionClass.SIGNIN, "a", one))
    }

    @Test fun `a zero refill rule retries after at most a day`() {
        val b = Buckets({ now })
        val none = Rule(1, 0.0)
        b.take(G, "k", none)
        assertEquals(Decision.Limited(86_400), b.take(G, "k", none))
        val slow = Rule(1, 0.0001)
        b.take(G, "s", slow)
        assertEquals(Decision.Limited(86_400), b.take(G, "s", slow))
    }

    @Test fun `with maxKeys 3 a 4th key evicts the least recently used`() {
        val b = Buckets({ now }, maxKeys = 3)
        val one = Rule(1, 0.001)
        listOf("a", "b", "c").forEach { assertEquals(Decision.Allowed, b.take(G, it, one)) }
        b.take(G, "a", one) // a is now most recent; b is the oldest
        assertEquals(Decision.Allowed, b.take(G, "d", one)) // evicts b
        assertEquals(Decision.Allowed, b.take(G, "b", one)) // b starts fresh
        assertEquals(Decision.Limited(60_000), b.take(G, "a", one)) // a survived (it was recent)
    }
}
