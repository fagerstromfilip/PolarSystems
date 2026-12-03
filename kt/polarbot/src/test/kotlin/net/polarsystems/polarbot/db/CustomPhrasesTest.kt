package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CustomPhrasesTest {
    @TempDir
    lateinit var tmp: Path

    /**
     * Stand-in for the scanner's phrase normalisation, which Task 4 passes in production: NFKC, lowercase,
     * a few Cyrillic lookalikes folded, everything but letters and digits turned into single spaces.
     */
    private fun norm(s: String): String {
        val folded = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
            .replace('\u0435', 'e').replace('\u043e', 'o').replace('\u0430', 'a')
        return folded.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ")
    }

    private fun CustomPhrasesRepo.add(guild: Long, text: String, weight: Int, now: Long = 0): Long =
        add(guild, text, norm(text), weight, now)

    @Test
    fun addListRemove() {
        val repo = CustomPhrasesRepo(openTempDb(tmp))
        val a = repo.add(10, "  Free Nitro  ", 3, now = 5)
        val b = repo.add(10, "send me your password", 5)
        repo.add(11, "free nitro", 1)
        assertEquals(CustomPhrase(a, 10, "Free Nitro", "free nitro", 3, 5), repo.list(10)[0])
        assertEquals(b, repo.list(10)[1].id)
        assertFalse(repo.remove(11, a), "another guild's phrase cannot be removed")
        assertTrue(repo.remove(10, a))
        assertFalse(repo.remove(10, a))
        assertEquals(listOf(b), repo.list(10).map { it.id })
    }

    @Test
    fun validation() {
        val repo = CustomPhrasesRepo(openTempDb(tmp))
        for (bad in listOf("", "  ", "ab", "  ab  ", "x".repeat(CUSTOM_PHRASE_MAX_CHARS + 1), "a\nb c", "tab\there", "nul\u0000l")) {
            assertFailsWith<IllegalArgumentException>(bad) { repo.add(1, bad, 3) }
        }
        for (w in listOf(0, 6, -1, 100)) assertFailsWith<IllegalArgumentException> { repo.add(1, "free nitro", w) }
        repo.add(1, "x".repeat(CUSTOM_PHRASE_MAX_CHARS), 1)
        repo.add(1, "abc", 5)
        // Regex-like, unicode and astral input is stored as plain text.
        repo.add(1, ".*(a+)+\$ [x] qq", 2)
        repo.add(1, "fr\u0435\u0435 n\u00efTr\u00f6", 2)
        repo.add(1, "\uD83D\uDC3B".repeat(40) + " abd", 2)
        assertEquals(5, repo.list(1).size)
        assertFailsWith<IllegalArgumentException> { repo.add(1, "\uD83D\uDC3B".repeat(101), 2) }
    }

    @Test
    fun aPunctuationOnlyPhraseIsRejectedOnItsNormalisedForm() {
        val repo = CustomPhrasesRepo(openTempDb(tmp))
        for (bad in listOf("!!!", "...", "- - -", "?!?!?!", "a. .", "   ?? ??   ")) {
            assertFailsWith<IllegalArgumentException>(bad) { repo.add(1, bad, 3) }
        }
        // The repo decides on what the caller says the scanner matches, not on the typed length.
        assertFailsWith<IllegalArgumentException> { repo.add(1, "!!!", "", 3) }
        assertFailsWith<IllegalArgumentException> { repo.add(1, "abc!!", "ab", 3) }
        // The space does not count towards the three letters or digits.
        assertFailsWith<IllegalArgumentException> { repo.add(1, "a b!!", "a b", 3) }
        assertFailsWith<IllegalArgumentException> { repo.add(1, "free nitro", "x".repeat(CUSTOM_PHRASE_MAX_NORMALIZED_CHARS + 1), 3) }
        assertEquals(0, repo.list(1).size)
    }

    @Test
    fun duplicatesAreDecidedOnTheNormalisedText() {
        val repo = CustomPhrasesRepo(openTempDb(tmp))
        repo.add(1, "Free Nitro", 3)
        assertFailsWith<IllegalArgumentException> { repo.add(1, "free nitro", 3) }
        assertFailsWith<IllegalArgumentException> { repo.add(1, " FREE NITRO ", 2) }
        assertFailsWith<IllegalArgumentException>("double space") { repo.add(1, "free  nitro", 2) }
        assertFailsWith<IllegalArgumentException>("punctuation") { repo.add(1, "free, nitro!", 2) }
        assertFailsWith<IllegalArgumentException>("homoglyph") { repo.add(1, "fr\u0435\u0435 nitr\u043e", 2) }
        assertFailsWith<IllegalArgumentException>("fullwidth") { repo.add(1, "\uFF46\uFF52\uFF45\uFF45 nitro", 2) }
        assertEquals(1, repo.list(1).size)
        repo.add(2, "free nitro", 3)
    }

    @Test
    fun capIsFiftyPerGuild() {
        val repo = CustomPhrasesRepo(openTempDb(tmp))
        repeat(CUSTOM_PHRASES_MAX) { repo.add(1, "phrase number $it", 2) }
        val e = assertFailsWith<IllegalArgumentException> { repo.add(1, "one too many", 2) }
        assertTrue("50" in e.message!!)
        assertEquals(CUSTOM_PHRASES_MAX, repo.list(1).size)
        repo.add(2, "other guild is unaffected", 2)
        repo.remove(1, repo.list(1).first().id)
        repo.add(1, "one too many", 2)
    }

    @Test
    fun databaseRefusesBadRows() {
        val db = openTempDb(tmp)
        fun ins(text: String, normalized: String, weight: Int) =
            db.exec("INSERT INTO custom_phrases (guild_id, text, normalized, weight, created_at) VALUES (1, ?, ?, ?, 0)", text, normalized, weight)
        assertFailsWith<SQLException> { ins("abc", "abc", 6) }
        assertFailsWith<SQLException> { ins("ab", "abc", 3) }
        assertFailsWith<SQLException> { ins("abc", "ab", 3) }
        ins("abc", "abc", 3)
        assertFailsWith<SQLException> { ins("ABC", "abc", 3) } // unique per guild on the normalised text
    }
}
