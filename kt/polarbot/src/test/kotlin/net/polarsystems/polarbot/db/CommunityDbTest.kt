package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DAY = 86_400L

class CommunityDbTest {
    @TempDir
    lateinit var tmp: Path

    // ---- welcome ----

    @Test
    fun welcomeSettingsDefaultToNothingAndKeepTheTextWhenOff() {
        val repo = WelcomeRepo(openTempDb(tmp))
        assertEquals(WelcomeSettings(), repo.settings(1))
        assertNull(repo.settings(1).postTarget)
        repo.set(1, 5, "  Welcome {user}!  ")
        val on = repo.settings(1)
        assertEquals("Welcome {user}!", on.message)
        assertEquals(5 to "Welcome {user}!", on.postTarget?.let { it.first.toInt() to it.second })
        assertTrue(repo.disable(1))
        assertFalse(repo.disable(1), "already off")
        val off = repo.settings(1)
        assertEquals("Welcome {user}!", off.message, "the text is kept")
        assertNull(off.postTarget)
        // Other guilds are untouched.
        assertEquals(WelcomeSettings(), repo.settings(2))
    }

    @Test
    fun welcomeMessageLengthIsChecked() {
        val repo = WelcomeRepo(openTempDb(tmp))
        assertFailsWith<IllegalArgumentException> { repo.set(1, 5, "   ") }
        assertFailsWith<IllegalArgumentException> { repo.set(1, 5, "x".repeat(WELCOME_MESSAGE_MAX_CHARS + 1)) }
        repo.set(1, 5, "😀".repeat(WELCOME_MESSAGE_MAX_CHARS)) // counted in code points
        assertEquals(WELCOME_MESSAGE_MAX_CHARS, repo.settings(1).message!!.codePointCount(0, repo.settings(1).message!!.length))
    }

    @Test
    fun autoroleIsIndependentOfTheMessageAndClearsWithItsRoleOrChannel() {
        val repo = WelcomeRepo(openTempDb(tmp))
        repo.setAutorole(1, 77)
        assertEquals(77L, repo.settings(1).autoroleId)
        assertFalse(repo.settings(1).enabled, "an auto-role alone does not turn the message on")
        repo.set(1, 5, "hi")
        assertEquals(77L, repo.settings(1).autoroleId, "set keeps the auto-role")
        repo.disable(1)
        assertEquals(77L, repo.settings(1).autoroleId, "off keeps the auto-role")
        assertFalse(repo.clearAutoroleIf(1, 78))
        assertTrue(repo.clearAutoroleIf(1, 77))
        assertNull(repo.settings(1).autoroleId)
        repo.set(1, 5, "hi")
        assertFalse(repo.clearChannelIf(1, 6))
        assertTrue(repo.clearChannelIf(1, 5))
        assertNull(repo.settings(1).channelId)
        assertFalse(repo.settings(1).enabled, "without its channel the message is off")
        repo.setAutorole(1, null)
        assertNull(repo.settings(1).autoroleId)
    }

    // ---- role menus ----

    @Test
    fun roleMenuStoresRolesInOrderAndCapsThemAt25() {
        val repo = RoleMenusRepo(openTempDb(tmp))
        repo.create(1, 5, 900, " Pick ", "  ", now = 10)
        val m = repo.menu(1, 900)!!
        assertEquals("Pick", m.title)
        assertNull(m.description, "a blank description is none")
        assertEquals(emptyList(), m.roles)
        for (i in 1..ROLE_MENU_MAX_ROLES) assertEquals(RoleAdd.ADDED, repo.addRole(1, 900, i.toLong(), "Role $i", null))
        assertEquals(RoleAdd.FULL, repo.addRole(1, 900, 99, "one too many", null))
        assertEquals(RoleAdd.UPDATED, repo.addRole(1, 900, 3, "Renamed", "🎉"), "an existing role is only updated, even when full")
        val roles = repo.menu(1, 900)!!.roles
        assertEquals((1L..25L).toList(), roles.map { it.role })
        assertEquals("Renamed", roles[2].label)
        assertEquals("🎉", roles[2].emoji)
        assertTrue(repo.removeRole(1, 900, 1))
        assertFalse(repo.removeRole(1, 900, 1))
        assertEquals(RoleAdd.ADDED, repo.addRole(1, 900, 99, "now there is room", null))
        assertEquals(99L, repo.menu(1, 900)!!.roles.last().role, "a new role goes last")
    }

