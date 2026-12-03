package net.polarsystems.polarbot.community

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.buttons.Button
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.commands.menuMessageOption
import net.polarsystems.polarbot.db.RoleMenu
import net.polarsystems.polarbot.db.RoleMenusRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.RoleInfo
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val A = 301L
private const val B = 302L
private const val C = 303L
private const val OTHER = 399L // a role the member has that is not in the menu
private const val MENU = 700L

class RoleMenuTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = Translator()

    private class Env(val repo: RoleMenusRepo, val gw: FakeCommunity, val svc: RoleMenuService)

    /** By default every clock reading is 10 s after the last, so no press ever meets the cooldown. */
    private fun env(clock: () -> Long = run { var t = 0L; { t += 10_000; t } }): Env {
        val repo = RoleMenusRepo(openTempDb(tmp))
        val gw = FakeCommunity(rolesView(A to plain(), B to plain(), C to plain(), OTHER to plain()))
        return Env(repo, gw, RoleMenuService(repo, gw, tr, clock))
    }

    /** A menu with [A], [B] and [C]; the gateway has seen the posts and edits of setting it up. */
    private fun Env.menu(): Env {
        runBlocking {
            svc.create(GUILD, CHANNEL, "Pick", "Choose", )
            svc.add(GUILD, MENU, A, "Alpha", null, null)
            svc.add(GUILD, MENU, B, "Beta", "Beta label", "🎉")
            svc.add(GUILD, MENU, C, "Gamma", null, null)
        }
        gw.edited.clear()
        gw.added.clear()
        return this
    }

    private fun key(block: suspend () -> Unit) = assertFailsWith<ModException> { runBlocking { block() } }.key

    // ---- create / add / remove ----

    @Test
    fun createPostsAnEmptyMenuAndStoresIt() = runBlocking {
        val e = env()
        val reply = e.svc.create(GUILD, CHANNEL, " Pick ", "  Choose wisely ")
        assertTrue("https://discord.com/channels/$GUILD/$CHANNEL/$MENU" in reply && "message:$MENU" in reply, reply)
        val posted = e.gw.posted.single()
        assertEquals("Pick", posted.title)
        assertEquals("Choose wisely", posted.description)
        assertEquals(emptyList(), posted.roles)
        assertEquals("Pick", e.repo.menu(GUILD, MENU)!!.title)
        // A channel the bot can't post in, or bad text, posts nothing.
        e.gw.canPost[CHANNEL] = false
        assertEquals("err-rolemenu-channel-no-access", key { e.svc.create(GUILD, CHANNEL, "x", null) })
        e.gw.canPost[CHANNEL] = true
        assertEquals("err-rolemenu-text", key { e.svc.create(GUILD, CHANNEL, " ", null) })
        assertEquals("err-rolemenu-text", key { e.svc.create(GUILD, CHANNEL, "x".repeat(257), null) })
        assertEquals("err-rolemenu-text", key { e.svc.create(GUILD, CHANNEL, "x", "y".repeat(2001)) })
        assertEquals(1, e.gw.posted.size)
    }

    @Test
    fun addStoresTheRoleRerendersAndNamesTheCount() = runBlocking {
        val e = env()
        e.svc.create(GUILD, CHANNEL, "Pick", null)
        val first = e.svc.add(GUILD, MENU, A, "Alpha", null, null)
        assertTrue("<@&$A>" in first && "1 of 25" in first, first)
        val second = e.svc.add(GUILD, MENU, B, "Beta", "  Custom  ", "🎉")
        assertTrue("2 of 25" in second, second)
        val shown = e.gw.edited.last()
        assertEquals(listOf("Alpha", "Custom"), shown.roles.map { it.label }, "the default label is the role's name")
        assertEquals(listOf(null, "🎉"), shown.roles.map { it.emoji })
        assertTrue(e.gw.freshRequests.all { it }, "the roles are read over HTTP when added")
        val again = e.svc.add(GUILD, MENU, B, "Beta", "Renamed", null)
        assertTrue("already in the menu" in again, again)
        assertEquals("Renamed", e.repo.menu(GUILD, MENU)!!.roles[1].label)
        assertEquals(3, e.gw.edited.size, "every change re-renders the message")
    }

    @Test
    fun dangerousAndAboveBotRolesAreRefusedAtAdd() {
        val e = env()
        runBlocking { e.svc.create(GUILD, CHANNEL, "Pick", null) }
        val cases = mapOf(
            "admin" to (RoleInfo(2, Permission.ADMINISTRATOR.rawValue) to "err-role-dangerous"),
            "manage roles" to (RoleInfo(2, Permission.MANAGE_ROLES.rawValue) to "err-role-dangerous"),
            "kick" to (RoleInfo(2, Permission.KICK_MEMBERS.rawValue) to "err-role-dangerous"),
            "moderate" to (RoleInfo(2, Permission.MODERATE_MEMBERS.rawValue) to "err-role-dangerous"),
            "manage messages" to (RoleInfo(2, Permission.MESSAGE_MANAGE.rawValue) to "err-role-dangerous"),
            "everyone ping" to (RoleInfo(2, Permission.MESSAGE_MENTION_EVERYONE.rawValue) to "err-role-dangerous"),
            "manage threads" to (RoleInfo(2, Permission.MANAGE_THREADS.rawValue) to "err-role-dangerous"),
            "manage webhooks" to (RoleInfo(2, Permission.MANAGE_WEBHOOKS.rawValue) to "err-role-dangerous"),
            "view audit log" to (RoleInfo(2, Permission.VIEW_AUDIT_LOGS.rawValue) to "err-role-dangerous"),
            "manage nicknames" to (RoleInfo(2, Permission.NICKNAME_MANAGE.rawValue) to "err-role-dangerous"),
            "voice move" to (RoleInfo(2, Permission.VOICE_MOVE_OTHERS.rawValue) to "err-role-dangerous"),
            "voice mute" to (RoleInfo(2, Permission.VOICE_MUTE_OTHERS.rawValue) to "err-role-dangerous"),
            "voice deafen" to (RoleInfo(2, Permission.VOICE_DEAF_OTHERS.rawValue) to "err-role-dangerous"),
            "manage expressions" to (RoleInfo(2, Permission.MANAGE_GUILD_EXPRESSIONS.rawValue) to "err-role-dangerous"),
            "manage events" to (RoleInfo(2, Permission.MANAGE_EVENTS.rawValue) to "err-role-dangerous"),
            "above the bot" to (plain(11) to "err-role-above-bot"),
            "at the bot" to (plain(10) to "err-role-above-bot"),
            "managed" to (RoleInfo(2, 0, managed = true) to "err-role-managed"),
        )
        for ((name, c) in cases) {
            e.gw.view = rolesView(A to c.first)
            assertEquals(c.second, key { e.svc.add(GUILD, MENU, A, "x", null, null) }, name)
        }
        e.gw.view = rolesView(A to plain())
        assertEquals("err-role-everyone", key { e.svc.add(GUILD, MENU, GUILD, "x", null, null) })
        assertEquals("err-role-missing", key { e.svc.add(GUILD, MENU, 12345, "x", null, null) })
        e.gw.view = rolesView(A to plain(), botPermissions = 0)
        assertEquals("err-role-bot-cannot-manage", key { e.svc.add(GUILD, MENU, A, "x", null, null) })
        assertEquals(emptyList(), e.repo.menu(GUILD, MENU)!!.roles, "nothing was stored")
    }

    @Test
    fun addErrorsForUnknownMenusFullMenusAndGoneMessages() = runBlocking {
        val e = env()
        assertEquals("err-rolemenu-not-found", key { e.svc.add(GUILD, 555, A, "x", null, null) })
        e.svc.create(GUILD, CHANNEL, "Pick", null)
        e.gw.view = RolesView(listOf(BOT_ROLE), rolesView().roles + (1..26).associate { (1000L + it) to plain() })
        for (i in 1..25) e.svc.add(GUILD, MENU, 1000L + i, "r$i", null, null)
        assertEquals("err-rolemenu-full", key { e.svc.add(GUILD, MENU, 1026, "r26", null, null) })
        // The message was deleted by hand: the next change finds out and drops the menu.
        e.gw.editResult = false
        assertEquals("err-rolemenu-message-gone", key { e.svc.remove(GUILD, MENU, 1001) })
        assertNull(e.repo.menu(GUILD, MENU))
        assertEquals("err-rolemenu-not-found", key { e.svc.remove(GUILD, MENU, 1002) })
    }

    @Test
    fun removeTakesTheRoleOutAndRerenders() = runBlocking {
        val e = env().menu()
        assertTrue("<@&$B>" in e.svc.remove(GUILD, MENU, B))
        assertEquals(listOf(A, C), e.gw.edited.single().roles.map { it.role })
        assertEquals("err-rolemenu-role-not-in-menu", key { e.svc.remove(GUILD, MENU, B) })
    }

    @Test
    fun anotherGuildsMenuIsNotFound() = runBlocking {
        val e = env().menu()
        assertEquals("err-rolemenu-not-found", key { e.svc.add(GUILD + 1, MENU, A, "x", null, null) })
        assertEquals("err-rolemenu-not-found", key { e.svc.remove(GUILD + 1, MENU, A) })
    }

    // ---- pressing a button ----

    private fun press(role: Long) = FakePress(customId = roleMenuCustomId(GUILD, role))

    @Test
    fun aPressAddsTheRoleTheMemberLacksAndTouchesNothingElse() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = listOf(B, OTHER)
        val p = press(A)
        e.svc.handlePress(p)
        assertEquals(listOf("ack", "followup"), p.events, "acknowledged before anything else")
        assertEquals(listOf(A), e.gw.added.map { it.second })
        assertEquals(emptyList(), e.gw.removed, "the member's other menu roles stay")
        assertEquals(setOf(A, B, OTHER), e.gw.memberRoles[1]!!.toSet())
        assertEquals("Added: <@&$A>", p.followups.single())
        assertTrue(e.gw.added.all { it.third.contains("Pick") && it.third.contains("member") }, "audit reason names the menu and the member")
    }

    @Test
    fun aPressOnARoleTheMemberHasRemovesOnlyThatRole() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = listOf(A, B, OTHER)
        val p = press(A)
        e.svc.handlePress(p)
        assertEquals(listOf(A), e.gw.removed.map { it.second })
        assertEquals(emptyList(), e.gw.added)
        assertEquals(setOf(B, OTHER), e.gw.memberRoles[1]!!.toSet())
        assertEquals("Removed: <@&$A>", p.followups.single())
        assertTrue(e.gw.removed.single().third.contains("Pick"), "removals carry an audit reason too")
        // Pressing again gives it back: a toggle.
        e.svc.handlePress(press(A))
        assertTrue(A in e.gw.memberRoles[1]!!)
    }

    @Test
    fun aSecondPressInsideTheCooldownIsAnsweredSlowDownAndChangesNothing() = runBlocking {
        var now = 1_000L
        val e = env { now }.menu()
        e.gw.memberRoles[1] = emptyList()
        e.svc.handlePress(press(A))
        assertEquals(listOf(A), e.gw.added.map { it.second })
        now += ROLE_MENU_PRESS_COOLDOWN_MS - 1
        val fast = press(B)
        e.svc.handlePress(fast)
        assertEquals(listOf("ack", "followup"), fast.events)
        assertTrue("Slow down" in fast.followups.single(), fast.followups.single())
        assertEquals(listOf(A), e.gw.added.map { it.second }, "nothing was changed")
        // Another member is not held back, and the first one may press again after the cooldown.
        val other = FakePress(customId = roleMenuCustomId(GUILD, C), userId = 2)
        e.gw.memberRoles[2] = emptyList()
        e.svc.handlePress(other)
        assertEquals(listOf(A, C), e.gw.added.map { it.second })
        now += 1
        e.svc.handlePress(press(B))
        assertEquals(listOf(A, C, B), e.gw.added.map { it.second })
    }

    @Test
    fun aRoleThatBecameDangerousOrTooHighIsNotHandedOut() = runBlocking {
        val e = env().menu()
        e.gw.view = rolesView(
            A to RoleInfo(3, Permission.BAN_MEMBERS.rawValue), // gained a permission after it was added
            B to plain(11), // the bot's role moved below it
            C to plain(),
        )
        e.gw.memberRoles[1] = emptyList()
        for (role in listOf(A, B)) {
            val p = press(role)
            e.svc.handlePress(p)
            assertTrue("Couldn't change: <@&$role>" in p.followups.single(), p.followups.single())
        }
        assertEquals(emptyList(), e.gw.added)
        val ok = press(C)
        e.svc.handlePress(ok)
        assertEquals(listOf(C), e.gw.added.map { it.second })
        // A dangerous role the member already has can still be given up.
        e.gw.memberRoles[1] = listOf(A)
        e.svc.handlePress(press(A))
        assertEquals(listOf(A), e.gw.removed.map { it.second })
    }

    @Test
    fun aDiscordRefusalIsReportedAndChangesNothing() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = listOf(C)
        e.gw.failAddFor += A
        e.gw.failRemoveFor += C
        val add = press(A)
        e.svc.handlePress(add)
        val remove = press(C)
        e.svc.handlePress(remove)
        assertTrue("Couldn't change: <@&$A>" in add.followups.single(), add.followups.single())
        assertTrue("Couldn't change: <@&$C>" in remove.followups.single(), remove.followups.single())
        assertEquals(emptyList(), e.gw.added)
        assertEquals(listOf(C), e.gw.memberRoles[1])
    }

    @Test
    fun aRoleTakenOutOfTheMenuOrNotInItDoesNothing() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = emptyList()
        e.svc.remove(GUILD, MENU, A)
        val old = press(A) // an old message of the menu still shows the button
        e.svc.handlePress(old)
        val forged = press(OTHER)
        e.svc.handlePress(forged)
        assertEquals(emptyList(), e.gw.added)
        val notIn = tr.t(net.polarsystems.i18n.Locale.EN, "err-rolemenu-role-not-in-menu")
        assertEquals(notIn, old.followups.single())
        assertEquals(notIn, forged.followups.single())
    }

    @Test
    fun aMemberWhoLeftIsAnsweredWithNothingChanged() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = null
        val p = press(A)
        e.svc.handlePress(p)
        assertEquals(emptyList(), e.gw.added)
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "rolemenu-result-nothing"), p.followups.single())
    }

    // ---- custom ids and press checks ----

    @Test
    fun customIdsCarryTheGuildAndRoleAndAreParsedStrictly() {
        assertEquals("rolemenu:10:301", roleMenuCustomId(10, 301))
        assertEquals(10L to 301L, parseRoleMenuCustomId("rolemenu:10:301"))
        assertEquals(Long.MAX_VALUE to Long.MAX_VALUE, parseRoleMenuCustomId("rolemenu:${Long.MAX_VALUE}:${Long.MAX_VALUE}"))
        for (bad in listOf("", "rolemenu:", "rolemenu:10", "rolemenu:10:", "rolemenu::5", "rolemenu:0:5", "rolemenu:5:0", "rolemenu:010:5", "rolemenu:-1:5", "rolemenu:1:2:3", "rolemenu: 1:2", "rolemenu:1:2 ", "scan:yes:1:delete:50", "raid:end:1", "rolemenu:99999999999999999999:5", "rolemenu:+1:2", "rolemenu:١٢:3")) {
            assertNull(parseRoleMenuCustomId(bad), bad)
        }
        assertTrue(roleMenuCustomId(Long.MAX_VALUE, Long.MAX_VALUE).length <= 100)
    }

    @Test
    fun aCustomIdOfAnotherGuildIsRejectedAndNothingChanges() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = emptyList()
        val p = FakePress(customId = roleMenuCustomId(GUILD + 1, A))
        e.svc.handlePress(p)
        assertEquals(emptyList(), e.gw.added)
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "err-rolemenu-wrong-guild"), p.followups.single())
        // The same menu pressed from another guild (the message id is looked up in the interaction's guild only).
        val other = FakePress(customId = roleMenuCustomId(GUILD + 1, A), guildId = GUILD + 1)
        e.svc.handlePress(other)
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "err-rolemenu-not-found"), other.followups.single())
        assertEquals(emptyList(), e.gw.added)
    }

    @Test
    fun aMessageOfAnotherAuthorOrAMalformedIdIsInvalid() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = emptyList()
        val forged = FakePress(customId = roleMenuCustomId(GUILD, A), messageAuthorId = 12345)
        e.svc.handlePress(forged)
        val garbled = FakePress(customId = "rolemenu:abc")
        e.svc.handlePress(garbled)
        val oldStyle = FakePress(customId = "rolemenu:$GUILD") // the select menu id of 0.6.0-dev builds
        e.svc.handlePress(oldStyle)
        assertEquals(emptyList(), e.gw.added)
        val invalid = tr.t(net.polarsystems.i18n.Locale.EN, "err-rolemenu-invalid")
        assertEquals(invalid, forged.followups.single())
        assertEquals(invalid, garbled.followups.single())
        assertEquals(invalid, oldStyle.followups.single())
        // A message that has no menu in this guild.
        val unknown = FakePress(customId = roleMenuCustomId(GUILD, A), messageId = 12345)
        e.svc.handlePress(unknown)
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "err-rolemenu-not-found"), unknown.followups.single())
    }

    @Test
    fun aRefusedAcknowledgementDoesNothingAndOutsideAGuildIsRefused() = runBlocking {
        val e = env().menu()
        e.gw.memberRoles[1] = emptyList()
        val refused = FakePress(customId = roleMenuCustomId(GUILD, A), ackOk = false)
        e.svc.handlePress(refused)
        assertEquals(listOf("ack"), refused.events)
        val dm = FakePress(customId = roleMenuCustomId(GUILD, A), guildId = null, userId = null)
        e.svc.handlePress(dm)
        assertEquals(emptyList(), e.gw.added)
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "err-guild-only"), dm.followups.single())
    }

    // ---- JDA rendering and option parsing ----

    @Test
    fun oneButtonPerRoleInRowsOfFiveWithTheGuildAndRoleInEachId() {
        val menu = RoleMenu(
            GUILD, CHANNEL, MENU, "Pick", "Choose",
            listOf(
                net.polarsystems.polarbot.db.RoleMenuEntry(A, "Alpha", null, 0),
                net.polarsystems.polarbot.db.RoleMenuEntry(B, "Beta", "🎉", 1),
                net.polarsystems.polarbot.db.RoleMenuEntry(C, "Gamma", normalizeEmoji("<:party:123456789012345678>"), 2),
            ),
        )
        val rows = menuComponents(menu)
        val buttons = rows.single().components.map { it as Button }
        assertEquals(listOf("rolemenu:$GUILD:$A", "rolemenu:$GUILD:$B", "rolemenu:$GUILD:$C"), buttons.map { it.customId })
        assertEquals(listOf("Alpha", "Beta", "Gamma"), buttons.map { it.label })
        assertEquals("🎉", buttons[1].emoji!!.name)
        assertEquals("party", buttons[2].emoji!!.name)
        val embed = menuEmbed(tr, menu)
        assertEquals("Pick", embed.title)
        assertTrue("🎉 Beta" in embed.description!! && "Choose" in embed.description!!, embed.description)
        assertTrue("Press a button" in embed.footer!!.text!! && "again" in embed.footer!!.text!!, embed.footer!!.text)
        // No roles: no components at all and a hint.
        val empty = menu.copy(roles = emptyList())
        assertEquals(emptyList(), menuComponents(empty))
        assertTrue("/rolemenu add" in menuEmbed(tr, empty).description!!)
    }

    @Test
    fun twentyFiveRolesFitFiveRowsOfFiveAndOneEmbed() {
        val roles = (1..25).map { net.polarsystems.polarbot.db.RoleMenuEntry(1000L + it, "😀".repeat(50), "😀", it) }
        val menu = RoleMenu(GUILD, CHANNEL, MENU, "😀".repeat(100), "d".repeat(2000), roles)
        val rows = menuComponents(menu)
        assertEquals(List(5) { 5 }, rows.map { it.components.size })
        assertEquals(25, rows.flatMap { it.components }.map { (it as Button).customId }.toSet().size, "every button has its own id")
        assertTrue(rows.flatMap { it.components }.all { (it as Button).label.length <= 80 }, "a button label is at most 80 characters")
        val embed = menuEmbed(tr, menu)
        assertTrue(embed.length <= 6000, "${embed.length}")
        assertTrue(embed.description!!.length <= 4096)
        // JDA's own message checks accept it.
        net.dv8tion.jda.api.utils.messages.MessageCreateBuilder().setEmbeds(embed).setComponents(rows).build()
    }

    @Test
    fun emojiAreNormalizedOrRefused() {
        assertEquals("🎉", normalizeEmoji(" 🎉 "))
        assertEquals("<:party:123456789012345678>", normalizeEmoji("<:party:123456789012345678>"))
        assertEquals("<a:dance:123456789012345678>", normalizeEmoji("<a:dance:123456789012345678>"))
        for (bad in listOf("hello", ":party:", "<:x:abc>", "🎉🎉")) assertEquals("err-rolemenu-bad-emoji", assertFailsWith<ModException> { normalizeEmoji(bad) }.key, bad)
    }

    @Test
    fun messageOptionsAcceptAnIdOrALinkOfThisServer() {
        assertEquals(null to 123L, parseMessageRef(" 123 "))
        assertEquals(5L to 9L, parseMessageRef("https://discord.com/channels/5/7/9"))
        assertEquals(5L to 9L, parseMessageRef("https://ptb.discord.com/channels/5/7/9"))
        assertEquals(5L to 9L, parseMessageRef("https://discordapp.com/channels/5/7/9"))
        for (bad in listOf("", "0", "abc", "-1", "https://discord.com/channels/5/7", "https://example.com/channels/5/7/9", "https://discord.com/channels/@me/7/9", "12 34")) assertNull(parseMessageRef(bad), bad)
        assertEquals(9L, menuMessageOption("https://discord.com/channels/10/7/9", 10))
        assertEquals(9L, menuMessageOption("9", 10))
        assertEquals("err-rolemenu-not-found", assertFailsWith<ModException> { menuMessageOption("https://discord.com/channels/11/7/9", 10) }.key)
        assertEquals("err-rolemenu-bad-message", assertFailsWith<ModException> { menuMessageOption("soon", 10) }.key)
    }
}

