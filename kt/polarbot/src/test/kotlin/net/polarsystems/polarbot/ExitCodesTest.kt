package net.polarsystems.polarbot

import ch.qos.logback.classic.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExitCodesTest {
    @Test
    fun fatalCloseCodesExit78() {
        assertEquals(78, exitStatusFor(4014))
        assertEquals(78, exitStatusFor(4004))
        for (code in 4010..4014) assertEquals(78, exitStatusFor(code), "$code")
        assertEquals(1, exitStatusFor(4000))
        assertEquals(1, exitStatusFor(4009))
        assertEquals(1, exitStatusFor(1000))
        assertEquals(1, exitStatusFor(null))
    }

    @Test
    fun fatalCloseMessages() {
        val intents = fatalCloseMessage(4014)
        for (needle in listOf("4014", "SERVER MEMBERS INTENT", "PRESENCE INTENT", "MESSAGE CONTENT INTENT",
            "https://discord.com/developers/applications")) {
            assertTrue(needle in intents, needle)
        }
        assertTrue(intents.startsWith("Discord refused the gateway intents (close code 4014): enable the privileged "))
        assertEquals("Discord closed the gateway with fatal close code 4004", fatalCloseMessage(4004))
    }

    @Test
    fun logLevelFollowsTracingFilters() {
        assertEquals(Level.INFO, rootLogLevel("info"))
        assertEquals(Level.DEBUG, rootLogLevel("debug"))
        assertEquals(Level.DEBUG, rootLogLevel("polarbot=debug,debug"))
        assertEquals(Level.INFO, rootLogLevel("polarbot=debug,info"))
        assertEquals(Level.WARN, rootLogLevel("info, warn"))
        assertEquals(Level.WARN, rootLogLevel("WARN"))
        assertEquals(Level.TRACE, rootLogLevel("trace"))
        assertEquals(Level.ERROR, rootLogLevel("error"))
        assertEquals(Level.OFF, rootLogLevel("off"))
        // Unparseable or without a bare level: info, like Rust's fallback.
        assertEquals(Level.INFO, rootLogLevel("loud"))
        assertEquals(Level.INFO, rootLogLevel(""))
        assertEquals(Level.INFO, rootLogLevel("polarbot=debug"))
        assertEquals(Level.INFO, rootLogLevel("info,[bad"))
    }
}
