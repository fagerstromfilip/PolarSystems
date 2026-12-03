package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NOTE_MAX_CHARS
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val GUILD = 10L
private const val OTHER_GUILD = 11L
private const val LOG_CHANNEL = 99L
private const val MOD_ROLE = 100L
private const val TARGET = 777L

class NotesFlowTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = CommandDefs.translator
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mod = ModActor(3L, "Mody", listOf(MOD_ROLE), emptySet())
    private val mod2 = ModActor(4L, "Mody2", listOf(MOD_ROLE), emptySet())
    private val plain = ModActor(5L, "Pleb", emptyList(), emptySet())

    private fun settings(guild: Long = GUILD, logChannel: Long? = LOG_CHANNEL, level: Int = 2) =
        GuildSettings(guild, Locale.EN, logChannel, level, null)

    private class Env(val env: NoteEnv, val notes: NotesRepo, val posted: MutableList<Pair<Long, MessageEmbed>>)

    private fun env(): Env {
        val db = openTempDb(tmp)
        val roles = RolesRepo(db)
        roles.setRoleLevel(GUILD, MOD_ROLE, Level.MOD)
        roles.setRoleLevel(OTHER_GUILD, MOD_ROLE, Level.MOD)
        val notes = NotesRepo(db)
        val posted = java.util.Collections.synchronizedList(mutableListOf<Pair<Long, MessageEmbed>>())
        val ne = NoteEnv(ModDeps(roles, ModLogRepo(db), tr, scope), notes) { ch, e -> posted += ch to e }
        return Env(ne, notes, posted)
    }

    private fun settle() = runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }

    private fun Env.add(actor: ModActor = mod, text: String = "a note", s: GuildSettings = settings(), user: Long = TARGET) =
        runBlocking { executeNoteAdd(env, s, actor, user, text) }.also { settle() }

    private fun Env.list(actor: ModActor = mod, s: GuildSettings = settings(), user: Long = TARGET) =
        runBlocking { executeNoteList(env, s, actor, user, "someone") }

    private fun Env.remove(actor: ModActor = mod, id: Long, s: GuildSettings = settings()) =
        runBlocking { executeNoteRemove(env, s, actor, id) }.also { settle() }

    private fun embedText(e: MessageEmbed) = listOfNotNull(e.title, e.description, e.footer?.text).joinToString("\n") +
        e.fields.joinToString("") { "\n${it.name} ${it.value}" }

    @Test
    fun addStoresTheNoteAndLogsWithoutItsText() {
        val e = env()
        val text = e.add(text = "  Asked about the rules @everyone  ")
        assertEquals("Note `#1` added for <@$TARGET>. The user can see this note with /privacy my-data.", text)
        val stored = e.notes.list(GUILD, TARGET).single()
        assertEquals("Asked about the rules @everyone", stored.text)
        assertEquals(mod.userId, stored.author)

        val (channel, embed) = e.posted.single()
        assertEquals(LOG_CHANNEL, channel)
        val log = embedText(embed)
        assertEquals("Note added", embed.title)
        assertTrue("<@$TARGET>" in log && "<@${mod.userId}>" in log && "#1" in log, log)
        assertFalse("rules" in log, "the note text stays out of the log channel: $log")
    }

    @Test
    fun noteLengthLimitIs1000CodePoints() {
        val e = env()
        e.add(text = "x".repeat(NOTE_MAX_CHARS))
        e.add(text = "😀".repeat(NOTE_MAX_CHARS)) // 1000 code points, 2000 UTF-16 units
        assertEquals(2, e.notes.count(GUILD, TARGET))
        val ex = assertFailsWith<ModException> { e.add(text = "x".repeat(NOTE_MAX_CHARS + 1)) }
        assertEquals("err-note-too-long", ex.key)
        assertEquals("A note can be at most 1000 characters.", tr.t(Locale.EN, ex.key, ex.args))
        assertEquals("err-note-empty", assertFailsWith<ModException> { e.add(text = "   \n ") }.key)
        assertEquals(2, e.notes.count(GUILD, TARGET), "refused notes are not stored")
    }

    @Test
    fun everySubcommandNeedsModLevel() {
        val e = env()
        val id = e.notes.add(GUILD, TARGET, 3, "n")
        assertEquals("err-insufficient-level", assertFailsWith<ModException> { e.add(plain) }.key)
        assertEquals("err-insufficient-level", assertFailsWith<ModException> { e.list(plain) }.key)
        assertEquals("err-insufficient-level", assertFailsWith<ModException> { e.remove(plain, id) }.key)
        assertEquals(1, e.notes.count(GUILD, TARGET))
        assertTrue(e.posted.isEmpty())
    }

    @Test
    fun listShowsNewestFirstWithIdsAuthorsAndCodeFormatting() {
        val e = env()
        assertEquals("There are no notes about <@$TARGET>.", assertIs<NoteReply.Text>(e.list()).text)
        e.notes.add(GUILD, TARGET, 3, "first `one` <@123> @everyone", now = 1_700_000_000)
        e.notes.add(GUILD, TARGET, 4, "second\nline", now = 1_700_000_500)
        val embed = assertIs<NoteReply.Embed>(e.list(mod2)).embed
        val text = embedText(embed)
        assertTrue("(2)" in embed.title!!, text)
        assertTrue(text.indexOf("second") < text.indexOf("first"), "newest first: $text")
        assertTrue("`#2` <t:1700000500:d> · <@4>\n`second line`" in text, text)
        assertTrue("`#1` <t:1700000000:d> · <@3>\n`first 'one' <@123> @everyone`" in text, "text sits in a code span: $text")
        assertEquals(null, embed.footer)
    }

    @Test
    fun listCapsAt25AndFitsDiscordLimits() {
        val e = env()
        for (i in 1..30) e.notes.add(GUILD, TARGET, 3, "n$i ".repeat(300).take(NOTE_MAX_CHARS), now = 1_700_000_000L + i)
        val embed = assertIs<NoteReply.Embed>(e.list()).embed
        assertTrue(embed.length <= 6000, "${embed.length}")
        assertTrue(embed.description!!.length <= MessageEmbed.DESCRIPTION_MAX_LENGTH)
        assertTrue("(30)" in embed.title!!)
        val shown = embed.description!!.split("\n\n").size
        assertTrue(shown in 1..25, "$shown")
        assertTrue("latest $shown of 30" in embed.footer!!.text!!, embed.footer!!.text)
        assertTrue("`#30`" in embed.description!!, "the newest note is first")
    }

    @Test
    fun truncatedNoteTextEndsWithAnEllipsis() {
        val e = env()
        e.notes.add(GUILD, TARGET, 3, "z".repeat(NOTE_MAX_CHARS))
        e.notes.add(GUILD, TARGET, 3, "short")
        val d = assertIs<NoteReply.Embed>(e.list()).embed.description!!
        assertTrue(d.contains("…`"), d)
        assertTrue("`short`" in d)
    }

    @Test
    fun shortNotesAllFitUpTo25() {
        val e = env()
        for (i in 1..30) e.notes.add(GUILD, TARGET, 3, "short $i", now = 1_700_000_000L + i)
        val embed = assertIs<NoteReply.Embed>(e.list()).embed
        assertEquals(25, embed.description!!.split("\n\n").size)
        assertTrue("latest 25 of 30" in embed.footer!!.text!!)
    }

    @Test
    fun anotherGuildsNotesAreNeverSeenOrRemoved() {
        val e = env()
        val mine = e.notes.add(GUILD, TARGET, 3, "mine")
        val foreign = e.notes.add(OTHER_GUILD, TARGET, 3, "foreign secret")

        val listed = embedText(assertIs<NoteReply.Embed>(e.list()).embed)
        assertTrue("mine" in listed && "foreign" !in listed, listed)
        val other = assertIs<NoteReply.Embed>(e.list(s = settings(OTHER_GUILD))).embed
        assertTrue("foreign secret" in embedText(other) && "mine" !in embedText(other))

        // A note id of another guild is "not found" here and the note survives.
        val ex = assertFailsWith<ModException> { e.remove(id = foreign) }
        assertEquals("err-note-not-found", ex.key)
        assertEquals("There is no note with that id in this server.", tr.t(Locale.EN, ex.key))
        assertNotNull(e.notes.get(OTHER_GUILD, foreign))
        assertNull(e.notes.get(GUILD, foreign))
        assertTrue(e.posted.isEmpty(), "a refused removal is not logged")

        e.remove(id = mine)
        assertEquals(0, e.notes.count(GUILD, TARGET))
        assertEquals(1, e.notes.count(OTHER_GUILD, TARGET))
    }

    @Test
    fun anyModCanRemoveAnyNoteOfTheGuildAndItIsLogged() {
        val e = env()
        val id = e.notes.add(GUILD, TARGET, mod.userId, "written by the first mod")
        val text = e.remove(mod2, id)
        assertEquals("Note `#$id` removed.", text)
        assertNull(e.notes.get(GUILD, id))
        val (_, embed) = e.posted.single()
        val log = embedText(embed)
        assertEquals("Note removed", embed.title)
        assertTrue("<@${mod2.userId}>" in log && "<@$TARGET>" in log && "<@${mod.userId}>" in log && "#$id" in log, log)
        assertFalse("first mod" in log, log)
        // Removing it again is "not found", not an error of the database.
        assertEquals("err-note-not-found", assertFailsWith<ModException> { e.remove(mod2, id) }.key)
        assertEquals("err-note-not-found", assertFailsWith<ModException> { e.remove(mod2, 9_999) }.key)
    }

    @Test
    fun modlogOnlyAtLogLevelTwoWithAChannel() {
        val e = env()
        e.add(s = settings(level = 1))
        e.add(s = settings(logChannel = null))
        assertTrue(e.posted.isEmpty())
        e.add(s = settings(level = 2))
        assertEquals(1, e.posted.size)
        assertEquals(3, e.notes.count(GUILD, TARGET), "notes are stored whatever the log settings")
    }

    @Test
    fun aFailingModlogPostDoesNotFailTheCommand() {
        val db = openTempDb(tmp)
        val roles = RolesRepo(db)
        roles.setRoleLevel(GUILD, MOD_ROLE, Level.MOD)
        val notes = NotesRepo(db)
        val failing = NoteEnv(ModDeps(roles, ModLogRepo(db), tr, scope), notes) { _, _ -> throw IllegalStateException("no access") }
        val text = runBlocking { executeNoteAdd(failing, settings(), mod, TARGET, "still stored") }.also { settle() }
        assertTrue("added" in text, text)
        assertEquals(1, notes.count(GUILD, TARGET))
    }

    @Test
    fun noteTextKeysExist() {
        for (key in listOf(
            "cmd-note-desc", "cmd-note-add-desc", "cmd-note-list-desc", "cmd-note-remove-desc", "cmd-note-opt-user-desc",
            "cmd-note-add-opt-text-desc", "cmd-note-remove-opt-id-desc", "note-added", "note-removed", "note-list-empty",
            "note-list-title", "note-list-more", "err-note-empty", "err-note-too-long", "err-note-not-found",
            "modlog-title-note-add", "modlog-title-note-remove", "modlog-field-note-id", "modlog-field-note-author",
        )) assertTrue(tr.has(key), key)
    }
}
