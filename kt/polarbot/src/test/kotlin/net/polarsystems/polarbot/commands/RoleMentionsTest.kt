package net.polarsystems.polarbot.commands

import kotlin.test.Test
import kotlin.test.assertEquals

class RoleMentionsTest {
    @Test
    fun roleMentionsAreDistinctIds() {
        assertEquals(2, distinctRoleMentions("<@&5> <@&5> <@&6> <@7> <@&x> <@&"))
        assertEquals(1, distinctRoleMentions("<@&005> <@&5>"))
        assertEquals(0, distinctRoleMentions("hello"))
    }
}
