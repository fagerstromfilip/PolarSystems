package net.polarsystems.polarbot.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MessageCacheTest {
    private fun msg(id: Long, channel: Long = 20, guild: Long = 10, content: String = "text $id") =
        CachedMessage(id, channel, guild, 30, content, emptyList())

    @Test
    fun defaultsAreTheRulingBounds() {
        assertEquals(200, MESSAGE_CACHE_PER_CHANNEL)
        assertEquals(50_000, MESSAGE_CACHE_TOTAL)
    }

    @Test
    fun keepsTheNewest200PerChannel() {
        val c = MessageCache()
        for (i in 1L..250L) c.put(msg(i))
        assertEquals(200, c.size)
        assertNull(c.get(50))
        assertNotNull(c.get(51))
        assertNotNull(c.get(250))
        // Another channel has its own 200.
        for (i in 1001L..1100L) c.put(msg(i, channel = 21))
        assertEquals(300, c.size)
        assertNotNull(c.get(51))
    }

    @Test
    fun totalBoundEvictsTheOldestEntryOverall() {
        val c = MessageCache(perChannel = 10, total = 25)
        // Three channels of 10 each, interleaved by age: ids 1.. in order of arrival.
        var id = 0L
        for (round in 1..10) for (ch in 20L..22L) c.put(msg(++id, channel = ch))
        assertEquals(25, c.size)
        // The 5 oldest (ids 1..5) are gone, whichever channel they were in.
        for (i in 1L..5L) assertNull(c.get(i), "id $i")
        for (i in 6L..30L) assertNotNull(c.get(i), "id $i")
        // Evicted ones also left their channel's list: the channel can still fill up to its own bound.
        for (i in 100L..120L) c.put(msg(i, channel = 20))
        assertEquals(25, c.size)
    }

    @Test
    fun anEditReplacesTheTextAndKeepsTheAge() {
        val c = MessageCache(perChannel = 2, total = 10)
        c.put(msg(1))
        c.put(msg(2))
        c.put(msg(1, content = "edited"))
        assertEquals(2, c.size)
        assertEquals("edited", c.get(1)?.content)
        c.put(msg(3))
        assertNull(c.get(1), "an edit does not make a message newer")
        assertNotNull(c.get(2))
    }

    @Test
    fun removalOnDeleteChannelAndGuild() {
        val c = MessageCache()
        c.put(msg(1)); c.put(msg(2)); c.put(msg(3, channel = 21)); c.put(msg(4, channel = 22, guild = 11))
        assertEquals("text 1", c.remove(1)?.content)
        assertNull(c.remove(1))
        assertNull(c.get(1))
        c.removeAll(listOf(2, 99))
        assertNull(c.get(2))
        c.removeChannel(21)
        assertNull(c.get(3))
        assertEquals(1, c.size)
        c.put(msg(5, channel = 23, guild = 10))
        c.removeGuild(10)
        assertNull(c.get(5))
        assertNotNull(c.get(4), "another guild stays")
        c.removeGuild(11)
        assertEquals(0, c.size)
    }

    @Test
    fun removedMessagesFreeTheirChannelSlots() {
        val c = MessageCache(perChannel = 2, total = 10)
        c.put(msg(1)); c.put(msg(2))
        c.remove(1)
        c.put(msg(3))
        assertNotNull(c.get(2))
        assertNotNull(c.get(3))
    }
}
