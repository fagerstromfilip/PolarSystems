package net.polarsystems.polarbot.commands.`fun`

import net.polarsystems.i18n.Translator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PingTest {
    @Test
    fun moodsEscalateAndTheEggComesAt100() {
        val order = listOf(Mood.Calm, Mood.Meh, Mood.Annoyed, Mood.Angry, Mood.Sad, Mood.Done, Mood.Egg)
        val seen = mutableListOf<Mood>()
        for (n in 1..EGG_AT) {
            val m = Mood.forCount(n)
            if (seen.lastOrNull() != m) seen += m
        }
        assertEquals(order, seen)
        assertEquals(Mood.Done, Mood.forCount(EGG_AT - 1))
    }

    @Test
    fun theCounterUsesASlidingWindowAndResetsAtTheEgg() {
        val c = PingCounter()
        val (a, b) = 1L to 2L
        val t = 1_000_000L
        for (i in 1 until EGG_AT) assertEquals(i, c.hit(a, t + i * 1000L))
        assertEquals(1, c.hit(b, t), "per user")
        assertEquals(EGG_AT, c.hit(a, t + 200_000L))
        assertEquals(1, c.hit(a, t + 201_000L), "starts over after the egg")
        // Old pings fall out of the window.
        val d = PingCounter()
        for (i in 0 until 50) d.hit(a, t + i * 1000L)
        assertEquals(20, d.hit(a, t + WINDOW_MS + 30_000L))
    }

    @Test
    fun theCounterForgetsUsersAtTheCap() {
        val c = PingCounter()
        for (u in 1L..10_000L) c.hit(u, 0)
        assertEquals(1, c.hit(20_000L, 1), "a new user is accepted at the cap")
        assertEquals(1, c.hit(1L, 2), "the oldest were forgotten")
    }

    @Test
    fun gatewayLagFromTheSnowflake() {
        val id = 1000L shl 22 // created at the Discord epoch + 1000 ms
        assertEquals(250L, gatewayLagMs(id, DISCORD_EPOCH_MS + 1250))
        assertNull(gatewayLagMs(id, DISCORD_EPOCH_MS + 500), "clock behind")
        assertNull(gatewayLagMs(id, DISCORD_EPOCH_MS + 120_000), "absurd")
    }

    @Test
    fun moodTextsAndHintExist() {
        val tr = Translator()
        for (key in listOf("ping-hint", "ping-egg", "ping-latency")) assertTrue(tr.has(key), key)
    }
}
