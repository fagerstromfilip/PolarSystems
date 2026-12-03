package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotesTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun addListCountRemove() {
        val repo = NotesRepo(openTempDb(tmp))
        val a = repo.add(10, 1, 99, "  first  ", now = 100)
        val b = repo.add(10, 1, 98, "second", now = 200)
        repo.add(10, 2, 99, "other user", now = 300)
        repo.add(11, 1, 99, "other guild", now = 400)
        val notes = repo.list(10, 1)
        assertEquals(listOf("second", "first"), notes.map { it.text }, "newest first, trimmed")
        assertEquals(listOf(98L, 99L), notes.map { it.author })
        assertEquals(2, repo.count(10, 1))
        assertEquals(1, repo.list(10, 1, limit = 1).size)
        assertFalse(repo.remove(11, a), "a note of another guild cannot be removed")
        assertTrue(repo.remove(10, a))
        assertFalse(repo.remove(10, a))
        assertEquals(listOf(b), repo.list(10, 1).map { it.id })
        assertEquals(2, repo.countSince(10, 150), "since counts the guild's notes only")
    }

    @Test
    fun textIsValidated() {
        val repo = NotesRepo(openTempDb(tmp))
        assertFailsWith<IllegalArgumentException> { repo.add(1, 2, 3, "   ") }
        assertFailsWith<IllegalArgumentException> { repo.add(1, 2, 3, "x".repeat(NOTE_MAX_CHARS + 1)) }
        repo.add(1, 2, 3, "x".repeat(NOTE_MAX_CHARS))
        // Counted in code points, like SQLite's length(): 1000 astral characters are fine.
        repo.add(1, 2, 3, "🐻".repeat(NOTE_MAX_CHARS))
        assertFailsWith<IllegalArgumentException> { repo.add(1, 2, 3, "🐻".repeat(NOTE_MAX_CHARS + 1)) }
        assertEquals(2, repo.count(1, 2))
    }

    @Test
    fun databaseRefusesBadRows() {
        val db = openTempDb(tmp)
        assertFailsWith<SQLException> { db.exec("INSERT INTO mod_notes (guild_id, user_id, author_id, text, created_at) VALUES (1, 2, 3, '', 0)") }
        assertFailsWith<SQLException> {
            db.exec("INSERT INTO mod_notes (guild_id, user_id, author_id, text, created_at) VALUES (1, 2, 3, ?, 0)", "x".repeat(1001))
        }
    }

    @Test
    fun purgeKeepsTheBoundary() {
        val repo = NotesRepo(openTempDb(tmp))
        val now = 1_800_000_000L
        repo.add(1, 2, 3, "gone", now = now - NOTE_RETENTION_SECS - 1)
        repo.add(1, 2, 3, "kept", now = now - NOTE_RETENTION_SECS)
        assertEquals(1, repo.purge(now))
        assertEquals(listOf("kept"), repo.list(1, 2).map { it.text })
    }

    @Test
    fun myNotesAcrossGuilds() {
        val repo = NotesRepo(openTempDb(tmp))
        repo.add(10, 1, 99, "a", now = 1)
        repo.add(11, 1, 98, "b", now = 2)
        repo.add(10, 5, 1, "written by user 1", now = 3)
        repo.add(10, 5, 1, "again", now = 4)
        val mine = repo.myNotes(1)
        assertEquals(2, mine.aboutTotal)
        assertEquals(listOf(NoteRecord(11, "b", 2), NoteRecord(10, "a", 1)), mine.about)
        assertEquals(2, mine.authoredTotal)
        assertEquals(1, repo.myNotes(1, limit = 1).about.size)
        assertEquals(MyNotes(0, emptyList(), 0), repo.myNotes(777))
    }
}
