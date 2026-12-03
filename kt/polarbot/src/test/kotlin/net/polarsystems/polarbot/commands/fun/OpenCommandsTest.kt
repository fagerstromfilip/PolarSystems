package net.polarsystems.polarbot.commands.`fun`

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import kotlin.test.Test
import kotlin.test.assertTrue

class OpenCommandsTest {
    private val tr = Translator()

    /** The reply builders take no guild and no member: only the caller's id and the options. */
    @Test
    fun openCommandsWorkWithoutGuildOrMember() {
        val text = mapOf("question" to "will it rain", "dice" to "2d6", "options" to "a, b, c", "thing" to "pizza", "text" to "hello world")
        val users = mapOf("first" to 2L, "second" to 3L, "user" to 4L)
        for (name in NAMES - "ping") {
            val reply = funReply(tr, Locale.EN, name, caller = 1L, botId = 99L, args = FunArgs(text, users))
            assertTrue(!reply.isNullOrBlank(), "$name gave '$reply'")
            assertTrue(!reply.contains("{"), "$name has an unfilled placeable: $reply")
        }
        // Without options too (the optional ones).
        for (name in listOf("coinflip", "roll", "advice", "nothing", "explode", "sus", "iq")) {
            val reply = funReply(tr, Locale.EN, name, 1L, 99L, FunArgs())
            assertTrue(!reply.isNullOrBlank(), name)
        }
    }
}
