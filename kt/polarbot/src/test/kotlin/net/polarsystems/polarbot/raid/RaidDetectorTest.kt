package net.polarsystems.polarbot.raid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val G = 10L

class RaidDetectorTest {
    private var now = 1_000_000L
    private val detector = RaidDetector { now }

    private fun join(young: Boolean = false, threshold: Int = 10, window: Int = 60, guild: Long = G) = detector.onJoin(guild, young, threshold, window)

    @Test
    fun aBusyButNormalHourNeverAlerts() {
        // 9 joins per minute, evenly spread, for an hour, threshold 10 within 60 s.
        var alerts = 0
        repeat(9 * 60) {
            now += 60_000L / 9 + 1
            if (join() != null) alerts++
        }
        assertEquals(0, alerts)
    }

    @Test
    fun aBusyHourWithBurstsJustUnderTheThresholdNeverAlerts() {
        var alerts = 0
        repeat(30) { minute ->
            // 9 joins in the first seconds of every minute, then silence.
            repeat(9) { now += 500; if (join() != null) alerts++ }
            now += 60_000L - 9 * 500
        }
        assertEquals(0, alerts)
    }

    @Test
    fun aBurstAlertsExactlyOnceNotOncePerJoin() {
        var waves = 0
        var last: Detection? = null
        repeat(60) {
            now += 200
            join()?.let { waves++; last = it }
        }
        assertEquals(1, waves)
        assertEquals(10, last!!.joins)
    }

    @Test
    fun joinsSpreadOverMoreThanTheWindowDoNotCount() {
        repeat(60) { now += 7_000; assertNull(join()) } // 8.5 per minute
    }

    @Test
    fun theThresholdAndWindowAreExact() {
        // 10 joins 6 s apart: ages 0..54 s, all inside 60 s => alert on the tenth.
        repeat(9) { now += 6_000; assertNull(join()) }
        now += 6_000
        assertNotNull(join())
    }

    @Test
    fun aJoinExactlyOneWindowOldNoLongerCounts() {
        assertNull(join(threshold = 3))
        now += 30_000
        assertNull(join(threshold = 3))
        now += 30_000 // the first join is now exactly 60 s old
        assertNull(join(threshold = 3), "the 60 s old join is outside the window")
    }

    @Test
    fun newAccountsCountDouble() {
        repeat(4) { now += 100; assertNull(join(young = true)) } // 8 points
        now += 100
        assertNotNull(join(young = true)) // 10 points from five joins
    }

    @Test
    fun mixedOldAndNewAccountsAddUp() {
        repeat(4) { now += 100; assertNull(join(young = true)) } // 8
        now += 100
        assertNull(join(young = false)) // 9
        now += 100
        assertEquals(6, join(young = false)?.joins) // 10; six members
    }

    @Test
    fun aQuietPeriodFollowsAWaveUntilRaidModeEnds() {
        repeat(10) { now += 100; join() }
        // The wave continues for minutes: still quiet.
        repeat(100) { now += 1_000; assertNull(join()) }
        detector.reset(G)
        repeat(9) { now += 100; assertNull(join()) }
        now += 100
        assertNotNull(join(), "a new wave after raid mode ended alerts again")
    }

    @Test
    fun withoutRaidModeTheQuietPeriodEndsAfterTheCooldown() {
        repeat(10) { now += 100; join() }
        now += ALERT_COOLDOWN_MS - 1_000
        assertNull(join())
        now += 2_000
        repeat(9) { now += 100; assertNull(join()) }
        now += 100
        assertNotNull(join())
    }

    @Test
    fun anActiveRaidIgnoresEveryJoin() {
        detector.markActive(G)
        repeat(500) { now += 10; assertNull(join()) }
        assertEquals(0, detector.tracked(G))
        detector.reset(G)
        repeat(9) { now += 10; assertNull(join()) }
        now += 10
        assertNotNull(join())
    }

    @Test
    fun guildsAreIndependent() {
        repeat(9) { now += 10; join(guild = 1); join(guild = 2) }
        now += 10
        assertNotNull(join(guild = 1))
        assertNotNull(join(guild = 2))
        repeat(20) { now += 10; assertNull(join(guild = 1)) }
        detector.markActive(2)
        now += 10
        assertNull(join(guild = 2))
    }

    @Test
    fun theWindowOfOneGuildIsBounded() {
        // A threshold nobody reaches inside 600 s: the deque must still not grow without bound.
        repeat(5_000) { now += 50; join(threshold = 100, window = 600) }
        assertTrue(detector.tracked(G) <= MAX_TRACKED_JOINS, "tracked ${detector.tracked(G)}")
    }

    @Test
    fun aThresholdOf100IsStillReachableWithTheBoundedWindow() {
        repeat(99) { now += 10; assertNull(join(threshold = 100, window = 600)) }
        now += 10
        assertEquals(100, join(threshold = 100, window = 600)?.joins)
    }

    @Test
    fun idleGuildsAreDropped() {
        for (g in 1L..300L) { now += 1; join(guild = g, threshold = 100) }
        assertEquals(300, detector.guildCount())
        now += 11 * 60_000
        repeat(300) { now += 1; join(guild = 1000, threshold = 100) } // triggers a sweep
        assertEquals(1, detector.guildCount(), "only the busy guild is left; the 300 idle ones were swept")
    }

    @Test
    fun anActiveGuildIsNotSweptAway() {
        detector.markActive(5)
        now += 11 * 60_000
        repeat(300) { now += 1; join(guild = 1000, threshold = 100) }
        now += 1
        assertNull(join(guild = 5), "still active after a sweep")
        assertEquals(0, detector.tracked(5))
    }

    @Test
    fun forgetDropsTheGuild() {
        join()
        detector.forget(G)
        assertEquals(0, detector.guildCount())
    }
}
