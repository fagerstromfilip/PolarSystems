package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScoreTest {
    private fun sig(kind: SignalKind, weight: Float) =
        Signal(kind, weight, Reason("scan-reason-test", emptyList()))

    @Test
    fun noSignalsIsThePrior() {
        // sigmoid(-4) = 1.8 %.
        assertEquals(2, fuse(emptyList()))
    }

    @Test
    fun weightsAddInLogOdds() {
        assertEquals(50, fuse(listOf(sig(SignalKind.ScamPhrase, 4.0f))))
        assertEquals(50, fuse(listOf(sig(SignalKind.ScamPhrase, 2.0f), sig(SignalKind.MaskedLink, 2.0f))))
        // sigmoid(2.2) = 90.0 %, sigmoid(0.41) = 60.1 %.
        assertEquals(90, fuse(listOf(sig(SignalKind.LookalikeDomain, 6.2f))))
        assertEquals(60, fuse(listOf(sig(SignalKind.LookalikeDomain, 4.41f))))
        assertEquals(100, fuse(listOf(sig(SignalKind.LookalikeDomain, 40.0f))))
    }

    @Test
    fun negativeWeightsLowerTheScore() {
        assertTrue(fuse(listOf(sig(SignalKind.AllowlistedDomain, -3.0f))) < fuse(emptyList()))
        assertEquals(0, fuse(listOf(sig(SignalKind.AllowlistedDomain, -40.0f))))
    }

    @Test
    fun floors() {
        assertEquals(90, fuse(listOf(sig(SignalKind.ThreatListDomain, 0.0f))))
        assertEquals(90, fuse(listOf(sig(SignalKind.GuildBlockedDomain, 0.0f))))
        assertEquals(97, fuse(listOf(sig(SignalKind.HackedAccountBurst, 0.0f))))
        // A floor never lowers a higher score, and an allowlist weight cannot undo it.
        assertEquals(100, fuse(listOf(sig(SignalKind.ThreatListDomain, 7.0f), sig(SignalKind.ScamPhrase, 3.0f))))
        assertEquals(
            90,
            fuse(listOf(sig(SignalKind.GuildBlockedDomain, 6.0f), sig(SignalKind.AllowlistedDomain, -30.0f))),
        )
        assertEquals(
            97,
            fuse(listOf(sig(SignalKind.AllowlistedDomain, -30.0f), sig(SignalKind.HackedAccountBurst, 5.0f))),
        )
    }

    @Test
    fun criticalFloorAndAdultNeverScores() {
        assertEquals(90, fuse(listOf(sig(SignalKind.CriticalPhrase, 3.0f))))
        assertEquals(99, fuse(listOf(sig(SignalKind.CriticalPhrase, 9.0f))))
        // An adult-site link is not scam evidence, whatever weight it carries.
        assertEquals(fuse(emptyList()), fuse(listOf(sig(SignalKind.AdultDomain, 0.0f))))
        assertEquals(fuse(emptyList()), fuse(listOf(sig(SignalKind.AdultDomain, 50.0f))))
        assertEquals(
            fuse(listOf(sig(SignalKind.ScamPhrase, 3.0f))),
            fuse(listOf(sig(SignalKind.AdultDomain, 50.0f), sig(SignalKind.ScamPhrase, 3.0f))),
        )
    }

    @Test
    fun nonFiniteWeightsIgnored() {
        assertEquals(2, fuse(listOf(sig(SignalKind.ScamPhrase, Float.NaN))))
        assertEquals(2, fuse(listOf(sig(SignalKind.ScamPhrase, Float.POSITIVE_INFINITY))))
        assertEquals(2, fuse(listOf(sig(SignalKind.Flood, Float.NEGATIVE_INFINITY))))
    }
}
