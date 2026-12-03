package net.polarsystems.manager

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HelpTest {
    @Test
    fun everyTopicRendersFromTheManualAsPlainText() {
        for (t in HELP_TOPICS) {
            val text = helpText(t)!!
            assertTrue(text.isNotBlank() && "guide missing" !in text, t)
            assertTrue(text.lines().none { it.startsWith("|") || it.startsWith("#") || "](" in it || "`" in it }, t)
        }
        assertTrue("Server owner guide" in manualText() && "Player guide" in manualText())
    }

    @Test
    fun listsTopicsAndRejectsUnknown() {
        assertTrue(HELP_TOPICS.all { it in helpText(null)!! })
        assertNull(helpText("nope"))
        assertEquals("a: b", plainText("| a | b |\n|---|---|"))
    }
}
