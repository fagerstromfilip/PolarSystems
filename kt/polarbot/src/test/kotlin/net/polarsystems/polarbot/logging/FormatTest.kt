package net.polarsystems.polarbot.logging

import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.polarbot.moderation.EMBED_FIELD_MAX
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [s] with every code block and inline code span removed; fails on an unclosed span. */
internal fun outsideCode(s: String): String {
    val out = StringBuilder()
    var rest = s
    while (true) {
        val start = rest.indexOf('`')
        if (start < 0) {
            out.append(rest)
            return out.toString()
        }
        out.append(rest, 0, start)
        val fence = if (rest.startsWith("```", start)) "```" else "`"
        val after = rest.substring(start + fence.length)
        val end = after.indexOf(fence)
        check(end >= 0) { "unclosed code span in $s" }
        rest = after.substring(end + fence.length)
    }
}

/** Every text an embed shows. */
internal fun texts(e: MessageEmbed): List<String> = buildList {
    add(e.title.orEmpty())
    add(e.description.orEmpty())
    for (f in e.fields) {
        add(f.name.orEmpty())
        add(f.value.orEmpty())
    }
    add(e.footer?.text.orEmpty())
}

private fun cpLen(s: String) = s.codePointCount(0, s.length)

/** Mentions the sample events carry as ids (see [samples]). */
private val CARRIED = Regex("""<@\d+>|<@&\d+>|<#\d+>|<t:\d+:[fR]>""")

/** The limits and containment checks of Rust `embeds_within_limits_and_no_mentions`, for one embed. */
internal fun assertEmbedSafe(e: MessageEmbed, what: String, listLen: Int) {
    // Exactly the mentions the sample events contribute (see [samples]); anything else outside code is a leak.
    val carried = setOf("<@300>", "<@400>", "<#100>", "<#101>", "<#102>", "<t:1900000000:f>", "<t:1600000000:R>") +
        (1..listLen).map { "<@&$it>" }
    // Discord limits, with room for at least two embeds per message.
    assertTrue(embedChars(e) <= EVENT_EMBED_MAX, "$what: ${embedChars(e)}")
    val title = e.title.orEmpty()
    assertTrue(title.isNotEmpty() && cpLen(title) <= TITLE_MAX, what)
    assertFalse(title.startsWith("log-"), "untranslated $title")
    assertTrue(e.description?.let { cpLen(it) <= 4096 } ?: true, what)
    assertTrue(e.fields.size <= FIELDS_MAX, what)
    for (f in e.fields) {
        val name = f.name.orEmpty()
        val value = f.value.orEmpty()
        assertTrue(name.isNotEmpty() && cpLen(name) <= FIELD_NAME_MAX, what)
        assertFalse(name.startsWith("log-"), "untranslated $name")
        assertTrue(value.isNotEmpty() && cpLen(value) <= EMBED_FIELD_MAX, what)
    }
    // User text never escapes code: no mass mention, no role/user mention that the event did not carry as an id,
    // every span closed.
    for (s in texts(e)) {
        val plain = outsideCode(s)
        assertFalse(plain.contains("@everyone"), "$what: $s")
        assertFalse(plain.contains("@here"), "$what: $s")
        assertFalse(plain.contains("<@99999>"), "$what: $s")
        assertFalse(plain.contains("<@&99998>"), "$what: $s")
        assertFalse(plain.contains("**bold**"), "$what: $s")
        for (m in CARRIED.findAll(plain)) {
            assertTrue(m.value in carried, "$what: foreign mention ${m.value} in $s")
        }
    }
    assertNull(e.url)
    assertNull(e.image)
    assertNull(e.thumbnail)
}

class FormatTest {
    @Test
    fun embedsWithinLimitsAndNoMentions() {
        // Mention ids that no sample event carries.
        val hostile = "@everyone @here <@99999> <@&99998> <#3> ``` `x` ]( **bold** \u0000 "
        val inputs = listOf(
            "",
            "short",
            hostile,
            hostile.repeat(200),
            "å".repeat(10_000),
            "👨‍👩‍👧‍👦".repeat(3000),
            "😀".repeat(5000), // astral: 1 code point is 2 UTF-16 units, JDA's EmbedBuilder would throw
            "`".repeat(5000),
        )
        for (text in inputs) {
            for (listLen in listOf(0, 1, 300)) {
                for (event in samples(text, listLen)) {
                    assertEmbedSafe(toEmbed(event), event.toString().take(80), listLen)
                }
            }
        }
    }

