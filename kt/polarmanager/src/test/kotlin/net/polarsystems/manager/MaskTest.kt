package net.polarsystems.manager

import net.polarsystems.manager.games.mask
import net.polarsystems.manager.games.stripAnsi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class MaskTest {
    @Test
    fun keyValueSecretsLoseTheirValue() {
        assertEquals("login password=[hidden]", mask("login password=hunter2 ok"))
        assertEquals("API_KEY: [hidden]", mask("API_KEY: abc123"))
        assertEquals("api-key=[hidden]", mask("api-key=zzz"))
        assertEquals("""{"secret":[hidden]}""", mask("""{"secret":"a b c"}"""))
        assertEquals("token = [hidden]", mask("token = x"))
    }

    @Test
    fun discordTokenShapeAndAuthorizationAreHidden() {
        val tok = "MTA0NTY3ODkwMTIzNDU2Nzg5MA.GxYzAb." + "a".repeat(27)
        assertEquals("bot [hidden] connected", mask("bot $tok connected"))
        assertEquals("Authorization: [hidden]", mask("Authorization: Bearer abcdef"))
        assertEquals("authorization:[hidden]", mask("authorization:Basic Zm9v"))
    }

    @Test
    fun ordinaryLinesAreUntouched() {
        for (l in listOf("[12:00:00] Steve joined the game", "Done (3.2s)! For help, type \"help\"", "version 1.2.3", "")) assertEquals(l, mask(l))
        assertFalse("hunter2" in mask("password=hunter2"))
    }

    @Test
    fun moreFormsAreHidden() {
        assertEquals("Authorization=[hidden]", mask("Authorization=Bearer abc.def"))
        assertEquals("""{"Authorization":[hidden]}""", mask("""{"Authorization":"Bearer abc def"}"""))
        assertEquals("sent Bearer [hidden] now", mask("sent Bearer abcdef123456 now"))
        assertEquals("Basic [hidden]", mask("Basic Zm9vOmJhcmJheg=="))
        for (k in listOf("bearer", "auth", "credential", "session", "cookie")) assertEquals("$k=[hidden]", mask("$k=value and more"), k)
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc-DEF_123"
        assertEquals("jwt [hidden] end", mask("jwt $jwt end"))
        assertEquals("password=[hidden]", mask("password=two words and more"))
    }

    @Test
    fun ansiCodesCannotHideASecret() {
        assertEquals("password: [hidden]", mask(stripAnsi("\u001B[1mpassword\u001B[0m: hunter2")))
        assertEquals("ab", stripAnsi("a\u001B[38;5;9m\u001B[?25lb\u001B"))
    }

    @Test
    fun maskingTwiceChangesNothing() {
        val tok = "MTA0NTY3ODkwMTIzNDU2Nzg5MA.GxYzAb." + "a".repeat(27)
        for (l in listOf("password=x y", """{"secret":"a b","user":"u"}""", "Bearer abcdef123456 tail", "Authorization: Basic Zm9v", "t $tok t", "eyJa.bc.de rest")) {
            val once = mask(l)
            assertEquals(once, mask(once), l)
        }
        assertEquals("""{"secret":[hidden],"user":"u"}""", mask(mask("""{"secret":"a b","user":"u"}""")))
    }
}
