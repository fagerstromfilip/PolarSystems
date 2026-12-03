package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.NewModAction
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.scan.MessageInput
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.ThreatIndex
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LookupTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = CommandDefs.translator

    private fun inputs() = RiskInputs(accountAgeDays = 400, joinedHoursAgo = 24 * 100)

    @Test
    fun riskBandRuleTable() {
        val cases: List<Triple<RiskInputs, RiskBand, List<RiskReason>>> = listOf(
            Triple(inputs(), RiskBand.LOW, emptyList()),
            // Left the server, old account, no history.
            Triple(inputs().copy(joinedHoursAgo = null), RiskBand.LOW, emptyList()),
            Triple(inputs().copy(warnings = 1), RiskBand.ELEVATED, listOf(RiskReason.SomePunishments(1))),
            Triple(inputs().copy(kicks = 1, timeouts = 1), RiskBand.ELEVATED, listOf(RiskReason.SomePunishments(2))),
            Triple(inputs().copy(timeouts = 2, warnings = 1), RiskBand.HIGH, listOf(RiskReason.ManyPunishments(3))),
            Triple(inputs().copy(bans = 1), RiskBand.HIGH, listOf(RiskReason.Banned(1), RiskReason.SomePunishments(1))),
            Triple(inputs().copy(burst = true, flooding = true), RiskBand.HIGH, listOf(RiskReason.HackedBurst, RiskReason.Flood)),
            Triple(inputs().copy(flooding = true), RiskBand.ELEVATED, listOf(RiskReason.Flood)),
            Triple(inputs().copy(accountAgeDays = 6), RiskBand.ELEVATED, listOf(RiskReason.NewAccount(6))),
            Triple(inputs().copy(accountAgeDays = 7), RiskBand.LOW, emptyList()),
            Triple(
                inputs().copy(accountAgeDays = 20, joinedHoursAgo = 3),
                RiskBand.ELEVATED,
                listOf(RiskReason.RecentJoinYoungAccount(3)),
            ),
            // Recent join alone, with an established account, is fine.
            Triple(inputs().copy(accountAgeDays = 30, joinedHoursAgo = 3), RiskBand.LOW, emptyList()),
            Triple(inputs().copy(accountAgeDays = 20, joinedHoursAgo = 24), RiskBand.LOW, emptyList()),
            // High reasons come first, then Elevated ones.
            Triple(
                inputs().copy(accountAgeDays = 1, flooding = true, warnings = 4),
                RiskBand.HIGH,
                listOf(RiskReason.ManyPunishments(4), RiskReason.Flood, RiskReason.NewAccount(1)),
            ),
        )
        for ((i, c) in cases.withIndex()) {
            assertEquals(c.second to c.third, assess(c.first), "case $i: ${c.first}")
        }
        // Every reason has text.
        val reasons = listOf(
            RiskReason.HackedBurst, RiskReason.Banned(1), RiskReason.ManyPunishments(3), RiskReason.Flood,
            RiskReason.SomePunishments(1), RiskReason.NewAccount(2), RiskReason.RecentJoinYoungAccount(5),
        )
        for (r in reasons) {
            val t = r.text(tr, Locale.EN)
            assertFalse(t.startsWith("lookup-"), "$r: $t")
        }
    }

    private class Env(val svc: ScannerService, val db: Db, val modLog: ModLogRepo)

    private fun setup(): Env {
        val db = openTempDb(tmp)
        return Env(ScannerService(db, SharedThreatIndex(ThreatIndex.empty())), db, ModLogRepo(db))
    }

    private fun totalChanges(db: Db): Long = db.tx { c ->
        c.createStatement().use { st -> st.executeQuery("SELECT total_changes()").use { it.next(); it.getLong(1) } }
    }

    private fun action(guild: Long, user: Long, moderator: Long, kind: ModActionKind, reason: String? = null) =
        NewModAction(guild, moderator, user, kind, reason)

    private fun fieldText(e: MessageEmbed) = e.fields.joinToString("") { "${it.value}\n" }

    @Test
    fun lookupReadsHistoryAndBehaviorAndWritesNothing() = runBlocking {
        val env = setup()
        val (guild, user, moderator) = Triple(10L, 175_928_847_299_117_063L, 3L)
        for (kind in listOf(
            ModActionKind.TIMEOUT, ModActionKind.UNTIMEOUT, ModActionKind.WARN,
            ModActionKind.BAN, ModActionKind.UNBAN, ModActionKind.WARN,
        )) {
            env.modLog.insertModAction(action(guild, user, moderator, kind, "${kind.wire} reason"))
        }
        // Another guild's rows are not counted.
        env.modLog.insertModAction(action(11, user, moderator, ModActionKind.BAN))
        val now = nowUnix()
        // The live scanner saw a few messages from this user.
        val link = "bro check this out https://example.com/clip"
        val cfg = env.svc.guildConfig(guild)
        for (ch in listOf(20L, 21L, 22L)) {
            val input = MessageInput(
                guildId = guild, channelId = ch, messageId = 100 + ch, authorId = user, content = link,
                attachmentNames = emptyList(), accountCreatedAt = 0, joinedAt = null, mentionCount = 0,
                roleMentionCount = 0, isEdit = false, priorPunishments = 0,
            )
            env.svc.scan(input, cfg.lists(), now)
        }

        val before = totalChanges(env.db)
        val tracked = env.svc.trackedUsers()
        val member = MemberInfo(joinedAt = now - 3_600, roleCount = 2, highestRole = 7)
        val data = gather(env.svc, env.modLog, NotesRepo(env.db), guild, user, member, now)
        assertEquals(before, totalChanges(env.db), "lookup wrote to the DB")
        assertEquals(tracked, env.svc.trackedUsers())

        assertEquals(2, data.history.count(ModActionKind.WARN))
        assertEquals(1, data.history.count(ModActionKind.BAN))
        assertEquals(1, data.history.count(ModActionKind.UNBAN))
        assertEquals(RECENT_ROWS, data.history.recent.size)
        assertTrue(data.history.recent.all { it.guild == guild })
        val b = data.behavior ?: error("tracked")
        assertEquals(3, b.recentMessages)
        assertTrue(b.burst)
        assertEquals(RiskBand.HIGH, data.band)
        assertTrue(RiskReason.HackedBurst in data.reasons)
        assertTrue(RiskReason.Banned(1) in data.reasons)
        assertTrue(RiskReason.ManyPunishments(4) in data.reasons)
        assertEquals(1_462_015_105L, data.accountCreatedAt)

        val e = lookupEmbed(tr, Locale.EN, "someone", data)
        val all = fieldText(e)
        assertTrue("<@&7>" in all, all)
        assertTrue("ban reason" in all, all)
        assertFalse("lookup-" in all, all)
        for (f in e.fields) assertTrue(f.value!!.codePointCount(0, f.value!!.length) <= 1024)

        // A user who left: history only, no live state.
        val left = gather(env.svc, env.modLog, NotesRepo(env.db), guild, user, null, now)
        assertNull(left.behavior)
        assertEquals(data.history, left.history)
        val leftText = fieldText(lookupEmbed(tr, Locale.EN, "someone", left))
        assertTrue(tr.t(Locale.EN, "lookup-member-left") in leftText)
        assertEquals(before, totalChanges(env.db))
    }

    @Test
    fun historyWindowIs180Days() = runBlocking {
        val env = setup()
        val (guild, user) = 10L to 20L
        env.modLog.insertModAction(action(guild, user, 3, ModActionKind.KICK))
        val now = nowUnix()
        val fresh = gather(env.svc, env.modLog, NotesRepo(env.db), guild, user, null, now)
        assertEquals(1, fresh.history.count(ModActionKind.KICK))
        // 181 days later the row is outside the window (even before the purge job runs).
        val later = gather(env.svc, env.modLog, NotesRepo(env.db), guild, user, null, now + 181 * 86_400)
        assertTrue(later.history.counts.isEmpty())
        assertTrue(later.history.recent.isEmpty())
        val e = lookupEmbed(tr, Locale.EN, "x", later)
        assertTrue(e.fields.any { it.value == tr.t(Locale.EN, "lookup-history-none") })
    }

    @Test
    fun lookupKeysExist() {
        val keys = mutableListOf(
            "cmd-lookup-desc", "cmd-lookup-opt-user-desc", "lookup-title", "lookup-footer", "lookup-field-risk",
            "lookup-field-account", "lookup-field-member", "lookup-field-behavior", "lookup-field-history",
            "lookup-account-value", "lookup-member-value", "lookup-member-left", "lookup-behavior-value",
            "lookup-behavior-none", "lookup-behavior-left", "lookup-history-none", "lookup-reason-none", "lookup-yes",
            "lookup-no", "lookup-none", "lookup-unknown", "lookup-field-notes", "lookup-notes-none", "lookup-notes-count",
        )
        keys += RiskBand.entries.map { it.key }
        keys += ModActionKind.ALL.map { "lookup-kind-${it.wire}" }
        for (key in keys) assertTrue(tr.has(key), "missing $key")
    }

    @Test
    fun embedFitsDiscordLimitsWithHostileReasons() {
        val env = setup()
        val hostile = "@everyone <@&1> ".repeat(100) + "🙂".repeat(500)
        val now = nowUnix()
        for (i in 0 until 7) env.modLog.insertModAction(action(10, 20, 3, ModActionKind.WARN, hostile))
        for (i in 0 until 5) NotesRepo(env.db).add(10, 20, 3, hostile.take(1000))
        val data = runBlocking { gather(env.svc, env.modLog, NotesRepo(env.db), 10, 20, MemberInfo(null, 0, null), now) }
        val e = lookupEmbed(tr, Locale.EN, "n".repeat(500), data)
        assertTrue(e.length <= 6000, "${e.length}")
        assertTrue(e.title!!.length <= MessageEmbed.TITLE_MAX_LENGTH)
        for (f in e.fields) assertTrue(f.value!!.length <= MessageEmbed.VALUE_MAX_LENGTH)
        // Unknown join date and no roles are spelled out, not left as placeholders.
        assertTrue(tr.t(Locale.EN, "lookup-unknown") in fieldText(e))
    }

    @Test
    fun lookupShowsTheNoteCountAndTheLatestThreeOfThisGuildOnly() = runBlocking {
        val env = setup()
        val notes = NotesRepo(env.db)
        val (guild, user) = 10L to 20L
        val now = nowUnix()
        // No notes: the field says so.
        val none = gather(env.svc, env.modLog, notes, guild, user, null, now)
        assertEquals(0, none.noteCount)
        assertTrue(tr.t(Locale.EN, "lookup-notes-none") in fieldText(lookupEmbed(tr, Locale.EN, "x", none)))

        for (i in 1..5) notes.add(guild, user, 3, "note number $i with `ticks` and @everyone", now = now + i)
        notes.add(11, user, 3, "other guild secret", now = now + 10)
        notes.add(guild, 21, 3, "other user secret", now = now + 11)
        notes.add(guild, user, 4, "x".repeat(1000), now = now + 6)

        val data = gather(env.svc, env.modLog, notes, guild, user, null, now)
        assertEquals(6, data.noteCount)
        assertEquals(3, data.notes.size)
        val text = fieldText(lookupEmbed(tr, Locale.EN, "x", data))
        assertTrue("6 notes" in text, text)
        assertTrue("note number 5" in text && "note number 4" in text && "note number 3" !in text, text)
        assertTrue("`xxxx" in text, "text is in code formatting: $text")
        assertTrue("`note number 5 with 'ticks' and @everyone`" in text, "backticks cannot end the span: $text")
        assertTrue("<@3>" in text && "<@4>" in text)
        assertFalse("secret" in text, "another guild's or user's note leaked: $text")
        assertTrue(text.length < 6000)
    }

    @Test
    fun definesLookupWithRequiredUserOption() {
        val cmd = LookupCommand.data.single() as SlashCommandData
        assertEquals("lookup", cmd.name)
        val opt = cmd.options.single()
        assertEquals("user", opt.name)
        assertEquals(OptionType.USER, opt.type)
        assertTrue(opt.isRequired)
        assertTrue(LookupCommand.handles("lookup") && !LookupCommand.handles("modlog"))
    }
}