    @Test
    fun editShowsBeforeAndAfter() {
        val e = toEmbed(LogEvent.MessageEdit(1, 2, null, null, "new `text`"))
        assertEquals(logT("log-not-cached"), e.fields.first { it.name == "Before" }.value)
        assertEquals("```\nnew \u02CBtext\u02CB\n```", e.fields.first { it.name == "After" }.value)
        assertEquals(colourOfLevel(6), e.colorRaw and 0xFFFFFF)
        assertEquals(0x1E88E5, colourOfLevel(6))
    }

    @Test
    fun truncationKeepsCodeBlocksClosed() {
        val b = codeBlock("ä".repeat(5000), EMBED_FIELD_MAX)
        assertEquals(EMBED_FIELD_MAX, cpLen(b))
        assertTrue(b.startsWith("```\n") && b.endsWith("…\n```"))
        val i = inlineCode("x\n".repeat(500))
        assertEquals(INLINE_MAX, cpLen(i))
        assertFalse(i.contains('\n'))
        assertEquals(logT("log-empty"), codeBlock("  ", 100))
        assertEquals(logT("log-empty"), inlineCode(""))
        // Astral text is cut by code points (Rust), so the fence still closes.
        val astral = codeBlock("😀".repeat(2000), EMBED_FIELD_MAX)
        assertEquals(EMBED_FIELD_MAX, cpLen(astral))
        assertTrue(astral.startsWith("```\n") && astral.endsWith("…\n```"), astral)
    }

    @Test
    fun joinLimitedKeepsWholeItems() {
        val s = joinLimited((0 until 1000).map { "<@&$it>" }, 100)
        assertTrue(cpLen(s) <= 100, s)
        assertTrue(s.endsWith(", …"))
        assertTrue(s.split(", ").all { it == "…" || (it.startsWith("<@&") && it.endsWith(">")) })
        assertEquals("a", joinLimited(listOf("a"), 100))
        assertEquals("…", joinLimited(listOf("abcdef"), 4))
    }

    @Test
    fun packRespectsCountAndSize() {
        val small = toEmbed(LogEvent.Gateway("X"))
        var packed = pack(List(25) { small })
        assertEquals(listOf(10, 10, 5), packed.map { it.size })
        val big = toEmbed(LogEvent.MessageEdit(1, 2, 3, "b".repeat(5000), "a".repeat(5000)))
        assertTrue(embedChars(big) > 2000)
        packed = pack(listOf(big, small, big, big, small))
        for (msg in packed) {
            assertTrue(msg.size <= MESSAGE_EMBEDS_MAX)
            assertTrue(msg.sumOf(::embedChars) <= MESSAGE_EMBEDS_TOTAL_MAX)
        }
        assertEquals(5, packed.sumOf { it.size })
        assertTrue(pack(emptyList()).isEmpty())
    }

    @Test
    fun noAuthorAndNoTimestamp() {
        for (e in samples("x", 1)) {
            val m = toEmbed(e)
            assertNull(m.author)
            assertNull(m.timestamp)
            assertNotNull(m.footer)
        }
    }

    /** Review Focus 2: random hostile text never escapes code, never pings, never throws, packs within limits. */
    @Test
    fun hostileTextProperty() {
        val fragments = listOf(
            "`", "``", "```", "\n```\n", "@everyone", "@here", "<@99999>", "<@&99998>", "<#3>", "**bold**",
            "[x](http://e.com)", "\n", "\r\n", "\u0000", "\u202E", "\u200B", " ", "   ", "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00",
            "x", "ä", "…", "\u02CB", "||spoiler||", "> quote", "# head", "<t:5:R>", "<@77777>", "<@&77776>", "<#7777>", "<t:1900000000:f>",
        )
        val rnd = Random(0x10C5)
        repeat(300) { iter ->
            val parts = rnd.nextInt(0, 400)
            val text = buildString {
                repeat(parts) {
                    val f = fragments[rnd.nextInt(fragments.size)]
                    append(if (rnd.nextInt(40) == 0) f.repeat(rnd.nextInt(1, 300)) else f)
                }
            }
            val listLen = intArrayOf(0, 1, 5, 60)[rnd.nextInt(4)]
            val embeds = ArrayList<MessageEmbed>()
            for (event in samples(text, listLen)) {
                val e = toEmbed(event) // must not throw
                assertEmbedSafe(e, "iter $iter ${event::class.simpleName}", listLen)
                embeds += e
            }
            val packed = pack(embeds)
            assertEquals(embeds.size, packed.sumOf { it.size })
            for (msg in packed) {
                assertTrue(msg.size in 1..MESSAGE_EMBEDS_MAX)
                assertTrue(msg.sumOf(::embedChars) <= MESSAGE_EMBEDS_TOTAL_MAX, "iter $iter")
            }
        }
    }
}
