package net.polarsystems.polarbot.community

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.WelcomeRepo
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

private const val NEWCOMER = 77L
private const val AUTOROLE = 300L

class WelcomeTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = Translator()

    private class Env(val repo: WelcomeRepo, val gw: FakeCommunity, val svc: WelcomeService, val limiter: FailureLimiter, var raid: Boolean = false)

    private fun env(clock: () -> Long = { 0 }): Env {
        val repo = WelcomeRepo(openTempDb(tmp))
        val gw = FakeCommunity(rolesView(AUTOROLE to plain()))
        val limiter = FailureLimiter(clock = clock)
        lateinit var e: Env
        val svc = WelcomeService(repo, gw, tr, { e.raid }, limiter)
        e = Env(repo, gw, svc, limiter)
        return e
    }

    // ---- placeholders ----

    @Test
    fun placeholdersAreFilledInOnePass() {
        val r = renderWelcome("Hi {user}, welcome to {server}! You are member #{count}. {unknown} {user}", NEWCOMER, "Polar Lounge", 42)
        assertEquals("Hi <@77>, welcome to Polar Lounge! You are member #42. {unknown} <@77>", r.text)
        assertTrue(r.mentionsUser)
        // A server name that looks like a placeholder is not expanded again.
        assertEquals("welcome to {user}", renderWelcome("welcome to {server}", NEWCOMER, "{user}", 1).text)
        assertFalse(renderWelcome("welcome to {server}", NEWCOMER, "{user}", 1).mentionsUser)
        assertFalse(renderWelcome("no placeholders", NEWCOMER, "x", 1).mentionsUser)
        assertFalse(renderWelcome("{server} {count}", NEWCOMER, "x", 1).mentionsUser)
    }

    @Test
    fun theRenderedTextFitsDiscord() {
        val r = renderWelcome("{server}".repeat(125), NEWCOMER, "n".repeat(100), 1)
        assertTrue(r.text.length <= 2000, "${r.text.length}")
        val emoji = renderWelcome("{server}".repeat(125), NEWCOMER, "😀".repeat(50), 1)
        assertTrue(emoji.text.length <= 2000)
    }

    // ---- joins ----

    @Test
    fun aJoinPostsTheMessageAndPingsOnlyTheNewMemberWhenUserIsUsed() = runBlocking {
        val e = env()
        e.repo.set(GUILD, CHANNEL, "Welcome {user} to {server} ({count})")
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
        assertEquals(listOf(Triple(CHANNEL, "Welcome <@77> to Polar <Lounge> (42)", NEWCOMER as Long?)), e.gw.welcomes)
        e.repo.set(GUILD, CHANNEL, "Welcome to {server}")
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
        assertEquals(Triple(CHANNEL, "Welcome to Polar <Lounge>", null as Long?), e.gw.welcomes.last(), "no {user}: nobody is pinged")
    }

    @Test
    fun nothingHappensWithoutSettingsOrWhenOffOrForBots() = runBlocking {
        val e = env()
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
        e.repo.set(GUILD, CHANNEL, "hi")
        e.svc.onJoin(GUILD, NEWCOMER, isBot = true)
        assertEquals(emptyList(), e.gw.welcomes, "bots are skipped")
        e.repo.disable(GUILD)
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
        assertEquals(emptyList(), e.gw.welcomes)
        assertEquals(emptyList(), e.gw.added)
        assertEquals(emptyList(), e.gw.freshRequests, "no Discord reads for a guild that uses nothing")
    }

    @Test
    fun raidModeSkipsTheMessageAndTheRole() = runBlocking {
        val e = env()
        e.repo.set(GUILD, CHANNEL, "hi")
        e.repo.setAutorole(GUILD, AUTOROLE)
        e.raid = true
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
        assertEquals(emptyList(), e.gw.welcomes, "no welcome spam during a raid")
        assertEquals(emptyList(), e.gw.added, "no role for raiders")
        e.raid = false
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
        assertEquals(1, e.gw.welcomes.size)
        assertEquals(listOf(Triple(NEWCOMER, AUTOROLE, WELCOME_AUDIT_REASON)), e.gw.added)
    }

    @Test
    fun aPendingMemberGetsTheMessageButTheRoleOnlyAfterScreening() = runBlocking {
        val e = env()
        e.repo.set(GUILD, CHANNEL, "hi")
        e.repo.setAutorole(GUILD, AUTOROLE)
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false, pending = true)
        assertEquals(1, e.gw.welcomes.size)
        assertEquals(emptyList(), e.gw.added, "no role while in Membership Screening")
        e.svc.onScreeningPassed(GUILD, NEWCOMER, isBot = false)
        assertEquals(listOf(Triple(NEWCOMER, AUTOROLE, WELCOME_AUDIT_REASON)), e.gw.added)
        assertEquals(1, e.gw.welcomes.size, "the message is not posted twice")
    }

    /** What Bot does on a raw GUILD_MEMBER_UPDATE: the guard first, then the role. */
    private suspend fun Env.rawUpdate(user: Long, pending: Boolean) {
        if (svc.screeningPassedUpdate(GUILD, user, pending)) svc.onScreeningPassed(GUILD, user, isBot = false)
    }

    @Test
    fun aPendingJoinThenARawUpdateGivesExactlyOneRole() = runBlocking {
        val e = env()
        e.repo.setAutorole(GUILD, AUTOROLE)
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false, pending = true)
        e.rawUpdate(NEWCOMER, pending = true)
        assertEquals(emptyList(), e.gw.added, "still pending")
        e.rawUpdate(NEWCOMER, pending = false)
        assertEquals(listOf(Triple(NEWCOMER, AUTOROLE, WELCOME_AUDIT_REASON)), e.gw.added)
        e.rawUpdate(NEWCOMER, pending = false)
        assertEquals(1, e.gw.added.size, "a second identical update does nothing")
    }

    @Test
    fun aMemberWhoWasNeverPendingIsNotAffected() = runBlocking {
        val e = env()
        e.repo.setAutorole(GUILD, AUTOROLE)
        e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
        e.gw.added.clear()
        e.rawUpdate(NEWCOMER, pending = false)
        e.rawUpdate(999, pending = false)
        assertEquals(emptyList(), e.gw.added)
    }

    @Test
    fun aPendingMemberIsForgottenAfterTheTtl() = runBlocking {
        var now = 0L
        val repo = WelcomeRepo(openTempDb(tmp))
        val svc = WelcomeService(repo, FakeCommunity(rolesView(AUTOROLE to plain())), tr, { false }, clock = { now })
        svc.onJoin(GUILD, NEWCOMER, isBot = false, pending = true)
        now = PENDING_TTL_MS + 1
        assertFalse(svc.screeningPassedUpdate(GUILD, NEWCOMER, false))
    }

    @Test
    fun passingScreeningFollowsTheSameChecksAsAJoin() = runBlocking {
        val e = env()
        e.svc.onScreeningPassed(GUILD, NEWCOMER, isBot = false)
        assertEquals(emptyList(), e.gw.added, "no auto-role configured")
        e.repo.setAutorole(GUILD, AUTOROLE)
        e.svc.onScreeningPassed(GUILD, NEWCOMER, isBot = true)
        assertEquals(emptyList(), e.gw.added, "bots are skipped")
        e.raid = true
        e.svc.onScreeningPassed(GUILD, NEWCOMER, isBot = false)
        assertEquals(emptyList(), e.gw.added, "raid mode skips the role")
        e.raid = false
        e.gw.view = rolesView(AUTOROLE to RoleInfo(3, Permission.ADMINISTRATOR.rawValue))
        e.svc.onScreeningPassed(GUILD, NEWCOMER, isBot = false)
        assertEquals(emptyList(), e.gw.added, "a dangerous role is never given")
        e.gw.view = rolesView(AUTOROLE to plain(11))
        e.svc.onScreeningPassed(GUILD, NEWCOMER, isBot = false)
        assertEquals(emptyList(), e.gw.added, "a role above the bot is never given")
    }

    @Test
    fun anUnknownRaidStateDoesNothing() = runBlocking {
        val repo = WelcomeRepo(openTempDb(tmp))
        val gw = FakeCommunity(rolesView(AUTOROLE to plain()))
        repo.set(GUILD, CHANNEL, "hi")
        WelcomeService(repo, gw, tr, { error("db down") }).onJoin(GUILD, NEWCOMER, false)
        assertEquals(emptyList(), gw.welcomes)
    }

    // ---- auto-role hierarchy ----

    @Test
    fun theAutoroleIsGivenOnlyWhenTheBotMayHandItOut() = runBlocking {
        val cases = listOf(
            "below the bot" to (plain(3) to true),
            "at the bot's position" to (plain(10) to false),
            "above the bot" to (plain(11) to false),
            "dangerous: administrator" to (RoleInfo(3, Permission.ADMINISTRATOR.rawValue) to false),
            "dangerous: mention everyone" to (RoleInfo(3, Permission.MESSAGE_MENTION_EVERYONE.rawValue) to false),
            "managed by an integration" to (RoleInfo(3, 0, managed = true) to false),
            "harmless permissions" to (RoleInfo(3, Permission.MESSAGE_SEND.rawValue or Permission.VOICE_CONNECT.rawValue) to true),
        )
        for ((name, c) in cases) {
            val e = env()
            e.gw.view = rolesView(AUTOROLE to c.first)
            e.repo.setAutorole(GUILD, AUTOROLE)
            e.svc.onJoin(GUILD, NEWCOMER, isBot = false)
            assertEquals(if (c.second) 1 else 0, e.gw.added.size, name)
        }
    }

    @Test
    fun theAutoroleNeedsManageRolesAndTheRoleToStillExist() = runBlocking {
        val e = env()
        e.repo.setAutorole(GUILD, AUTOROLE)
        e.gw.view = rolesView(AUTOROLE to plain(), botPermissions = Permission.MESSAGE_SEND.rawValue)
        e.svc.onJoin(GUILD, NEWCOMER, false)
        assertEquals(emptyList(), e.gw.added, "the bot lacks Manage Roles")
        e.gw.view = rolesView(botPermissions = Permission.ADMINISTRATOR.rawValue)
        e.svc.onJoin(GUILD, NEWCOMER, false)
        assertEquals(emptyList(), e.gw.added, "the role no longer exists")
        e.gw.view = rolesView(AUTOROLE to plain(), botPermissions = Permission.ADMINISTRATOR.rawValue)
        e.svc.onJoin(GUILD, NEWCOMER, false)
        assertEquals(1, e.gw.added.size, "Administrator implies Manage Roles")
    }

    @Test
    fun aFailingMessageDoesNotStopTheRoleAndNothingIsRetried() = runBlocking {
        val e = env()
        e.repo.set(GUILD, CHANNEL, "hi")
        e.repo.setAutorole(GUILD, AUTOROLE)
        e.gw.failPost = ModException.BotMissingPermission()
        e.svc.onJoin(GUILD, NEWCOMER, false)
        assertEquals(1, e.gw.added.size, "the role is still given")
        assertEquals(emptyList(), e.gw.welcomes)
        // A failing role does not throw either, and is not retried within the join.
        e.gw.failPost = null
        e.gw.failAddAll = ModException.BotMissingPermission()
        e.svc.onJoin(GUILD, NEWCOMER, false)
        assertEquals(1, e.gw.welcomes.size)
        assertEquals(1, e.gw.added.size)
    }

    // ---- failure logging ----

    @Test
    fun failuresAreLoudAtMostOncePerGuildPerHour() {
        var now = 0L
        val l = FailureLimiter(clock = { now })
        assertTrue(l.shouldLog(1))
        assertFalse(l.shouldLog(1))
        assertTrue(l.shouldLog(2), "another guild has its own hour")
        now = WELCOME_FAILURE_LOG_INTERVAL_MS - 1
        assertFalse(l.shouldLog(1))
        now = WELCOME_FAILURE_LOG_INTERVAL_MS
        assertTrue(l.shouldLog(1))
        l.forget(1)
        assertTrue(l.shouldLog(1))
    }

    // ---- /welcome ----

    @Test
    fun setValidatesTheChannelAndTurnsTheMessageOn() = runBlocking {
        val e = env()
        e.gw.canPost[CHANNEL] = false
        assertEquals("err-welcome-channel-no-access", assertFailsWith<ModException> { e.svc.set(GUILD, CHANNEL, "hi") }.key)
        assertEquals("err-welcome-message-length", assertFailsWith<ModException> { e.svc.set(GUILD, 21, "  ") }.key)
        assertEquals("err-welcome-message-length", assertFailsWith<ModException> { e.svc.set(GUILD, 21, "x".repeat(1001)) }.key)
        assertEquals(null, e.repo.settings(GUILD).message, "nothing was stored")
        val reply = e.svc.set(GUILD, 21, "Welcome {user}!")
        assertTrue("<#21>" in reply && "mentions the new member" in reply, reply)
        assertFalse("mentions the new member" in e.svc.set(GUILD, 21, "Welcome!"))
        assertTrue(e.repo.settings(GUILD).enabled)
    }

    @Test
    fun offKeepsTheTextAndSaysWhenItWasAlreadyOff() = runBlocking {
        val e = env()
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "welcome-off-already"), e.svc.off(GUILD))
        e.svc.set(GUILD, 21, "hi")
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "welcome-off-done"), e.svc.off(GUILD))
        assertEquals("hi", e.repo.settings(GUILD).message)
    }

    @Test
    fun testShowsAPreviewForTheCallerAndPostsNothing() = runBlocking {
        val e = env()
        assertTrue("No welcome message is set" in e.svc.test(GUILD, 5))
        e.svc.set(GUILD, 21, "Hi {user}, welcome to {server}! #{count}")
        e.svc.setAutorole(GUILD, AUTOROLE)
        val text = e.svc.test(GUILD, 5)
        assertTrue("Hi <@5>, welcome to Polar <Lounge>! #42" in text, text)
        assertTrue("<#21>" in text && "<@&300>" in text, text)
        assertEquals(emptyList(), e.gw.welcomes, "nothing is posted")
        e.gw.canPost[21] = false
        assertTrue("can't post" in e.svc.test(GUILD, 5))
        e.svc.off(GUILD)
        assertTrue("is off" in e.svc.test(GUILD, 5))
    }

    @Test
    fun autoroleIsCheckedFreshAtSetAndClearedWithAutoroleOff() = runBlocking {
        val e = env()
        e.gw.view = rolesView(AUTOROLE to plain(11))
        assertEquals("err-role-above-bot", assertFailsWith<ModException> { e.svc.setAutorole(GUILD, AUTOROLE) }.key)
        e.gw.view = rolesView(AUTOROLE to RoleInfo(2, Permission.BAN_MEMBERS.rawValue))
        assertEquals("err-role-dangerous", assertFailsWith<ModException> { e.svc.setAutorole(GUILD, AUTOROLE) }.key)
        assertEquals("err-role-everyone", assertFailsWith<ModException> { e.svc.setAutorole(GUILD, GUILD) }.key)
        assertEquals("err-role-missing", assertFailsWith<ModException> { e.svc.setAutorole(GUILD, 12345) }.key)
        assertNull(e.repo.settings(GUILD).autoroleId)
        e.gw.view = rolesView(AUTOROLE to plain())
        assertTrue("<@&300>" in e.svc.setAutorole(GUILD, AUTOROLE))
        assertEquals(listOf(true, true, true, true, true), e.gw.freshRequests, "set always reads the roles over HTTP")
        assertEquals(AUTOROLE, e.repo.settings(GUILD).autoroleId)
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "welcome-autorole-off-done"), e.svc.clearAutorole(GUILD))
        assertEquals(tr.t(net.polarsystems.i18n.Locale.EN, "welcome-autorole-off-already"), e.svc.clearAutorole(GUILD))
    }

    @Test
    fun everyDangerousPermissionIsRefused() {
        val view = { p: Permission -> rolesView(AUTOROLE to RoleInfo(2, p.rawValue)) }
        for (p in listOf(
            Permission.ADMINISTRATOR, Permission.MANAGE_SERVER, Permission.MANAGE_ROLES, Permission.MANAGE_CHANNEL,
            Permission.BAN_MEMBERS, Permission.KICK_MEMBERS, Permission.MODERATE_MEMBERS,
            Permission.MESSAGE_MANAGE, Permission.MESSAGE_MENTION_EVERYONE,
            Permission.MANAGE_THREADS, Permission.MANAGE_WEBHOOKS, Permission.VIEW_AUDIT_LOGS, Permission.NICKNAME_MANAGE,
            Permission.VOICE_MOVE_OTHERS, Permission.VOICE_MUTE_OTHERS, Permission.VOICE_DEAF_OTHERS,
            Permission.MANAGE_GUILD_EXPRESSIONS, Permission.MANAGE_EVENTS,
        )) assertEquals(RoleProblem.DANGEROUS, roleProblem(GUILD, AUTOROLE, view(p)), p.name)
        assertEquals(null, roleProblem(GUILD, AUTOROLE, view(Permission.MESSAGE_SEND)))
        assertEquals(18, DANGEROUS_PERMISSIONS.size)
    }
}
