package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NewModAction
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.PrivacyRepo
import net.polarsystems.polarbot.db.PunishmentRecord
import net.polarsystems.polarbot.db.openTempDb
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PrivacyCommandTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = CommandDefs.translator

    private fun contexts(name: String): Set<InteractionContextType> =
        Commands.all().firstOrNull { it.name == name }?.let { (it as SlashCommandData).contexts }
            ?: error("$name not registered")

    @Test
    fun aboutPrivacyAndHelpAllowedInDm() {
        for (name in listOf("about", "privacy", "help")) {
            assertTrue(name in DM_COMMANDS, name)
            assertEquals(setOf(InteractionContextType.GUILD, InteractionContextType.BOT_DM), contexts(name), name)
        }
    }

    @Test
    fun othersGuildOnly() {
        assertEquals(3, DM_COMMANDS.size)
        for (cmd in Commands.all()) {
            if (cmd.name in listOf("about", "privacy", "help") || Commands.isOpen(cmd.name)) continue
            assertFalse(cmd.name in DM_COMMANDS, cmd.name)
            assertEquals(setOf(InteractionContextType.GUILD), (cmd as SlashCommandData).contexts, cmd.name)
        }
    }

    @Test
    fun privacyHasInfoAndMyData() {
        val cmd = Commands.all().first { it.name == "privacy" } as SlashCommandData
        assertEquals(listOf("info", "my-data"), cmd.subcommands.map { it.name })
        assertTrue(PrivacyCommand.acceptsDm("privacy"))
    }

    @Test
    fun infoBodyStatesRetentionPolicy() {
        assertEquals(180, RETENTION_DAYS)
        val body = privacyInfoBody(tr, Locale.EN)
        for (needle in listOf(
            PRIVACY_POLICY_URL, SOURCE_URL, CONTACT_EMAIL, "180 days", "not stored", "Punishment history",
            "bans, kicks, timeouts and warnings", "Moderator notes", "moderator records", "anonymized", "deleted when they are exported", "log channel",
        )) assertTrue(needle in body, "missing $needle in $body")
        assertFalse("privacy-info-body" in body, body)
        assertFalse('{' in body, "unfilled placeable: $body")
        assertTrue(body.length <= MESSAGE_MAX, "does not fit a message: ${body.length}")
    }

    private fun record(guild: Long, kind: ModActionKind, reason: String?) = PunishmentRecord(guild, kind, reason, 1_700_000_000)

    @Test
    fun myDataEmbedNamesGuildsAndKinds() {
        val long = "ö".repeat(5000)
        val records = listOf(
            record(10, ModActionKind.BAN, "spam"),
            record(11, ModActionKind.WARN, null),
            record(12, ModActionKind.TIMEOUT, long),
        )
        val embed = myDataEmbed(tr, Locale.EN, 30, records) { if (it == 10L) "Polar Lounge" else null }
        val title = embed.title!!
        assertTrue("30" in title, title)
        val desc = embed.description!!
        for (needle in listOf("Polar Lounge", "Server 11", "**Ban**", "**Warning**", "No reason given", "<t:1700000000:d>")) {
            assertTrue(needle in desc, "$needle in $desc")
        }
        assertTrue(desc.codePointCount(0, desc.length) <= 4096)
        val footer = embed.footer!!.text!!
        assertTrue("latest 3 of 30" in footer, footer)
        assertTrue("180 days" in footer, footer)
        assertTrue("staff" in footer, footer)
        assertFalse("privacy-" in title + desc + footer)
    }

    @Test
    fun myDataEmbedWithoutMoreLineWhenAllShown() {
        val embed = myDataEmbed(tr, Locale.EN, 1, listOf(record(10, ModActionKind.KICK, "x"))) { null }
        assertFalse("Showing" in embed.footer!!.text!!, embed.footer!!.text)
    }

    @Test
    fun privacyKeysExist() {
        for (kind in ModActionKind.entries) assertTrue(tr.has(privacyKindKey(kind)), kind.name)
        for (key in listOf(
            "privacy-info-body", "privacy-my-data-empty", "privacy-my-data-title", "privacy-my-data-more",
            "privacy-my-data-footer", "privacy-my-data-no-reason", "privacy-my-data-unknown-guild", "privacy-my-notes-title",
            "privacy-my-notes-footer", "privacy-my-notes-authored",
        )) assertTrue(tr.has(key), key)
    }

    private fun action(guild: Long, target: Long, kind: ModActionKind, reason: String) = NewModAction(guild, 99, target, kind, reason)

    @Test
    fun myDataListsEveryServerOnlyForTheCaller() {
        val db = openTempDb(tmp)
        val log = ModLogRepo(db)
        val me = 1L
        log.insertModAction(action(10, me, ModActionKind.BAN, "mine-ban-10"))
        log.insertModAction(action(11, me, ModActionKind.KICK, "mine-kick-11"))
        log.recordWarning(action(12, me, ModActionKind.WARN, "mine-warn-12"))
        // Other users in the same servers, a server only they are in, and actions where I was the moderator.
        log.insertModAction(action(10, 2, ModActionKind.BAN, "other-ban-10"))
        log.recordWarning(action(13, 3, ModActionKind.WARN, "other-warn-13"))
        log.insertModAction(action(14, 4, ModActionKind.BAN, "i-moderated-14").copy(moderator = me))
        log.addWarning(15, 4, me, "i-warned-15")

        val reply = runBlocking { myDataReply(PrivacyRepo(db), NotesRepo(db), net.polarsystems.polarbot.db.TicketsRepo(db), tr, Locale.EN, me) { if (it == 10L) "Polar Lounge" else null } }
        val embed = assertIs<PrivacyReply.Embeds>(reply).embeds.single()
        val text = embed.title + embed.description + embed.footer!!.text
        assertTrue("(3)" in embed.title!!, embed.title)
        assertTrue("Polar Lounge" in text && "Server 11" in text && "Server 12" in text, text)
        for (reason in listOf("mine-ban-10", "mine-kick-11", "mine-warn-12")) assertTrue(reason in text, reason)
        for (foreign in listOf("other-ban-10", "other-warn-13", "i-moderated-14", "i-warned-15", "Server 13", "Server 14", "Server 15")) {
            assertFalse(foreign in text, "$foreign leaked into $text")
        }
        assertEquals(1, text.split("mine-warn-12").size - 1, "a warning is listed once")

        val none = runBlocking { myDataReply(PrivacyRepo(db), NotesRepo(db), net.polarsystems.polarbot.db.TicketsRepo(db), tr, Locale.EN, 77) { null } }
        assertEquals(PrivacyReply.Text(tr.t(Locale.EN, "privacy-my-data-empty")), none)
        assertNotNull(tr.t(Locale.EN, "privacy-my-data-empty"))
    }

    @Test
    fun myDataIncludesTheNotesAboutTheCallerOnly() {
        val db = openTempDb(tmp)
        val notes = NotesRepo(db)
        val me = 1L
        notes.add(10, me, 99, "mine-note-10 with `ticks`", now = 1_700_000_000)
        notes.add(11, me, 99, "mine-note-11", now = 1_700_000_100)
        notes.add(10, 2, 99, "other-user-note", now = 1_700_000_200)
        notes.add(12, 3, me, "i-wrote-this-12", now = 1_700_000_300)

        // Only notes, no punishments: the notes embed alone.
        val reply = runBlocking { myDataReply(PrivacyRepo(db), notes, net.polarsystems.polarbot.db.TicketsRepo(db), tr, Locale.EN, me) { if (it == 10L) "Polar Lounge" else null } }
        val embed = assertIs<PrivacyReply.Embeds>(reply).embeds.single()
        val text = embed.title + embed.description + embed.footer!!.text
        assertTrue("(2)" in embed.title!!, embed.title)
        assertTrue("Polar Lounge" in text && "Server 11" in text, text)
        assertTrue("`mine-note-10 with 'ticks'`" in text && "mine-note-11" in text, text)
        for (foreign in listOf("other-user-note", "i-wrote-this-12", "Server 12")) assertFalse(foreign in text, "$foreign leaked into $text")
        assertTrue("180 days" in text && "staff" in text, text)
        assertTrue("You wrote 1 moderator notes" in text, "authored notes are only counted: $text")
        assertFalse("privacy-" in text)
        assertFalse("<@99>" in text, "the moderator is not shown, as for punishments")

        // With a punishment as well: both embeds.
        ModLogRepo(db).insertModAction(action(10, me, ModActionKind.KICK, "kicked"))
        val both = assertIs<PrivacyReply.Embeds>(runBlocking { myDataReply(PrivacyRepo(db), notes, net.polarsystems.polarbot.db.TicketsRepo(db), tr, Locale.EN, me) { null } }).embeds
        assertEquals(2, both.size)
        assertTrue("Punishment history" in both[0].title!! && "Moderator notes" in both[1].title!!)

        // Someone with a note authored only: nothing about them.
        val none = runBlocking { myDataReply(PrivacyRepo(db), notes, net.polarsystems.polarbot.db.TicketsRepo(db), tr, Locale.EN, 99) { null } }
        assertEquals(PrivacyReply.Text(tr.t(Locale.EN, "privacy-my-data-empty")), none)
    }

    @Test
    fun myNotesEmbedFitsLimitsAndSaysHowManyAreShown() {
        val long = "ö😀".repeat(500)
        val about = (1..25).map { net.polarsystems.polarbot.db.NoteRecord(10, long, 1_700_000_000L + it) }
        val embed = myNotesEmbed(tr, Locale.EN, net.polarsystems.polarbot.db.MyNotes(40, about, 0)) { null }
        assertTrue(embed.length <= 6000, "${embed.length}")
        assertTrue(embed.description!!.length <= 4096)
        val shown = Regex("latest (\\d+) of 40").find(embed.footer!!.text!!)!!.groupValues[1].toInt()
        assertTrue(shown in 1..24, "the list stops when the description is full: ${embed.footer!!.text}")
        assertEquals(shown, embed.description!!.split("\n\n").size, "the footer counts what is shown")
        assertFalse("wrote" in embed.footer!!.text!!, "no authored line without authored notes")
    }

    @Test
    fun twoHeavyEmbedsTogetherFitOneMessage() {
        val db = openTempDb(tmp)
        val notes = NotesRepo(db)
        val log = ModLogRepo(db)
        val me = 1L
        val long = "ö😀".repeat(500)
        for (i in 1..30) {
            notes.add(10L + i, me, 99, long, now = 1_700_000_000L + i)
            log.insertModAction(action(10L + i, me, ModActionKind.BAN, long))
        }
        val embeds = assertIs<PrivacyReply.Embeds>(
            runBlocking { myDataReply(PrivacyRepo(db), notes, net.polarsystems.polarbot.db.TicketsRepo(db), tr, Locale.EN, me) { "S".repeat(100) } },
        ).embeds
        assertEquals(2, embeds.size)
        val sum = embeds.sumOf { it.length }
        assertTrue(sum <= net.dv8tion.jda.api.entities.MessageEmbed.EMBED_MAX_LENGTH_BOT, "embeds total $sum characters")
        // JDA's own message checks accept it.
        net.dv8tion.jda.api.utils.messages.MessageEditBuilder().setEmbeds(embeds).build()
        net.dv8tion.jda.api.utils.messages.MessageCreateBuilder().setEmbeds(embeds).build()
    }

    @Test
    fun truncatedNoteTextEndsWithAnEllipsis() {
        val long = "y".repeat(1000)
        val about = listOf(net.polarsystems.polarbot.db.NoteRecord(10, long, 1_700_000_000))
        val text = myNotesEmbed(tr, Locale.EN, net.polarsystems.polarbot.db.MyNotes(1, about, 0)) { null }.description!!
        assertTrue(text.endsWith("…`"), text)
        val short = myNotesEmbed(tr, Locale.EN, net.polarsystems.polarbot.db.MyNotes(1, listOf(about[0].copy(text = "short")), 0)) { null }.description!!
        assertTrue(short.endsWith("`short`"), short)
    }
}