    @Test
    fun aMenuBelongsToItsGuild() {
        val repo = RoleMenusRepo(openTempDb(tmp))
        repo.create(1, 5, 900, "Pick", null)
        assertNull(repo.menu(2, 900), "another guild does not see it")
        assertEquals(RoleAdd.NO_MENU, repo.addRole(2, 900, 1, "x", null))
        assertFalse(repo.removeRole(2, 900, 1))
        assertFalse(repo.deleteMenu(2, 900))
        assertEquals(0, repo.deleteChannel(2, 5))
        assertEquals("Pick", repo.menu(1, 900)!!.title)
    }

    @Test
    fun menusGoWithTheirChannelRolesAndTheGuild() {
        val db = openTempDb(tmp)
        val repo = RoleMenusRepo(db)
        repo.create(1, 5, 900, "A", null)
        repo.create(1, 6, 901, "B", null)
        for (m in listOf(900L, 901L)) {
            repo.addRole(1, m, 10, "ten", null)
            repo.addRole(1, m, 11, "eleven", null)
        }
        assertEquals(listOf(900L, 901L), repo.menusWithRole(1, 10).sorted())
        assertEquals(2, repo.deleteRoleEverywhere(1, 10))
        assertEquals(listOf(11L), repo.menu(1, 900)!!.roles.map { it.role })
        assertEquals(1, repo.deleteChannel(1, 5))
        assertNull(repo.menu(1, 900))
        assertEquals(0L, db.count("SELECT COUNT(*) FROM role_menu_roles WHERE message_id = 900"))
        assertEquals("B", repo.menu(1, 901)!!.title)
        assertTrue(repo.deleteMenu(1, 901))
        assertEquals(0L, db.count("SELECT COUNT(*) FROM role_menu_roles"))
    }

    @Test
    fun menuTextIsValidated() {
        val repo = RoleMenusRepo(openTempDb(tmp))
        assertFailsWith<IllegalArgumentException> { repo.create(1, 5, 900, " ", null) }
        assertFailsWith<IllegalArgumentException> { repo.create(1, 5, 900, "x".repeat(ROLE_MENU_TITLE_MAX + 1), null) }
        repo.create(1, 5, 900, "ok", null)
        assertFailsWith<IllegalArgumentException> { repo.addRole(1, 900, 1, " ", null) }
        assertFailsWith<IllegalArgumentException> { repo.addRole(1, 900, 1, "x".repeat(ROLE_MENU_LABEL_MAX + 1), null) }
    }

    // ---- tickets ----

    @Test
    fun oneOpenTicketPerMemberAndGuild() {
        val repo = TicketsRepo(openTempDb(tmp))
        assertTrue(repo.open(1, 5, 1000, 7, now = 100) is TicketOpen.Opened)
        assertEquals(TicketOpen.AlreadyOpen(1000), repo.open(1, 5, 1001, 7), "a second ticket is refused")
        assertTrue(repo.open(2, 5, 1002, 7) is TicketOpen.Opened, "another guild is separate")
        assertTrue(repo.open(1, 5, 1003, 8) is TicketOpen.Opened, "another member is separate")
        assertEquals(1000L, repo.openFor(1, 7)!!.thread)
        assertEquals(2L, repo.openCount(1))
        val closed = repo.close(1, 1000, "  done  ", now = 200)!!
        assertEquals(TicketStatus.OPEN, closed.status, "close returns the ticket as it was")
        val after = repo.byThread(1, 1000)!!
        assertEquals(TicketStatus.CLOSED, after.status)
        assertEquals(200L, after.closedAt)
        assertEquals("done", after.closeReason)
        assertNull(repo.close(1, 1000, null), "already closed")
        assertNull(repo.close(2, 1000, null), "another guild's ticket")
        assertNull(repo.openFor(1, 7))
        assertTrue(repo.open(1, 5, 1004, 7) is TicketOpen.Opened, "after closing, a new one may be opened")
    }

