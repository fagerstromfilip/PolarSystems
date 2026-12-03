package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.ModAction
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.count
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.permissions.HierarchyError
import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val GUILD = 10L
private const val OWNER = 1L
private const val BOT = 2L
private const val MODERATOR = 3L
private const val PLAIN = 4L // member with a low role
private const val ADMIN_MAPPED = 5L // Admin-mapped role sitting below the moderator's role
private const val HIGH = 6L // role above the moderator, below the bot
private const val ABOVE_BOT = 7L

private const val MOD_ROLE = 100L
private const val ADMIN_ROLE = 101L
private const val LOW_ROLE = 102L
private const val HIGH_ROLE = 103L
private const val TOP_ROLE = 104L
private const val BOT_ROLE = 200L

private const val ADMIN_PERM_ROLE = 105L

private val BASE_ROLES = mapOf(
    MOD_ROLE to RoleInfo(5, 0), ADMIN_ROLE to RoleInfo(3, 0), LOW_ROLE to RoleInfo(1, 0), HIGH_ROLE to RoleInfo(7, 0),
    TOP_ROLE to RoleInfo(12, 0), BOT_ROLE to RoleInfo(9, 0), ADMIN_PERM_ROLE to RoleInfo(1, Permission.ADMINISTRATOR.rawValue),
)

private class FakeGateway(
    override val actor: ModActor,
    val members: MutableMap<Long, List<Long>> = mutableMapOf(),
    val cachedRoles: Map<Long, RoleInfo> = BASE_ROLES,
    /** What the HTTP refresh returns. */
    val freshRoles: Map<Long, RoleInfo> = cachedRoles,
    val failWith: ModException? = null,
    val modlogFails: Boolean = false,
) : ModGateway {
    val calls = mutableListOf<String>()
    val posted = mutableListOf<Pair<Long, MessageEmbed>>()
    val audits = mutableListOf<String>()
    var until: Instant? = null
    var deleteSeconds: Int? = null

    override val botUserId = BOT
    override suspend fun guildOwnerId() = OWNER.also { calls += "owner" }
    override suspend fun memberRoleIds(userId: Long) = (if (userId == BOT) listOf(BOT_ROLE) else members[userId]).also { calls += "member:$userId" }
    override suspend fun roles(fresh: Boolean) = (if (fresh) freshRoles else cachedRoles).also { calls += if (fresh) "rolesFresh" else "roles" }

    private fun discord(name: String, target: Long, audit: String) {
        calls += "$name:$target"
        audits += audit
        failWith?.let { throw it }
    }

    override suspend fun ban(target: Long, deleteMessageSeconds: Int, auditReason: String) {
        deleteSeconds = deleteMessageSeconds
        discord("ban", target, auditReason)
    }
    override suspend fun unban(target: Long, auditReason: String) = discord("unban", target, auditReason)
    override suspend fun kick(target: Long, auditReason: String) = discord("kick", target, auditReason)
    override suspend fun timeout(target: Long, until: Instant, auditReason: String) {
        this.until = until
        discord("timeout", target, auditReason)
    }
    override suspend fun untimeout(target: Long, auditReason: String) = discord("untimeout", target, auditReason)
    override suspend fun postModlog(channelId: Long, embed: MessageEmbed) {
        calls += "modlog"
        if (modlogFails) throw IllegalStateException("no access")
        posted += channelId to embed
    }

    val discordCalls get() = calls.filter { it.substringBefore(':') in setOf("ban", "unban", "kick", "timeout", "untimeout") }
}

class FlowTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = CommandDefs.translator
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Waits for the fire-and-forget modlog posts. */
    private fun settle() = runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }
    private val settings = GuildSettings(GUILD, Locale.EN, 99L, 2, null)

    private fun actor(level: Level = Level.MOD, owner: Boolean = false) = when {
        owner -> ModActor(OWNER, "Owner", emptyList(), setOf(Permission.ADMINISTRATOR))
        level == Level.OWNER -> ModActor(MODERATOR, "Mody", listOf(MOD_ROLE), setOf(Permission.ADMINISTRATOR))
        level == Level.USER -> ModActor(MODERATOR, "Mody", listOf(LOW_ROLE), emptySet())
        else -> ModActor(MODERATOR, "Mody", listOf(MOD_ROLE), emptySet())
    }

    private fun members() = mutableMapOf(
        PLAIN to listOf(LOW_ROLE),
        ADMIN_MAPPED to listOf(ADMIN_ROLE),
        HIGH to listOf(HIGH_ROLE),
        ABOVE_BOT to listOf(TOP_ROLE),
        OWNER to emptyList(),
        BOT to listOf(BOT_ROLE),
        MODERATOR to listOf(MOD_ROLE),
    )

    private class Fixture(val db: Db, val deps: ModDeps)

    private fun fixture(): Fixture {
        val db = openTempDb(tmp)
        val roles = RolesRepo(db)
        roles.setRoleLevel(GUILD, MOD_ROLE, Level.MOD)
        roles.setRoleLevel(GUILD, ADMIN_ROLE, Level.ADMIN)
        return Fixture(db, ModDeps(roles, ModLogRepo(db), tr, scope))
    }

    private fun gw(level: Level = Level.MOD, owner: Boolean = false, failWith: ModException? = null, modlogFails: Boolean = false) =
        FakeGateway(actor(level, owner), members(), failWith = failWith, modlogFails = modlogFails)

    private fun run(
        f: Fixture, g: FakeGateway, kind: ModActionKind, target: Long, reason: String? = "spam", duration: Duration? = null,
        settings: GuildSettings = this.settings, deleteSeconds: Int = 0,
    ) = runBlocking { executeAction(f.deps, g, GUILD, settings, kind, target, reason, duration, deleteSeconds) }.also { settle() }

    private fun refusal(f: Fixture, g: FakeGateway, kind: ModActionKind, target: Long, duration: Duration? = null): String =
        assertFailsWith<ModException> { run(f, g, kind, target, duration = duration) }.key

    private fun actions(f: Fixture) = f.db.count("SELECT COUNT(*) FROM mod_actions")

    // ---- ported pure tests (flow.rs) ----

    private val hierErrors = HierarchyError.entries

    @Test
    fun planRejectsLowLevel() {
        for (kind in ModActionKind.ALL) {
            // Level is checked before hierarchy.
            for (h in listOf(null, HierarchyCheck(null), HierarchyCheck(HierarchyError.SELF_TARGET))) {
                val e = assertFailsWith<ModException.InsufficientLevel>("$kind $h") { planAction(kind, Level.USER, h) }
                assertEquals(Level.MOD, e.required)
            }
            for (level in listOf(Level.MOD, Level.ADMIN, Level.OWNER)) {
                planAction(kind, level, HierarchyCheck(null))
                planAction(kind, level, null)
            }
        }
    }

    @Test
    fun planRejectsHierarchyForBanKickTimeout() {
        for (kind in listOf(ModActionKind.BAN, ModActionKind.KICK, ModActionKind.TIMEOUT, ModActionKind.UNTIMEOUT)) {
            for (h in hierErrors) {
                assertEquals(h, assertFailsWith<ModException.Hierarchy> { planAction(kind, Level.OWNER, HierarchyCheck(h)) }.error)
            }
        }
    }

    @Test
    fun warnSkipsOnlyBotRank() {
        planAction(ModActionKind.WARN, Level.MOD, HierarchyCheck(HierarchyError.TARGET_OUTRANKS_BOT))
        for (h in hierErrors.take(4)) {
            assertEquals(h, assertFailsWith<ModException.Hierarchy> { planAction(ModActionKind.WARN, Level.OWNER, HierarchyCheck(h)) }.error)
        }
    }

    @Test
    fun cardActRankMatchesTimeout() {
        val (owner, bot, modr, target) = listOf(1L, 2L, 3L, 4L)
        fun check(actor: Long, actorLevel: Level, targetTop: Long, targetLevel: Level): String? = try {
            planAction(
                ModActionKind.TIMEOUT, actorLevel,
                HierarchyCheck(rankCheck(actor, 5, actorLevel, target, targetTop, targetLevel, bot, 9, owner)),
            )
            null
        } catch (e: ModException) {
            e.key
        }
        assertNull(check(modr, Level.MOD, 1, Level.USER))
        val outranks = ModException.Hierarchy(HierarchyError.TARGET_OUTRANKS_ACTOR).key
        // An Admin-mapped target with lower Discord roles still outranks a Mod presser.
        assertEquals(outranks, check(modr, Level.MOD, 1, Level.ADMIN))
        // A target whose roles sit at or above the presser's.
        assertEquals(outranks, check(modr, Level.MOD, 5, Level.USER))
        // The owner may act on anyone below the bot.
        assertNull(check(owner, Level.OWNER, 5, Level.ADMIN))
        assertEquals(HierarchyError.SELF_TARGET, rankCheck(modr, 5, Level.MOD, modr, 1, Level.USER, bot, 9, owner))
        assertEquals(HierarchyError.TARGET_IS_OWNER, rankCheck(modr, 5, Level.MOD, owner, 1, Level.USER, bot, 9, owner))
    }

    @Test
    fun mergeHierarchyOrdersErrors() {
        val outranks = HierarchyError.TARGET_OUTRANKS_ACTOR
        // Identity checks win over the level check.
        for (h in listOf(HierarchyError.SELF_TARGET, HierarchyError.TARGET_IS_OWNER, HierarchyError.TARGET_IS_BOT)) {
            assertEquals(h, mergeHierarchy(h, outranks))
        }
        // The level check comes before role-rank errors (so /warn cannot skip it).
        assertEquals(outranks, mergeHierarchy(HierarchyError.TARGET_OUTRANKS_BOT, outranks))
        assertEquals(outranks, mergeHierarchy(null, outranks))
        assertEquals(HierarchyError.TARGET_OUTRANKS_BOT, mergeHierarchy(HierarchyError.TARGET_OUTRANKS_BOT, null))
        assertEquals(outranks, mergeHierarchy(outranks, null))
        assertNull(mergeHierarchy(null, null))
    }

    @Test
    fun roleTopsNeedEveryRole() {
        val positions = mapOf(10L to 3L, 11L to 7L)
        assertEquals(listOf(7L, 3L, 0L), roleTops(positions, listOf(11), listOf(10), emptyList())!!.toList())
        assertNull(roleTops(positions, listOf(11), listOf(10), listOf(99)))
        assertNull(roleTops(positions, listOf(99), listOf(10), emptyList()))
    }

    @Test
    fun planUnbanIgnoresHierarchy() {
        for (h in hierErrors) planAction(ModActionKind.UNBAN, Level.MOD, HierarchyCheck(h))
        planAction(ModActionKind.UNBAN, Level.MOD, null)
    }

    @Test
    fun needsMemberOnlyForKickTimeoutUntimeoutWarn() {
        assertFalse(requiresMember(ModActionKind.BAN))
        assertFalse(requiresMember(ModActionKind.UNBAN))
        for (k in listOf(ModActionKind.KICK, ModActionKind.TIMEOUT, ModActionKind.UNTIMEOUT, ModActionKind.WARN)) assertTrue(requiresMember(k), "$k")
    }

    @Test
    fun discordErrorMapsToModError() {
        assertIs<ModException.BotMissingPermission>(modErrorFromParts(403 to 50013, "x"))
        assertIs<ModException.TargetNotMember>(modErrorFromParts(404 to 10007, "x"))
        assertEquals("err-not-banned", modErrorFromParts(404 to UNKNOWN_BAN, "x").key)
        assertIs<ModException.Discord>(modErrorFromParts(500 to null, "x"))
        assertEquals("discord error: request timed out", assertIs<ModException.Discord>(modErrorFromParts(null, "request timed out")).message)
        assertTrue(tr.has("err-not-banned"))
        // Already-mapped errors pass through; anything else is internal.
        val e = ModException.UnknownUser()
        assertTrue(mapDiscordFailure(e) === e)
        assertEquals("err-internal", mapDiscordFailure(IllegalStateException("x")).key)
    }

    @Test
    fun timeoutUntilAddsDuration() {
        assertEquals(1_700_003_600L, timeoutUntil(1_700_000_000, Duration.ofSeconds(3600)).epochSecond)
        assertEquals("err-invalid-duration", assertFailsWith<ModException> { timeoutUntil(Long.MAX_VALUE, Duration.ofSeconds(1)) }.key)
    }

    @Test
    fun doneMessagesTranslated() {
        assertTrue(tr.has("err-not-banned"))
        for (kind in ModActionKind.ALL) {
            val duration = if (kind == ModActionKind.TIMEOUT) Duration.ofSeconds(5400) else null
            val s = doneMessage(tr, Locale.EN, ModAction(1, 1, 2, 3, kind, null, duration, 0))
            assertTrue(!s.startsWith("mod-done-"), "$kind: $s")
            assertTrue("<@3>" in s, s)
            if (kind == ModActionKind.TIMEOUT) assertTrue("30 min" in s, s)
        }
    }

    // ---- flow ----

    @Test
    fun hierarchyRefusalsMatchRust() {
        val f = fixture()
        // Mod vs. the pieces of Rust's check order: self, owner, bot, higher level, higher role.
        val cases = listOf(
            MODERATOR to "err-self-target",
            OWNER to "err-target-owner",
            BOT to "err-target-bot",
            ADMIN_MAPPED to "err-target-outranks-you", // Admin level, lower Discord role
            HIGH to "err-target-outranks-you", // higher Discord role
            ABOVE_BOT to "err-target-outranks-you", // also above the bot: the actor rank comes first
        )
        for (kind in listOf(ModActionKind.BAN, ModActionKind.KICK, ModActionKind.TIMEOUT, ModActionKind.UNTIMEOUT, ModActionKind.WARN)) {
            for ((target, key) in cases) {
                val g = gw()
                assertEquals(key, refusal(f, g, kind, target, Duration.ofMinutes(5)), "$kind -> $target")
                assertTrue(g.discordCalls.isEmpty(), "Discord called for $kind -> $target: ${g.calls}")
            }
        }
        // The owner may act on anyone but self/bot, and is stopped by the bot's own rank.
        val g = gw(owner = true)
        assertEquals("err-target-outranks-bot", refusal(f, g, ModActionKind.KICK, ABOVE_BOT))
        assertEquals("err-target-bot", refusal(f, g, ModActionKind.KICK, BOT))
        assertEquals("err-self-target", refusal(f, g, ModActionKind.KICK, OWNER))
        assertTrue(g.discordCalls.isEmpty())
        // /warn makes no Discord call: the bot's rank does not matter for it.
        assertEquals(ModActionKind.WARN, run(f, gw(owner = true), ModActionKind.WARN, ABOVE_BOT).action.kind)
        // Level before hierarchy; a User never reaches Discord or the hierarchy data.
        val user = gw(Level.USER)
        assertEquals("err-insufficient-level", refusal(f, user, ModActionKind.BAN, OWNER))
        assertEquals(listOf<String>(), user.calls)
        // Nothing was written by any refusal except the one /warn.
        assertEquals(1L, actions(f))
    }

    @Test
    fun insufficientLevelCarriesRequiredLevel() {
        val f = fixture()
        val e = assertFailsWith<ModException.InsufficientLevel> { run(f, gw(Level.USER), ModActionKind.KICK, PLAIN) }
        assertEquals(mapOf("required" to "mod"), e.args)
    }

    @Test
    fun discordFailureWritesNothing() {
        val f = fixture()
        val failures = listOf(
            ModException.BotMissingPermission(), ModException.TargetNotMember(), ModException("err-not-banned"), ModException.Discord("boom"),
        )
        for (fail in failures) {
            for (kind in listOf(ModActionKind.BAN, ModActionKind.KICK, ModActionKind.TIMEOUT, ModActionKind.UNTIMEOUT, ModActionKind.UNBAN)) {
                val g = gw(failWith = fail)
                val thrown = assertFailsWith<ModException> { run(f, g, kind, PLAIN, duration = Duration.ofMinutes(10)) }
                assertTrue(thrown === fail, "$kind")
                assertEquals(1, g.discordCalls.size)
                assertTrue(g.posted.isEmpty() && "modlog" !in g.calls, "modlog posted after a failed $kind")
            }
        }
        assertEquals(0L, actions(f))
        assertEquals(0L, f.db.count("SELECT COUNT(*) FROM warnings"))
    }

    @Test
    fun banRunsLevelHierarchyDiscordDbModlog() {
        val f = fixture()
        val g = gw()
        val out = run(f, g, ModActionKind.BAN, PLAIN, reason = "  spam  ", duration = Duration.ofMinutes(5), deleteSeconds = 3600)
        // Duration is only kept for timeouts; the reason is trimmed; audit reason like Rust.
        assertEquals(ModAction(out.action.id, GUILD, MODERATOR, PLAIN, ModActionKind.BAN, "spam", null, out.action.createdAt), out.action)
        assertTrue(out.logged && out.action.id > 0)
        assertEquals(listOf("Mody: spam"), g.audits)
        assertEquals(3600, g.deleteSeconds)
        assertEquals(listOf("ban:$PLAIN"), g.discordCalls)
        // Hierarchy data was fetched before the Discord call, the modlog came last.
        assertTrue(g.calls.indexOf("roles") < g.calls.indexOf("ban:$PLAIN"))
        assertEquals("modlog", g.calls.last())
        val stored = f.deps.modLog.modActions(GUILD, null, 5)
        assertEquals(listOf(out.action.id), stored.map { it.id })
        assertEquals("spam", stored[0].reason)
        // Modlog: right channel, the action's embed.
        assertEquals(1, g.posted.size)
        assertEquals(99L, g.posted[0].first)
        assertEquals(modActionEmbed(out.action, Locale.EN, tr), g.posted[0].second)
    }

    @Test
    fun banOfNonMemberHasNoHierarchyButKickDoes() {
        val f = fixture()
        val g = gw()
        val out = run(f, g, ModActionKind.BAN, 777L, reason = null)
        assertNull(out.action.reason)
        assertEquals(listOf("ban:777"), g.discordCalls)
        assertEquals(listOf("Mody"), g.audits)
        assertFalse("roles" in g.calls)
        for (kind in listOf(ModActionKind.KICK, ModActionKind.TIMEOUT, ModActionKind.UNTIMEOUT, ModActionKind.WARN)) {
            val g2 = gw()
            assertEquals("err-target-not-member", refusal(f, g2, kind, 777L, Duration.ofMinutes(1)))
            assertTrue(g2.discordCalls.isEmpty())
        }
    }

    @Test
    fun unbanSkipsHierarchyEntirely() {
        val f = fixture()
        val g = gw()
        val out = run(f, g, ModActionKind.UNBAN, OWNER)
        assertEquals(ModActionKind.UNBAN, out.action.kind)
        assertEquals(listOf("unban:$OWNER", "modlog"), g.calls)
    }

    @Test
    fun timeoutNeedsDurationAndStoresIt() {
        val f = fixture()
        val missing = gw()
        assertEquals("err-invalid-duration", refusal(f, missing, ModActionKind.TIMEOUT, PLAIN))
        assertTrue(missing.discordCalls.isEmpty())
        val g = gw()
        val before = System.currentTimeMillis() / 1000
        val out = run(f, g, ModActionKind.TIMEOUT, PLAIN, duration = Duration.ofMinutes(90))
        assertEquals(Duration.ofMinutes(90), out.action.duration)
        assertEquals(Duration.ofMinutes(90), f.deps.modLog.modActions(GUILD, null, 1)[0].duration)
        assertTrue(g.until!!.epochSecond - 5400 in before..before + 5)
        val u = run(f, gw(), ModActionKind.UNTIMEOUT, PLAIN, duration = Duration.ofMinutes(3))
        assertNull(u.action.duration)
    }

    @Test
    fun warnWritesActionAndWarningWithoutDiscord() {
        val f = fixture()
        val g = gw()
        val out = run(f, g, ModActionKind.WARN, PLAIN, reason = "be nice")
        assertTrue(g.discordCalls.isEmpty())
        assertEquals(1L, f.deps.modLog.warningCount(GUILD, PLAIN))
        assertEquals("be nice", f.deps.modLog.warnings(GUILD, PLAIN)[0].reason)
        assertTrue(out.logged)
    }

    @Test
    fun modlogOnlyWithChannelAndLevelTwo() {
        val f = fixture()
        for ((channel, level, expected) in listOf(
            Triple(99L, 2, true), Triple(99L, 5, true), Triple(99L, 1, false), Triple(99L, 0, false), Triple(null, 2, false),
        )) {
            val g = gw()
            run(f, g, ModActionKind.KICK, PLAIN, settings = settings.copy(logChannelId = channel, logLevel = level))
            assertEquals(expected, g.posted.isNotEmpty(), "channel=$channel level=$level")
            assertEquals(expected, "modlog" in g.calls)
        }
    }

    @Test
    fun modlogFailureIsOnlyLogged() {
        val f = fixture()
        val g = gw(modlogFails = true)
        val out = run(f, g, ModActionKind.KICK, PLAIN)
        assertTrue(out.logged)
        assertTrue("modlog" in g.calls)
        assertEquals(1L, actions(f))
    }

    @Test
    fun dbFailureAfterDiscordStillSucceedsButIsNotLogged() {
        val f = fixture()
        val broken = openTempDb(tmp).also { it.close() }
        val deps = ModDeps(f.deps.roles, ModLogRepo(broken), tr, scope)
        val g = gw()
        val out = runBlocking { executeAction(deps, g, GUILD, settings, ModActionKind.KICK, PLAIN, "x", null) }.also { settle() }
        assertFalse(out.logged)
        assertEquals(0L, out.action.id)
        assertEquals(listOf("kick:$PLAIN"), g.discordCalls)
        // /warn has no Discord side to repair: a plain error.
        val w = assertFailsWith<ModException> { runBlocking { executeAction(deps, gw(), GUILD, settings, ModActionKind.WARN, PLAIN, "x", null) } }
        assertEquals("err-internal", w.key)
    }

    @Test
    fun unknownRawRoleIdsAreRefusedUnlessTheRefreshResolvesThem() {
        val f = fixture()
        val newRole = 555L
        // The target holds a role the cache has not heard of; the raw id must not be dropped.
        val stale = FakeGateway(actor(), members().also { it[PLAIN] = listOf(LOW_ROLE, newRole) })
        assertEquals("err-internal", refusal(f, stale, ModActionKind.KICK, PLAIN))
        assertEquals(listOf("roles", "rolesFresh"), stale.calls.filter { it.startsWith("roles") })
        assertTrue(stale.discordCalls.isEmpty())
        // The refresh knows it, and it sits above the moderator: refused by rank, not allowed because it was unknown.
        val refreshed = FakeGateway(
            actor(), members().also { it[PLAIN] = listOf(LOW_ROLE, newRole) },
            freshRoles = BASE_ROLES + (newRole to RoleInfo(8, 0)),
        )
        assertEquals("err-target-outranks-you", refusal(f, refreshed, ModActionKind.KICK, PLAIN))
        assertTrue("rolesFresh" in refreshed.calls && refreshed.discordCalls.isEmpty())
        // The refresh resolves it below the moderator: allowed.
        val low = FakeGateway(
            actor(), members().also { it[PLAIN] = listOf(LOW_ROLE, newRole) },
            freshRoles = BASE_ROLES + (newRole to RoleInfo(2, 0)),
        )
        assertEquals(ModActionKind.KICK, run(f, low, ModActionKind.KICK, PLAIN).action.kind)
        // Everything cached: no HTTP refresh.
        val ok = gw()
        run(f, ok, ModActionKind.KICK, PLAIN)
        assertFalse("rolesFresh" in ok.calls)
        // An unknown id of the bot also fails closed.
        assertEquals("err-internal", assertFailsWith<ModException> { runBlocking { resolveRoleTops(gw(), GUILD, listOf(MOD_ROLE), listOf(LOW_ROLE), listOf(999L)) } }.key)
    }

    @Test
    fun targetPermissionsComeFromRawRolesAndEveryone() {
        val f = fixture()
        // A low role carrying ADMINISTRATOR makes the target Owner-level: a Mod may not act on it.
        val g = FakeGateway(actor(), members().also { it[PLAIN] = listOf(ADMIN_PERM_ROLE) })
        assertEquals("err-target-outranks-you", refusal(f, g, ModActionKind.KICK, PLAIN))
        assertEquals(setOf(Permission.ADMINISTRATOR), permissionsOf(GUILD, listOf(ADMIN_PERM_ROLE), BASE_ROLES))
        val everyone = BASE_ROLES + (GUILD to RoleInfo(0, Permission.MESSAGE_SEND.rawValue))
        assertEquals(setOf(Permission.MESSAGE_SEND), permissionsOf(GUILD, listOf(LOW_ROLE), everyone))
    }

    @Test
    fun callerLevelReadsMappingFirstEvenForAdministrators() {
        val f = fixture()
        val (level, mapped) = runBlocking { callerLevelFor(f.deps.roles, GUILD, setOf(Permission.ADMINISTRATOR), emptyList()) }
        assertEquals(Level.OWNER, level)
        assertEquals(listOf(ADMIN_ROLE to Level.ADMIN, MOD_ROLE to Level.MOD).sortedBy { it.first }, mapped)
        assertEquals(Level.MOD, runBlocking { callerLevelFor(f.deps.roles, GUILD, emptySet(), listOf(MOD_ROLE, LOW_ROLE)) }.first)
        assertEquals(Level.USER, runBlocking { callerLevelFor(f.deps.roles, GUILD, emptySet(), listOf(LOW_ROLE)) }.first)
        // A broken database is err-internal, also for an Administrator.
        val broken = RolesRepo(openTempDb(tmp).also { it.close() })
        val e = assertFailsWith<ModException> { runBlocking { callerLevelFor(broken, GUILD, setOf(Permission.ADMINISTRATOR), emptyList()) } }
        assertEquals("err-internal", e.key)
        assertIs<ModException.Db>(e)
    }
}