class RoleBelowInvokerTest {
    private val view = rolesView(301L to plain(3), 302L to plain(5), 303L to plain(8))

    @Test
    fun aRoleMustBeStrictlyBelowTheInvokersHighestRole() {
        assertTrue(roleBelowInvoker(301, listOf(302L), view))
        assertFalse(roleBelowInvoker(302, listOf(302L), view), "the same position is not below")
        assertFalse(roleBelowInvoker(303, listOf(302L), view))
        assertTrue(roleBelowInvoker(302, listOf(301L, 303L), view), "the highest of several counts")
        assertFalse(roleBelowInvoker(301, emptyList(), view), "no roles: nothing is below")
        assertFalse(roleBelowInvoker(999, listOf(303L), view), "an unknown role fails closed")
    }

    @Test
    fun theOwnerMayHandOutAnyRoleAndOthersAreChecked() = runBlocking {
        val gw = FakeCommunity(view)
        gw.memberRoles[1] = listOf(302L)
        requireBelowInvoker(gw, GUILD, 1, invokerIsOwner = false, role = 301)
        assertEquals("err-role-above-you", assertFailsWith<ModException> { requireBelowInvoker(gw, GUILD, 1, false, 303) }.key)
        assertEquals("err-role-above-you", assertFailsWith<ModException> { requireBelowInvoker(gw, GUILD, 2, false, 301) }.key, "not a member: refused")
        requireBelowInvoker(gw, GUILD, 2, invokerIsOwner = true, role = 303)
    }
}
