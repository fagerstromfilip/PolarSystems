package net.polarsystems.polarbot.tickets

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.commands.TICKET_SUBCOMMANDS
import net.polarsystems.polarbot.commands.ticketRequiredLevel
import net.polarsystems.polarbot.community.FakePress
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.TicketStatus
import net.polarsystems.polarbot.db.TicketsRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val G = 10L
private const val PANEL_CHANNEL = 20L
private const val LOG = 30L
private const val BOT_ID = 500L
private const val MOD_ROLE = 777L
private const val ALICE = 1L
private const val BOB = 2L

private val ALL_BITS = TICKET_PERMISSIONS.fold(0L) { acc, p -> acc or p.rawValue }

class FakeTickets : TicketGateway {
    override val botUserId: Long = BOT_ID
    var perms: Long? = ALL_BITS
    val panels = ArrayList<List<Any?>>()
    class Created(val name: String, val opener: Long, val text: String, val pingRoles: List<Long>, val channel: Long)
    val created = ArrayList<Created>()
    val deleted = ArrayList<Long>()
    val members = ArrayList<Pair<Long, Long>>()
    val closed = ArrayList<Pair<Long, String>>()
    val modlogs = ArrayList<Pair<Long, MessageEmbed>>()
    var nextThread = 9000L
    var failCreate: Throwable? = null
    var failClose: Throwable? = null
    var failAdd: Throwable? = null
    var failModlog: Throwable? = null
    var raceWith: (() -> Unit)? = null
    val gone = HashSet<Long>()

    override suspend fun botPermissions(guild: Long, channel: Long): Long? = perms

    override suspend fun postPanel(channel: Long, text: String, buttonLabel: String, customId: String): Long {
        panels += listOf(channel, text, buttonLabel, customId)
        return 800L
    }

    override suspend fun createTicketThread(guild: Long, channel: Long, name: String, opener: Long, text: String, pingRoles: List<Long>): Long {
        failCreate?.let { throw it }
        created += Created(name, opener, text, pingRoles, channel)
        raceWith?.invoke()
        return nextThread++
    }

    override suspend fun deleteThread(guild: Long, thread: Long) {
        deleted += thread
    }

    override suspend fun threadGone(guild: Long, thread: Long): Boolean = thread in gone

    var staff: List<RoleMember> = emptyList()
    var failStaffLookup: Throwable? = null
    var failStaffAdd: Throwable? = null
    val staffAdded = ArrayList<Pair<Long, Long>>()

    override suspend fun roleMembers(guild: Long, roles: List<Long>): List<RoleMember> {
        failStaffLookup?.let { throw it }
        return staff
    }

    override suspend fun addThreadMember(guild: Long, thread: Long, user: Long) {
        failStaffAdd?.let { throw it }
        staffAdded += thread to user
    }

    override suspend fun addMember(guild: Long, thread: Long, user: Long) {
        failAdd?.let { throw it }
        members += thread to user
    }

    override suspend fun closeThread(guild: Long, thread: Long, text: String) {
        failClose?.let { throw it }
        closed += thread to text
    }

    override suspend fun postModlog(channel: Long, embed: MessageEmbed) {
        failModlog?.let { throw it }
        modlogs += channel to embed
    }
}

class TicketsTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = Translator()
    private var clock = 1_800_000_000L

    private class Env(val repo: TicketsRepo, val guilds: GuildsRepo, val scan: ScanRepo, val gw: FakeTickets, val svc: TicketService, val roles: net.polarsystems.polarbot.db.RolesRepo)

    private fun env(modRole: Long? = MOD_ROLE, logLevel: Int = 2, logChannel: Long? = LOG): Env {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        val scan = ScanRepo(db)
        val gw = FakeTickets()
        guilds.setLogChannel(G, logChannel)
        guilds.setLogLevel(G, logLevel)
        scan.updateScanSettings(scan.scanSettings(G).copy(modRoleId = modRole))
        val repo = TicketsRepo(db)
        val roles = net.polarsystems.polarbot.db.RolesRepo(db)
        return Env(repo, guilds, scan, gw, TicketService(repo, guilds, net.polarsystems.polarbot.permissions.PingRoles(roles, scan), gw, tr) { clock }, roles)
    }

    private fun key(block: suspend () -> Unit) = assertFailsWith<ModException> { runBlocking { block() } }

    private fun pressFor(user: Long, name: String = "user$user", guild: Long = G, customId: String = ticketOpenCustomId(guild)) =
        FakePress(customId = customId, guildId = guild, channelId = PANEL_CHANNEL, messageId = 800, messageAuthorId = BOT_ID, userId = user, userName = name)

    private fun text(k: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, k, args)

    private fun Env.open(user: Long = ALICE, name: String = "alice"): Long {
        val p = pressFor(user, name)
        runBlocking { svc.handlePress(p) }
        assertEquals(listOf("ack", "followup"), p.events)
        return gw.created.last().let { gw.nextThread - 1 }
    }

    // ---- names and ids ----

    @Test
    fun threadNamesAreSanitisedAndBounded() {
        assertEquals("ticket-alice", ticketThreadName("Alice", 1))
        assertEquals("ticket-alice_b-c", ticketThreadName("Ålice_B.C", 1))
        assertEquals("ticket-x-y", ticketThreadName("  --x!!y--  ", 1))
        assertEquals("ticket-123", ticketThreadName("😀😀", 123), "nothing left: the id")
        assertEquals("ticket-123", ticketThreadName("", 123))
        assertEquals("ticket-" + "a".repeat(80), ticketThreadName("a".repeat(500), 1))
        assertTrue(ticketThreadName("<@everyone>", 1).all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' })
        assertEquals("ticket-everyone", ticketThreadName("<@everyone>", 1))
        assertTrue(ticketThreadName("x".repeat(1000), 1).length <= 100)
    }

    @Test
    fun customIdsAreParsedStrictly() {
        assertEquals("ticket:open:10", ticketOpenCustomId(10))
        assertEquals(10L, parseTicketOpenCustomId("ticket:open:10"))
        assertEquals(Long.MAX_VALUE, parseTicketOpenCustomId(ticketOpenCustomId(Long.MAX_VALUE)))
        for (bad in listOf("", "ticket:", "ticket:open", "ticket:open:", "ticket:open:0", "ticket:open:010", "ticket:open:-1", "ticket:close:10", "ticket:open:1:2", "ticket:open: 1", "rolemenu:10:5", "ticket:open:99999999999999999999")) {
            assertNull(parseTicketOpenCustomId(bad), bad)
        }
    }

    @Test
    fun levelsPerSubcommand() {
        assertEquals(listOf("panel", "close", "add"), TICKET_SUBCOMMANDS)
        assertEquals(Level.ADMIN, ticketRequiredLevel("panel"))
        assertEquals(Level.MOD, ticketRequiredLevel("add"))
        assertEquals(Level.USER, ticketRequiredLevel("close"))
        assertEquals(Level.OWNER, ticketRequiredLevel("nope"))
        assertEquals(Level.OWNER, ticketRequiredLevel(null))
    }

    // ---- panel ----

    @Test
    fun panelPostsTheButtonAndNamesAMissingModRole() = runBlocking {
        val e = env()
        val reply = e.svc.panel(G, PANEL_CHANNEL)
        assertEquals(listOf<Any?>(PANEL_CHANNEL, text("ticket-panel-text"), "Open a ticket", "ticket:open:$G"), e.gw.panels.single())
        assertTrue("https://discord.com/channels/$G/$PANEL_CHANNEL/800" in reply, reply)
        assertFalse("mod-role" in reply)
        val bare = env(modRole = null)
        assertTrue("/scanner mod-role" in bare.svc.panel(G, PANEL_CHANNEL))
    }

    @Test
    fun panelRefusesAChannelTheBotCannotUseAndNamesMissingPermissions() {
        val e = env()
        e.gw.perms = null
        assertEquals("err-ticket-channel-no-access", key { e.svc.panel(G, PANEL_CHANNEL) }.key)
        e.gw.perms = ALL_BITS and Permission.CREATE_PRIVATE_THREADS.rawValue.inv() and Permission.MANAGE_THREADS.rawValue.inv()
        val err = key { e.svc.panel(G, PANEL_CHANNEL) }
        assertEquals("err-ticket-bot-permissions", err.key)
        assertEquals("Create Private Threads, Manage Threads", err.args["missing"])
        val shown = tr.t(Locale.EN, err.key, err.args)
        assertTrue("Create Private Threads" in shown && "Manage Threads" in shown, shown)
        assertEquals(emptyList(), e.gw.panels)
        // Administrator counts for everything.
        e.gw.perms = Permission.ADMINISTRATOR.rawValue
        runBlocking { e.svc.panel(G, PANEL_CHANNEL) }
        assertEquals(1, e.gw.panels.size)
    }

    // ---- opening ----

    @Test
    fun aPressMakesAPrivateThreadPingsTheModRoleOnceAndRecordsIt() = runBlocking {
        val e = env()
        val p = pressFor(ALICE, "Alice")
        e.svc.handlePress(p)
        assertEquals(listOf("ack", "followup"), p.events, "acknowledged first")
        val made = e.gw.created.single()
        assertEquals("ticket-alice", made.name)
        assertEquals(ALICE, made.opener)
        assertEquals(PANEL_CHANNEL, made.channel)
        assertEquals(listOf(MOD_ROLE), made.pingRoles, "the mod role is the only mention that notifies")
        assertTrue("<@&$MOD_ROLE>" in made.text && "<@$ALICE>" in made.text && "/ticket close" in made.text, made.text)
        val t = e.repo.openFor(G, ALICE)!!
        assertEquals(9000L, t.thread)
        assertEquals(PANEL_CHANNEL, t.panelChannel)
        assertEquals(clock, t.openedAt)
        assertEquals(text("ticket-opened", mapOf("link" to "https://discord.com/channels/$G/9000")), p.followups.single())
        // The modlog entry names the member and the thread, nothing else.
        val (channel, embed) = e.gw.modlogs.single()
        assertEquals(LOG, channel)
        assertEquals("Ticket opened", embed.title)
        assertEquals(listOf("Member" to "<@$ALICE>", "Ticket" to "https://discord.com/channels/$G/9000"), embed.fields.map { it.name to it.value })
    }

    @Test
    fun withoutAModRoleNobodyIsPinged() = runBlocking {
        val e = env(modRole = null)
        e.svc.handlePress(pressFor(ALICE))
        val made = e.gw.created.single()
        assertEquals(emptyList(), made.pingRoles)
        assertTrue("No moderator role is set" in made.text, made.text)
    }

    @Test
    fun withoutAnExplicitRoleTheOpeningPingsThePermsModAndAdminRoles() = runBlocking {
        val e = env(modRole = null)
        val roles = e.roles
        roles.setRoleLevel(G, 11, Level.MOD)
        roles.setRoleLevel(G, 12, Level.ADMIN)
        roles.setRoleLevel(G, 13, Level.USER)
        assertFalse("No moderator role is set" in e.svc.panel(G, PANEL_CHANNEL))
        e.svc.handlePress(pressFor(ALICE))
        val made = e.gw.created.single()
        assertEquals(listOf(11L, 12L), made.pingRoles)
        assertTrue("<@&11> <@&12>" in made.text, made.text)
    }

    @Test
    fun theModeratorsAreAddedToTheNewThreadWithoutBotsOrTheOpener() = runBlocking {
        val e = env()
        e.gw.staff = listOf(RoleMember(100, false), RoleMember(101, true), RoleMember(ALICE, false), RoleMember(100, false), RoleMember(BOT_ID, false), RoleMember(102, false))
        e.svc.handlePress(pressFor(ALICE))
        assertEquals(listOf(9000L to 100L, 9000L to 102L), e.gw.staffAdded)
        assertEquals(9000L, e.repo.openFor(G, ALICE)!!.thread)
    }

    @Test
    fun noModRoleMeansNoLookup() = runBlocking {
        val e = env(modRole = null)
        e.gw.staff = listOf(RoleMember(100, false))
        e.svc.handlePress(pressFor(ALICE))
        assertEquals(emptyList(), e.gw.staffAdded)
    }

    @Test
    fun atMostFiftyStaffAreAdded() = runBlocking {
        val e = env()
        e.gw.staff = (1000L until 1080L).map { RoleMember(it, false) }
        e.svc.handlePress(pressFor(ALICE))
        assertEquals((1000L until 1050L).map { 9000L to it }, e.gw.staffAdded)
    }

    @Test
    fun aFailedStaffLookupOrAddDoesNotBreakTheTicket() = runBlocking {
        val e = env()
        e.gw.failStaffLookup = java.io.IOException("timeout")
        val p = pressFor(ALICE)
        e.svc.handlePress(p)
        assertEquals(text("ticket-opened", mapOf("link" to "https://discord.com/channels/$G/9000")), p.followups.single())
        assertEquals(emptyList(), e.gw.deleted)
        assertEquals(9000L, e.repo.openFor(G, ALICE)!!.thread)
        e.gw.failStaffLookup = null
        e.gw.staff = listOf(RoleMember(100, false), RoleMember(101, false))
        e.gw.failStaffAdd = java.io.IOException("boom")
        val q = pressFor(BOB, "bob")
        e.svc.handlePress(q)
        assertEquals(text("ticket-opened", mapOf("link" to "https://discord.com/channels/$G/9001")), q.followups.single())
        assertEquals(emptyList(), e.gw.deleted)
    }

    @Test
    fun aSecondPressIsRefusedWithALinkToTheOpenTicket() = runBlocking {
        val e = env()
        e.svc.handlePress(pressFor(ALICE))
        val again = pressFor(ALICE)
        e.svc.handlePress(again)
        assertEquals(1, e.gw.created.size, "no second thread")
        assertEquals(text("err-ticket-already-open", mapOf("link" to "https://discord.com/channels/$G/9000")), again.followups.single())
        // Someone else can open theirs, and after closing the member can open a new one.
        e.svc.handlePress(pressFor(BOB, "bob"))
        assertEquals(2, e.gw.created.size)
        e.svc.close(G, 9000, ALICE, false, null, {})
        e.svc.handlePress(pressFor(ALICE))
        assertEquals(3, e.gw.created.size)
        assertEquals(9002L, e.repo.openFor(G, ALICE)!!.thread)
    }

    @Test
    fun aTicketWhoseThreadWasDeletedWhileOfflineIsClosedAndANewOneOpens() = runBlocking {
        val e = env()
        e.svc.handlePress(pressFor(ALICE))
        e.gw.gone += 9000L
        e.gw.modlogs.clear()
        val p = pressFor(ALICE)
        e.svc.handlePress(p)
        assertEquals(2, e.gw.created.size)
        assertEquals(TicketStatus.CLOSED, e.repo.byThread(G, 9000)!!.status)
        assertEquals(9001L, e.repo.openFor(G, ALICE)!!.thread)
        assertTrue("https://discord.com/channels/$G/9001" in p.followups.single(), p.followups.single())
        assertEquals(listOf("Ticket closed", "Ticket opened"), e.gw.modlogs.map { it.second.title })
    }

    @Test
    fun aRaceDeletesTheSurplusThread() = runBlocking {
        val e = env()
        // While the thread is being made the member's other ticket gets recorded (as a second process or an old row would).
        e.gw.raceWith = { e.repo.open(G, PANEL_CHANNEL, 1234, ALICE, clock) }
        val p = pressFor(ALICE)
        e.svc.handlePress(p)
        assertEquals(listOf(9000L), e.gw.deleted)
        assertEquals(1234L, e.repo.openFor(G, ALICE)!!.thread)
        assertTrue("https://discord.com/channels/$G/1234" in p.followups.single(), p.followups.single())
    }

    @Test
    fun missingPermissionsAreNamedAndNothingIsCreated() = runBlocking {
        val e = env()
        e.gw.perms = ALL_BITS and Permission.MESSAGE_SEND_IN_THREADS.rawValue.inv()
        val p = pressFor(ALICE)
        e.svc.handlePress(p)
        assertEquals(emptyList(), e.gw.created.toList())
        assertTrue("Send Messages in Threads" in p.followups.single(), p.followups.single())
        assertNull(e.repo.openFor(G, ALICE))
    }

    @Test
    fun aDiscordFailureAnswersInternalErrorAndRecordsNothing() = runBlocking {
        val e = env()
        e.gw.failCreate = ModException.Discord("boom")
        val p = pressFor(ALICE)
        e.svc.handlePress(p)
        assertEquals(text("err-internal"), p.followups.single())
        assertNull(e.repo.openFor(G, ALICE))
        e.gw.failCreate = ModException.BotMissingPermission()
        val q = pressFor(ALICE)
        e.svc.handlePress(q)
        assertEquals(text("err-bot-missing-permission"), q.followups.single())
    }

    @Test
    fun forgedOrForeignPressesAreRefused() = runBlocking {
        val e = env()
        val wrongGuild = pressFor(ALICE, customId = ticketOpenCustomId(G + 1))
        e.svc.handlePress(wrongGuild)
        assertEquals(text("err-ticket-wrong-guild"), wrongGuild.followups.single())
        val garbled = pressFor(ALICE, customId = "ticket:open:abc")
        e.svc.handlePress(garbled)
        assertEquals(text("err-ticket-invalid"), garbled.followups.single())
        val forged = FakePress(customId = ticketOpenCustomId(G), guildId = G, channelId = PANEL_CHANNEL, messageAuthorId = 12345, userId = ALICE)
        e.svc.handlePress(forged)
        assertEquals(text("err-ticket-invalid"), forged.followups.single())
        val dm = FakePress(customId = ticketOpenCustomId(G), guildId = null, userId = null, messageAuthorId = BOT_ID)
        e.svc.handlePress(dm)
        assertEquals(text("err-guild-only"), dm.followups.single())
        val refused = FakePress(customId = ticketOpenCustomId(G), guildId = G, messageAuthorId = BOT_ID, userId = ALICE, ackOk = false)
        e.svc.handlePress(refused)
        assertEquals(listOf("ack"), refused.events)
        assertEquals(emptyList(), e.gw.created.toList())
    }

    @Test
    fun noModlogWithoutALogChannelOrWithAQuietLogLevelAndAFailingPostIsHarmless() = runBlocking {
        val none = env(logChannel = null)
        none.svc.handlePress(pressFor(ALICE))
        assertEquals(emptyList(), none.gw.modlogs.toList())
        assertEquals(1, none.gw.created.size)
        val quiet = env(logLevel = 1)
        quiet.svc.handlePress(pressFor(ALICE))
        assertEquals(emptyList(), quiet.gw.modlogs.toList())
        val failing = env()
        failing.gw.failModlog = IllegalStateException("log channel gone")
        val p = pressFor(ALICE)
        failing.svc.handlePress(p)
        assertTrue("Your ticket is open" in p.followups.single(), "the ticket still opens: ${p.followups}")
    }

    // ---- closing and adding ----

    @Test
    fun theOpenerCloses_recordsReasonArchivesAndLogs() = runBlocking {
        val e = env()
        e.open()
        clock += 3600
        val replies = ArrayList<String>()
        e.svc.close(G, 9000, ALICE, closerIsMod = false, reason = "  solved  ", reply = { replies += it })
        assertEquals(listOf(text("ticket-close-done")), replies)
        val t = e.repo.byThread(G, 9000)!!
        assertEquals(TicketStatus.CLOSED, t.status)
        assertEquals("solved", t.closeReason)
        assertEquals(clock, t.closedAt)
        val (thread, line) = e.gw.closed.single()
        assertEquals(9000L, thread)
        assertTrue("<@$ALICE>" in line && "solved" in line, line)
        val close = e.gw.modlogs.last().second
        assertEquals("Ticket closed", close.title)
        assertEquals(
            listOf("Member" to "<@$ALICE>", "Closed by" to "<@$ALICE>", "Ticket" to "https://discord.com/channels/$G/9000", "Reason" to "solved"),
            close.fields.map { it.name to it.value },
        )
        // Closing twice is refused.
        assertEquals("err-ticket-already-closed", key { e.svc.close(G, 9000, ALICE, false, null, {}) }.key)
    }

    @Test
    fun aModCanCloseSomeoneElsesTicketButAnotherMemberCannot() = runBlocking {
        val e = env()
        e.open()
        val denied = key { e.svc.close(G, 9000, BOB, closerIsMod = false, reason = null, reply = {}) }
        assertEquals("err-ticket-close-denied", denied.key)
        assertEquals(TicketStatus.OPEN, e.repo.byThread(G, 9000)!!.status)
        assertEquals(emptyList(), e.gw.closed.toList())
        e.svc.close(G, 9000, BOB, closerIsMod = true, reason = null, reply = {})
        assertEquals(TicketStatus.CLOSED, e.repo.byThread(G, 9000)!!.status)
        assertEquals(null, e.repo.byThread(G, 9000)!!.closeReason)
        assertEquals("<@$BOB>", e.gw.modlogs.last().second.fields.first { it.name == "Closed by" }.value)
    }

    @Test
    fun closeNeedsATicketThreadAndAShortReason() = runBlocking {
        val e = env()
        e.open()
        assertEquals("err-ticket-not-ticket", key { e.svc.close(G, 4242, ALICE, true, null, {}) }.key)
        assertEquals("err-ticket-not-ticket", key { e.svc.close(G + 1, 9000, ALICE, true, null, {}) }.key, "another guild's thread is no ticket")
        assertEquals("err-ticket-reason-length", key { e.svc.close(G, 9000, ALICE, true, "x".repeat(201), {}) }.key)
        e.svc.close(G, 9000, ALICE, true, "😀".repeat(200), {})
        assertEquals(200, e.repo.byThread(G, 9000)!!.closeReason!!.codePointCount(0, 400))
    }

    @Test
    fun aThreadThatCannotBeArchivedStillClosesTheTicketAfterReplying() = runBlocking {
        val e = env()
        e.open()
        e.gw.failClose = ModException("err-ticket-thread-unavailable")
        val replies = ArrayList<String>()
        e.svc.close(G, 9000, ALICE, false, null, { replies += it })
        assertEquals(1, replies.size)
        assertEquals(TicketStatus.CLOSED, e.repo.byThread(G, 9000)!!.status)
    }

    @Test
    fun addAddsAMemberToAnOpenTicketOnly() = runBlocking {
        val e = env()
        e.open()
        val reply = e.svc.add(G, 9000, BOB)
        assertEquals(listOf(9000L to BOB), e.gw.members)
        assertEquals(text("ticket-add-done", mapOf("user" to "<@$BOB>")), reply)
        assertEquals("err-ticket-not-ticket", key { e.svc.add(G, 4242, BOB) }.key)
        e.gw.failAdd = ModException.BotMissingPermission()
        assertEquals("err-bot-missing-permission", key { e.svc.add(G, 9000, 3) }.key)
        e.svc.close(G, 9000, ALICE, false, null, {})
        assertEquals("err-ticket-already-closed", key { e.svc.add(G, 9000, BOB) }.key)
    }

    // ---- deleted threads ----

    @Test
    fun aDeletedThreadClosesItsTicketOnceAndIsLogged() = runBlocking {
        val e = env()
        e.open()
        e.gw.modlogs.clear()
        e.svc.onThreadDeleted(G, 9000)
        val t = e.repo.byThread(G, 9000)!!
        assertEquals(TicketStatus.CLOSED, t.status)
        assertEquals("thread deleted", t.closeReason)
        assertNull(e.repo.openFor(G, ALICE), "the member can open a new ticket")
        val embed = e.gw.modlogs.single().second
        assertEquals("Ticket closed", embed.title)
        assertTrue(embed.fields.none { it.value!!.contains("discord.com") }, "no link to a thread that is gone")
        assertEquals("The thread was deleted", embed.fields.first { it.name == "Closed by" }.value)
        // Not a ticket, another guild's thread or an already closed ticket: nothing happens.
        e.gw.modlogs.clear()
        e.svc.onThreadDeleted(G, 9000)
        e.svc.onThreadDeleted(G, 1)
        e.svc.onThreadDeleted(G + 1, 9000)
        assertEquals(emptyList(), e.gw.modlogs.toList())
    }

    // ---- /privacy my-data ----

    @Test
    fun myDataListsOnlyTheCallersTickets() {
        val db = openTempDb(tmp)
        val repo = TicketsRepo(db)
        repo.open(G, PANEL_CHANNEL, 1, ALICE, 1_700_000_000)
        repo.close(G, 1, "solved by mod", 1_700_000_500)
        repo.open(G, PANEL_CHANNEL, 2, ALICE, 1_700_100_000)
        repo.open(11, 21, 3, ALICE, 1_700_200_000)
        repo.open(G, PANEL_CHANNEL, 4, BOB, 1_700_300_000)
        val reply = runBlocking {
            net.polarsystems.polarbot.commands.myDataReply(
                net.polarsystems.polarbot.db.PrivacyRepo(db), net.polarsystems.polarbot.db.NotesRepo(db), repo, tr, Locale.EN, ALICE,
            ) { if (it == G) "Polar Lounge" else null }
        }
        val embed = (reply as net.polarsystems.polarbot.commands.PrivacyReply.Embeds).embeds.single()
        val all = embed.title + embed.description + embed.footer!!.text
        assertTrue("(3)" in embed.title!!, embed.title)
        assertTrue("Polar Lounge" in all && "Server 11" in all, all)
        assertTrue("closed <t:1700000500:d>" in all && "solved by mod" in all && "open" in all, all)
        assertTrue("180 days" in all, all)
        assertFalse("1700300000" in all, "another member's ticket leaked: $all")
        // Newest first.
        assertTrue(all.indexOf("1700200000") < all.indexOf("1700100000") && all.indexOf("1700100000") < all.indexOf("1700000000"), all)
        // Someone without tickets (or notes, or punishments) gets the empty text.
        val none = runBlocking {
            net.polarsystems.polarbot.commands.myDataReply(net.polarsystems.polarbot.db.PrivacyRepo(db), net.polarsystems.polarbot.db.NotesRepo(db), repo, tr, Locale.EN, 99) { null }
        }
        assertEquals(net.polarsystems.polarbot.commands.PrivacyReply.Text(text("privacy-my-data-empty")), none)
    }

    @Test
    fun allThreeMyDataEmbedsTogetherFitOneMessage() {
        val db = openTempDb(tmp)
        val repo = TicketsRepo(db)
        val notes = net.polarsystems.polarbot.db.NotesRepo(db)
        val log = net.polarsystems.polarbot.db.ModLogRepo(db)
        val long = "ö😀".repeat(500)
        for (i in 1..30) {
            notes.add(100L + i, ALICE, 99, long, now = 1_700_000_000L + i)
            log.insertModAction(net.polarsystems.polarbot.db.NewModAction(100L + i, 99, ALICE, net.polarsystems.polarbot.db.ModActionKind.BAN, long))
            repo.open(100L + i, 21, 5000L + i, ALICE, 1_700_000_000L + i)
            repo.close(100L + i, 5000L + i, long.take(200), 1_700_000_100L + i)
        }
        val embeds = (
            runBlocking {
                net.polarsystems.polarbot.commands.myDataReply(net.polarsystems.polarbot.db.PrivacyRepo(db), notes, repo, tr, Locale.EN, ALICE) { "S".repeat(100) }
            } as net.polarsystems.polarbot.commands.PrivacyReply.Embeds
            ).embeds
        assertEquals(3, embeds.size)
        val sum = embeds.sumOf { it.length }
        assertTrue(sum <= MessageEmbed.EMBED_MAX_LENGTH_BOT, "embeds total $sum characters")
        net.dv8tion.jda.api.utils.messages.MessageEditBuilder().setEmbeds(embeds).build()
        assertTrue(Regex("latest (\\d+) of 25").containsMatchIn(embeds[2].footer!!.text!!) || embeds[2].footer!!.text!!.contains("latest"), embeds[2].footer!!.text)
    }
}
