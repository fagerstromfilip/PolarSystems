package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PatternsTest {
    private fun words(s: String) = Words(s)

    @Test
    fun everyPatternParses() {
        assertEquals(CRITICAL_SRC.size, CRITICAL.size)
        assertEquals(DISCUSSION_SRC.size, DISCUSSION.size)
        assertEquals(6, FUNNEL.size)
        assertNull(Pattern.parse(""))
        assertNull(Pattern.parse("a (b|"))
        assertNull(Pattern.parse("a ~x b"))
        assertNull(Pattern.parse("a ~3"))
        assertNull(Pattern.parse("(a||b)"))
    }

    @Test
    fun gapsAndAlternatives() {
        val p = assertNotNull(Pattern.parse("add my friend ~2 (discord staff|mod) ~2 unban"))
        assertTrue(p.isMatch(words("pls add my friend he is discord staff he can unban")))
        assertTrue(p.isMatch(words("add my friend mod unban")))
        assertFalse(p.isMatch(words("add my friend he really is discord staff unban")))
        assertFalse(p.isMatch(words("add my friend discord staff can maybe really unban")))
        assertFalse(p.isMatch(words("my friend discord staff unban")))
        assertFalse(p.isMatch(words("")))
    }

    @Test
    fun quotesAreStrippedButNotApostrophes() {
        assertEquals("lol   is old", stripQuoted("lol 'i accidentally reported you' is old").trim())
        assertEquals("he said   ok", stripQuoted("he said \"hi there\" ok"))
        assertEquals("  and  ", stripQuoted("“quoted” and «this»"))
        assertEquals("i'm sure it's fine", stripQuoted("i'm sure it's fine"))
        assertEquals("an 'open quote", stripQuoted("an 'open quote"))
        assertEquals("the students' work", stripQuoted("the students' work"))
    }

    @Test
    fun funnelStepsCountOnce() {
        var w = words("add me on snap my snap is in my bio hmu on snap")
        assertEquals(listOf(Funnel.OffPlatform), funnelHits(w))
        w = words("i saw you were online and wanted to ask if you want to text a bit on snap")
        assertEquals(listOf(Funnel.OffPlatform, Funnel.ColdOpener), funnelHits(w))
        assertTrue(funnelHits(words("my alt account got banned lol")).isEmpty())
    }

    @Test
    fun criticalPhrasesMatchTheirExamples() {
        val c = CRITICAL.first { it.label == "i accidentally reported you" }
        assertTrue(c.pattern.isMatch(words("so i accidentally reported you sorry")))
        assertFalse(c.pattern.isMatch(words("i accidentally reported your message")))
        assertTrue(isDiscussion(words("beware of this scam")))
        assertFalse(isDiscussion(words("anyone up for ranked")))
        assertTrue(hasQuote("say \"hi\""))
        assertFalse(hasQuote("plain"))
    }

    @Test
    fun whitespaceSplitMatchesRust() {
        // Rust's split_whitespace splits on NBSP and U+3000 too.
        assertEquals(3, words("a b　c").size)
    }
}