    @Test
    fun ticketReasonIsBoundedAndBlankIsNone() {
        val repo = TicketsRepo(openTempDb(tmp))
        repo.open(1, 5, 1000, 7)
        assertFailsWith<IllegalArgumentException> { repo.close(1, 1000, "x".repeat(TICKET_REASON_MAX_CHARS + 1)) }
        assertEquals(TicketStatus.OPEN, repo.byThread(1, 1000)!!.status, "a refused reason closes nothing")
        repo.close(1, 1000, "   ")
        assertNull(repo.byThread(1, 1000)!!.closeReason)
    }

    @Test
    fun closedTicketsArePurgedAfter180DaysAndOpenOnesNever() {
        val db = openTempDb(tmp)
        val repo = TicketsRepo(db)
        repo.open(1, 5, 1000, 7, now = 0)
        repo.open(1, 5, 1001, 8, now = 0)
        repo.open(1, 5, 1002, 9, now = 0)
        repo.close(1, 1000, null, now = 10 * DAY)
        repo.close(1, 1001, "r", now = 100 * DAY)
        val now = 10 * DAY + 180 * DAY + 1
        assertEquals(1, repo.purge(now), "only the ticket closed more than 180 days ago")
        assertNull(repo.byThread(1, 1000))
        assertEquals(TicketStatus.CLOSED, repo.byThread(1, 1001)!!.status)
        assertEquals(TicketStatus.OPEN, repo.byThread(1, 1002)!!.status, "an open ticket is never purged")
        assertEquals(0, repo.purge(now))
        // The hourly job does it.
        assertEquals(1, Lifecycle(db, now = { 100 * DAY + 180 * DAY + 1 }).purgeOnce())
        assertNull(repo.byThread(1, 1001))
    }

    @Test
    fun myTicketsListsOnlyTheCallersOwn() {
        val repo = TicketsRepo(openTempDb(tmp))
        repo.open(1, 5, 1000, 7, now = 100)
        repo.close(1, 1000, "solved", now = 200)
        repo.open(2, 5, 1001, 7, now = 300)
        repo.open(1, 5, 1002, 8, now = 400)
        val (total, rows) = repo.myTickets(7)
        assertEquals(2L, total)
        assertEquals(listOf(2L, 1L), rows.map { it.guild }, "newest first")
        assertEquals(TicketStatus.CLOSED, rows[1].status)
        assertEquals("solved", rows[1].closeReason)
        assertEquals(0L, repo.myTickets(99).first)
    }

    @Test
    fun discardAndThreadLookupAreGuildScoped() {
        val repo = TicketsRepo(openTempDb(tmp))
        repo.open(1, 5, 1000, 7)
        assertNull(repo.byThread(2, 1000))
        assertFalse(repo.discard(2, 1000))
        assertTrue(repo.discard(1, 1000))
        assertNull(repo.byThread(1, 1000))
    }

    // ---- lifecycle ----

    @Test
    fun deletedChannelAndRoleCleanUpWelcomeAndMenus() {
        val db = openTempDb(tmp)
        val welcome = WelcomeRepo(db)
        val menus = RoleMenusRepo(db)
        val lifecycle = Lifecycle(db)
        welcome.set(1, 5, "hi")
        welcome.setAutorole(1, 77)
        menus.create(1, 5, 900, "A", null)
        menus.create(1, 6, 901, "B", null)
        menus.addRole(1, 901, 77, "seventy-seven", null)
        menus.addRole(1, 901, 78, "seventy-eight", null)
        lifecycle.onRoleDelete(1, 77)
        assertNull(welcome.settings(1).autoroleId)
        assertEquals(listOf(78L), menus.menu(1, 901)!!.roles.map { it.role })
        lifecycle.onChannelDelete(1, 5)
        assertNull(menus.menu(1, 900))
        assertFalse(welcome.settings(1).enabled)
        assertEquals("B", menus.menu(1, 901)!!.title, "another channel's menu stays")
        lifecycle.onGuildLeave(1)
        assertNull(menus.menu(1, 901))
        assertEquals(WelcomeSettings(), welcome.settings(1))
    }
}
