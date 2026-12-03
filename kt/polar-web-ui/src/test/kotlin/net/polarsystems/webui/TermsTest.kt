package net.polarsystems.webui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TermsTest {
    private val rules = Terms.load(
        """
        # Terms

        ```
        banned: \b(log ?in|login)\b -> use: sign in
        ```

        ```
        banned: \bguild\b -> use: Discord server
        ```
        """.trimIndent(),
    )

    @Test
    fun `finds a banned term and names the replacement`() {
        val v = Terms.check(rules, "web-common.ftl", "line one\nLog in to continue")
        assertEquals(1, v.size)
        assertEquals(TermViolation("web-common.ftl", 2, "Log in", "sign in"), v[0])
    }

    @Test
    fun `ignores code spans and urls`() {
        val text = "Use `guild_id` here, see https://x/login for more."
        assertTrue(Terms.check(rules, "a.md", text).isEmpty())
    }

    @Test
    fun `load fails on a malformed rule line`() {
        assertFailsWith<IllegalArgumentException> { Terms.load("```\nbanned: \\bguild\\b\n```") }
        assertFailsWith<IllegalArgumentException> { Terms.load("```\nbanned: ( -> use: x\n```") }
    }
}
