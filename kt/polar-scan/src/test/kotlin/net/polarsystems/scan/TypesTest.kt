package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals

class TypesTest {
    @Test
    fun kindsKeepRustOrderAndNames() {
        // Rust's 25 variants in Rust's order, then the 0.5.0 additions.
        assertEquals(26, SignalKind.ALL.size)
        assertEquals("threat-list", SignalKind.ALL.first().kindId)
        assertEquals("adult-domain", SignalKind.ALL[24].kindId)
        assertEquals("custom-phrase", SignalKind.ALL.last().kindId)
        assertEquals(SignalKind.ALL.size, SignalKind.ALL.map { it.kindId }.toSet().size)
    }

    @Test
    fun signalWeightBitsAreRawFloatBits() {
        val s = Signal(SignalKind.Flood, -3.0f, Reason("k", emptyList()))
        assertEquals((-3.0f).toRawBits().toLong() and 0xFFFFFFFFL, s.weightBits)
    }
}
