package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.Permission
import kotlin.test.Test
import kotlin.test.assertEquals

class ThreadAccessTest {
    private val read = setOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY)

    @Test
    fun truthTable() {
        // Public thread / regular channel: the parent's permissions decide.
        assertEquals(true, canReadThread(11, read, null))
        assertEquals(true, canReadThread(-1, read, null))
        assertEquals(false, canReadThread(11, setOf(Permission.VIEW_CHANNEL), null))
        assertEquals(false, canReadThread(PRIVATE_THREAD, emptySet(), true))
        // Private thread: needs MANAGE_THREADS or verified membership.
        assertEquals(false, canReadThread(PRIVATE_THREAD, read, null))
        assertEquals(false, canReadThread(PRIVATE_THREAD, read, false))
        assertEquals(true, canReadThread(PRIVATE_THREAD, read, true))
        assertEquals(true, canReadThread(PRIVATE_THREAD, read + Permission.MANAGE_THREADS, null))
    }
}
