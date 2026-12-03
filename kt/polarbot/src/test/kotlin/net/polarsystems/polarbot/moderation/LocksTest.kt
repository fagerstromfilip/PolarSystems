package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.LocksRepo
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.OverwriteTarget
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.count
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val GUILD = 10L
private const val LOG_CHANNEL = 99L
private const val BOT = 7L
private const val MOD_ROLE = 100L
private const val ADMIN_ROLE = 101L
private const val PLAIN_ROLE = 102L
private const val HIGH_MOD_ROLE = 103L
private const val GONE_ROLE = 104L // mapped to Mod, but deleted from the guild
private const val CH_A = 50L
private const val CH_B = 51L
private const val CH_C = 52L
private const val CH_D = 53L
private const val CH_E = 54L

private fun bits(vararg p: Permission) = Permission.getRaw(*p)
private val LOCK_BITS = bits(*LOCK_PERMISSIONS.toTypedArray())
private fun everyone(allow: Long, deny: Long) = OverwriteState(GUILD, OverwriteTarget.ROLE, allow, deny)
private fun role(id: Long, allow: Long, deny: Long) = OverwriteState(id, OverwriteTarget.ROLE, allow, deny)

/** A fake Discord: the overwrites of each channel change as the service puts and deletes them. */
private class FakeLockGateway : LockGateway {
    class Chan(val name: String, var perms: Set<Permission> = LOCK_BOT_PERMISSIONS, val overwrites: LinkedHashMap<Long, OverwriteState> = LinkedHashMap())

    val chans = LinkedHashMap<Long, Chan>()
    val roleMap = mutableMapOf(
        MOD_ROLE to RoleInfo(10, 0), ADMIN_ROLE to RoleInfo(20, 0), PLAIN_ROLE to RoleInfo(5, 0), HIGH_MOD_ROLE to RoleInfo(60, 0),
    )
    override val botUserId = BOT

    val calls = mutableListOf<String>()
    val audits = mutableListOf<String>()
    val posted = mutableListOf<Pair<Long, MessageEmbed>>()
    val failPut = mutableSetOf<Pair<Long, Long>>() // (channel, target)
    val failDelete = mutableSetOf<Pair<Long, Long>>()
    val goneChannelsOnPut = mutableSetOf<Long>()
    val goneTargets = mutableSetOf<Long>()
    val failRole = mutableSetOf<Long>() // targets Discord refuses in every channel
    val stale = mutableMapOf<Long, List<OverwriteState>>() // what the cache wrongly shows for a channel
    var putDelayMs = 0L
    val blind = mutableSetOf<Long>() // member ids that cannot view anything
    var beforePut: (Long) -> Unit = {}

    fun add(id: Long, vararg overwrites: OverwriteState, perms: Set<Permission> = LOCK_BOT_PERMISSIONS) {
        chans[id] = Chan("c$id", perms, LinkedHashMap(overwrites.associateBy { it.targetId }))
    }

    fun overwritesOf(id: Long): Map<Long, OverwriteState> = chans.getValue(id).overwrites.toMap()

    private fun snapshot(id: Long, c: Chan) = LockChannel(id, c.name, c.perms, stale[id] ?: c.overwrites.values.toList())

    override suspend fun roles() = roleMap.toMap()
    override suspend fun channel(channelId: Long) = chans[channelId]?.let { snapshot(channelId, it) }
    override suspend fun lockableChannels() = chans.map { (id, c) -> snapshot(id, c) }
    override suspend fun memberCanView(channelId: Long, userId: Long) = chans.containsKey(channelId) && userId !in blind

    override suspend fun freshOverwrites(channelId: Long): List<OverwriteState> {
        calls += "fresh $channelId"
        val c = chans[channelId] ?: throw OverwriteGoneException(channelGone = true)
        return c.overwrites.values.toList()
    }

    override suspend fun putOverwrite(channelId: Long, overwrite: OverwriteState, auditReason: String) {
        if (putDelayMs > 0) kotlinx.coroutines.delay(putDelayMs)
        calls += "put $channelId ${overwrite.targetId}"
        audits += auditReason
        beforePut(channelId)
        if (channelId in goneChannelsOnPut || channelId !in chans) throw OverwriteGoneException(channelGone = true)
        if (overwrite.targetId in goneTargets) throw OverwriteGoneException(channelGone = false)
        if (overwrite.targetId in failRole) throw ModException.BotMissingPermission()
        if (channelId to overwrite.targetId in failPut) throw ModException.BotMissingPermission()
        chans.getValue(channelId).overwrites[overwrite.targetId] = overwrite
    }

    override suspend fun deleteOverwrite(channelId: Long, targetId: Long, auditReason: String) {
        calls += "delete $channelId $targetId"
        audits += auditReason
        if (channelId to targetId in failDelete) throw ModException.BotMissingPermission()
        chans[channelId]?.overwrites?.remove(targetId)
    }

    override suspend fun postModlog(channelId: Long, embed: MessageEmbed) {
        posted += channelId to embed
    }
}

class LocksTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = CommandDefs.translator
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun settle() = runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }
    private val settings = GuildSettings(GUILD, Locale.EN, LOG_CHANNEL, 2, null)
    private val mod = ModActor(3L, "Mody", listOf(MOD_ROLE), emptySet())
    private val plain = ModActor(4L, "Pleb", emptyList(), emptySet())

    private val db: Db by lazy { openTempDb(tmp) }
    private val roles by lazy { RolesRepo(db).also { r ->
        r.setRoleLevel(GUILD, MOD_ROLE, Level.MOD)
        r.setRoleLevel(GUILD, ADMIN_ROLE, Level.ADMIN)
        r.setRoleLevel(GUILD, HIGH_MOD_ROLE, Level.MOD)
        r.setRoleLevel(GUILD, GONE_ROLE, Level.MOD)
        r.setRoleLevel(GUILD, GUILD, Level.MOD) // @everyone mapped to Mod must never get an allow
    } }
    private val repo by lazy { LocksRepo(db) }
    private val service by lazy { LockService(repo, roles) }
    private fun deps() = ModDeps(roles, ModLogRepo(db), tr, scope)

    private fun lock(g: FakeLockGateway, channel: Long, serverWide: Boolean = false) =
        runBlocking { service.lockChannel(g, GUILD, channel, "Mody: lock", serverWide) }

    private fun unlock(g: FakeLockGateway, channel: Long) = runBlocking { service.unlockChannel(g, GUILD, channel, "Mody: unlock") }

    private val modAllow = LOCK_BITS
    private val botAllow = LOCK_BITS

    // ---- one channel ----

    @Test
    fun aCustomEveryoneOverwriteIsRestoredExactly() {
        val original = everyone(allow = bits(Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_ADD_REACTION), deny = bits(Permission.MESSAGE_ATTACH_FILES))
        val g = FakeLockGateway().apply { add(CH_A, original) }
        val r = lock(g, CH_A)
        assertEquals(LockStatus.LOCKED, r.status)
        val locked = g.overwritesOf(CH_A).getValue(GUILD)
        assertEquals(bits(Permission.MESSAGE_EMBED_LINKS), locked.allow, "the reaction allow is gone, other allows stay")
        assertEquals(bits(Permission.MESSAGE_ATTACH_FILES) or LOCK_BITS, locked.deny)
        assertEquals(LockStatus.LOCKED, r.status)
        assertEquals(UnlockStatus.UNLOCKED, unlock(g, CH_A).status)
        assertEquals(original, g.overwritesOf(CH_A).getValue(GUILD))
        assertNull(repo.get(GUILD, CH_A))
    }

    @Test
    fun withoutAnOverwriteTheLockCreatesOneAndUnlockDeletesIt() {
        val g = FakeLockGateway().apply { add(CH_A) }
        lock(g, CH_A)
        assertEquals(LOCK_BITS, g.overwritesOf(CH_A).getValue(GUILD).deny)
        assertEquals(0L, g.overwritesOf(CH_A).getValue(GUILD).allow)
        unlock(g, CH_A)
        assertFalse(GUILD in g.overwritesOf(CH_A), "no overwrite before the lock, none after the unlock")
        assertTrue(g.calls.last().startsWith("delete"))
    }

    @Test
    fun modRolesAndTheBotGetAnExplicitAllowThatUnlockRemovesAgain() {
        val modBefore = role(MOD_ROLE, allow = bits(Permission.VIEW_CHANNEL), deny = bits(Permission.MESSAGE_SEND))
        val plainBefore = role(PLAIN_ROLE, allow = 0, deny = bits(Permission.VIEW_CHANNEL))
        val g = FakeLockGateway().apply { add(CH_A, modBefore, plainBefore); failRole += HIGH_MOD_ROLE }
        val r = lock(g, CH_A)
        assertEquals(listOf(HIGH_MOD_ROLE), r.skippedRoles, "a Mod role Discord refuses is reported; a deleted role and @everyone are ignored")
        val now = g.overwritesOf(CH_A)
        assertEquals(role(MOD_ROLE, bits(Permission.VIEW_CHANNEL) or LOCK_BITS, 0), now.getValue(MOD_ROLE), "an existing deny on a lock permission is replaced by the allow")
        assertEquals(role(ADMIN_ROLE, modAllow, 0), now.getValue(ADMIN_ROLE), "roles mapped above Mod keep access too")
        assertEquals(OverwriteState(BOT, OverwriteTarget.MEMBER, botAllow, 0), now.getValue(BOT))
        assertEquals(plainBefore, now.getValue(PLAIN_ROLE), "unmapped roles stay as they are")
        assertFalse(HIGH_MOD_ROLE in now || GONE_ROLE in now)
        assertEquals(0L, now.getValue(GUILD).allow)
        assertEquals(setOf(GUILD, MOD_ROLE, ADMIN_ROLE, BOT), repo.get(GUILD, CH_A)!!.overwrites.map { it.targetId }.toSet())
        // @everyone's deny is the last change: staff never lose access in between.
        assertEquals("put $CH_A $GUILD", g.calls.last())

        assertEquals(UnlockStatus.UNLOCKED, unlock(g, CH_A).status)
        assertEquals(mapOf(MOD_ROLE to modBefore, PLAIN_ROLE to plainBefore), g.overwritesOf(CH_A))
        assertTrue(g.calls.containsAll(listOf("put $CH_A $MOD_ROLE", "delete $CH_A $ADMIN_ROLE", "delete $CH_A $BOT")), g.calls.toString())
        assertNull(repo.get(GUILD, CH_A))
    }

    @Test
    fun overwritesAreNotSubjectToRoleHierarchySoEveryMappedModRoleIsTried() {
        val g = FakeLockGateway().apply { add(CH_A) }
        val r = lock(g, CH_A)
        assertTrue(r.skippedRoles.isEmpty())
        assertEquals(role(HIGH_MOD_ROLE, modAllow, 0), g.overwritesOf(CH_A).getValue(HIGH_MOD_ROLE))
    }

    @Test
    fun theStaleCacheDoesNotPoisonThePreviousState() {
        val original = everyone(allow = bits(Permission.VIEW_CHANNEL), deny = 0)
        val g = FakeLockGateway().apply { add(CH_A, original) }
        lock(g, CH_A)
        unlock(g, CH_A)
        // Right after the unlock the cache still shows the locked overwrite.
        g.stale[CH_A] = listOf(everyone(allow = 0, deny = LOCK_BITS))
        assertEquals(LockStatus.LOCKED, lock(g, CH_A).status)
        assertEquals(original, repo.get(GUILD, CH_A)!!.overwrites.first { it.targetId == GUILD }.let { everyone(it.prevAllow, it.prevDeny) })
        unlock(g, CH_A)
        assertEquals(mapOf(GUILD to original), g.overwritesOf(CH_A), "the channel is not stuck locked")
    }

    @Test
    fun leftoversOfAPartialUnlockAreNotALockAndARelockMergesKeepingTheOlderBackup() {
        val g = FakeLockGateway().apply { add(CH_A, role(MOD_ROLE, 0, 0)) }
        lockServerOf(g)
        g.failPut += CH_A to MOD_ROLE
        assertEquals(UnlockStatus.PARTIAL, unlock(g, CH_A).status)
        assertFalse(repo.isLocked(GUILD, CH_A))
        assertFalse(repo.serverLocked(GUILD), "a leftover is not an active server lock")
        g.failPut.clear()
        // Raid mode locks again: the channel is not skipped as "already locked".
        val r = runBlocking { service.lockServer(g, GUILD, "x") }
        assertEquals(1, r.locked)
        assertEquals(0, r.alreadyLocked)
        assertTrue(repo.serverLocked(GUILD))
        assertEquals(role(MOD_ROLE, 0, 0), repo.get(GUILD, CH_A)!!.overwrites.first { it.targetId == MOD_ROLE }.let { role(it.targetId, it.prevAllow, it.prevDeny) }.copy(), "the older backup of the role wins")
        assertTrue(repo.get(GUILD, CH_A)!!.overwrites.first { it.targetId == MOD_ROLE }.hadOverwrite)
        assertEquals(UnlockStatus.UNLOCKED, unlock(g, CH_A).status)
        assertEquals(mapOf(MOD_ROLE to role(MOD_ROLE, 0, 0)), g.overwritesOf(CH_A))
    }

    private fun lockServerOf(g: FakeLockGateway) = runBlocking { service.lockServer(g, GUILD, "x") }

    @Test
    fun aServerLockAndAServerUnlockNeverInterleave() {
        val g = FakeLockGateway().apply { add(CH_A); add(CH_B); add(CH_C); putDelayMs = 5 }
        val firstPut = kotlinx.coroutines.CompletableDeferred<Unit>()
        g.beforePut = { firstPut.complete(Unit) }
        runBlocking {
            val locking = async { service.lockServer(g, GUILD, "l") }
            firstPut.await() // the lock is under way: its rows are written and Discord is being changed
            val unlocking = async { service.unlockServer(g, GUILD, "u") }
            locking.await(); unlocking.await()
        }
        // Serialised: the lock finishes, then the unlock restores everything it stored.
        for (id in listOf(CH_A, CH_B, CH_C)) {
            assertNull(repo.get(GUILD, id), "channel $id")
            assertTrue(g.overwritesOf(id).isEmpty(), "channel $id still has overwrites: ${g.overwritesOf(id)}")
        }
    }

    @Test
    fun aRefusedAllowDoesNotForgetAMergedInLeftoverBackup() {
        val g = FakeLockGateway().apply { add(CH_A, role(MOD_ROLE, 0, 0)) }
        lock(g, CH_A)
        g.failPut += CH_A to MOD_ROLE
        assertEquals(UnlockStatus.PARTIAL, unlock(g, CH_A).status) // leftover: the MOD_ROLE backup (0, 0)
        g.failPut.clear()
        g.chans.getValue(CH_A).overwrites[MOD_ROLE] = role(MOD_ROLE, 0, 0) // differs from the locked allow, so a new allow is attempted
        g.failPut += CH_A to MOD_ROLE
        val r = lock(g, CH_A)
        assertEquals(LockStatus.LOCKED, r.status)
        assertEquals(listOf(MOD_ROLE), r.skippedRoles)
        val kept = repo.get(GUILD, CH_A)!!.overwrites.firstOrNull { it.targetId == MOD_ROLE }
        assertNotNull(kept, "the leftover backup is still owed its restore")
        assertTrue(kept.hadOverwrite)
    }

    @Test
    fun aPerChannelLockOverServerLeftoversIsNotServerWide() {
        val g = FakeLockGateway().apply { add(CH_A, role(MOD_ROLE, 0, 0)) }
        lockServerOf(g)
        g.failPut += CH_A to MOD_ROLE
        assertEquals(UnlockStatus.PARTIAL, unlock(g, CH_A).status)
        g.failPut.clear()
        assertEquals(LockStatus.LOCKED, lock(g, CH_A, serverWide = false).status)
        assertFalse(repo.get(GUILD, CH_A)!!.serverWide)
        assertEquals(ServerUnlockResult(0, 0, 0), runBlocking { service.unlockServer(g, GUILD, "u") }, "ending raid mode leaves the moderator's lock")
        assertTrue(repo.isLocked(GUILD, CH_A))
    }

    @Test
    fun unlockPutsEveryoneBackFirst() {
        val g = FakeLockGateway().apply { add(CH_A) }
        lock(g, CH_A)
        g.calls.clear()
        unlock(g, CH_A)
        assertEquals("delete $CH_A $GUILD", g.calls.first())
    }

    @Test
    fun anAllowThatAlreadyHoldsIsNotTouchedOrStored() {
        val already = role(MOD_ROLE, allow = LOCK_BITS or bits(Permission.VIEW_CHANNEL), deny = 0)
        val g = FakeLockGateway().apply { add(CH_A, already) }
        lock(g, CH_A)
        assertTrue(g.calls.none { it == "put $CH_A $MOD_ROLE" })
        assertTrue(repo.get(GUILD, CH_A)!!.overwrites.none { it.targetId == MOD_ROLE })
        unlock(g, CH_A)
        assertEquals(already, g.overwritesOf(CH_A).getValue(MOD_ROLE))
    }

    @Test
    fun theRowsAreWrittenBeforeTheFirstDiscordChange() {
        val g = FakeLockGateway().apply { add(CH_A) }
        var seen = 0
        g.beforePut = {
            val stored = repo.get(GUILD, it)
            assertNotNull(stored, "no Discord call before the previous state is stored")
            assertTrue(stored.overwrites.any { o -> o.targetId == GUILD })
            seen++
        }
        lock(g, CH_A)
        assertTrue(seen >= 3)
    }

    @Test
    fun unlockWorksAfterARestartBecauseTheRowsArePersisted() {
        val original = everyone(allow = bits(Permission.VIEW_CHANNEL), deny = 0)
        val g = FakeLockGateway().apply { add(CH_A, original) }
        lock(g, CH_A)
        val afterRestart = LockService(LocksRepo(db), RolesRepo(db)) // a new process: only the database is shared
        val r = runBlocking { afterRestart.unlockChannel(g, GUILD, CH_A, "Mody: unlock") }
        assertEquals(UnlockStatus.UNLOCKED, r.status)
        assertEquals(mapOf(GUILD to original), g.overwritesOf(CH_A))
    }

    @Test
    fun aSecondLockChangesNothingAndTheFirstStateWins() {
        val original = everyone(allow = bits(Permission.VIEW_CHANNEL), deny = bits(Permission.MESSAGE_ATTACH_FILES))
        val g = FakeLockGateway().apply { add(CH_A, original) }
        lock(g, CH_A)
        val stored = repo.get(GUILD, CH_A)
        g.calls.clear()
        assertEquals(LockStatus.ALREADY_LOCKED, lock(g, CH_A).status)
        assertTrue(g.calls.isEmpty(), "no Discord call for a channel that is already locked")
        assertEquals(stored, repo.get(GUILD, CH_A))
        // Even if the row were missing while the overwrite is already denied, a re-lock must not store the denied state as "previous":
        assertFalse(repo.lock(stored!!.copy(overwrites = listOf(stored.overwrites.first().copy(hadOverwrite = true, prevDeny = 1)))), "the repository keeps the first state")
        unlock(g, CH_A)
        assertEquals(original, g.overwritesOf(CH_A).getValue(GUILD))
    }

    @Test
    fun aChannelDeletedWhileLockedIsTreatedAsRestoredAndItsRowsGo() {
        val g = FakeLockGateway().apply { add(CH_A, everyone(allow = 1, deny = 0)) }
        lock(g, CH_A)
        g.chans.remove(CH_A) // deleted on Discord; the 404s come from the gateway
        val r = unlock(g, CH_A)
        assertEquals(UnlockStatus.CHANNEL_GONE, r.status)
        assertNull(repo.get(GUILD, CH_A))
        assertEquals(UnlockStatus.NOT_LOCKED, unlock(g, CH_A).status)
    }

    @Test
    fun aChannelDeletedMidLockLeavesNoRows() {
        val g = FakeLockGateway().apply { add(CH_A); goneChannelsOnPut += CH_A }
        assertEquals(LockStatus.UNSUPPORTED, lock(g, CH_A).status)
        assertNull(repo.get(GUILD, CH_A))
    }

    @Test
    fun aDeletedRoleOrMemberOverwriteCountsAsRestored() {
        val g = FakeLockGateway().apply { add(CH_A, role(MOD_ROLE, 0, 0)) }
        lock(g, CH_A)
        g.goneTargets += MOD_ROLE
        assertEquals(UnlockStatus.UNLOCKED, unlock(g, CH_A).status)
        assertNull(repo.get(GUILD, CH_A))
    }

    @Test
    fun aFailedEveryoneDenyUndoesTheAllowsAndLeavesNoRows() {
        val g = FakeLockGateway().apply { add(CH_A, role(MOD_ROLE, 0, bits(Permission.MESSAGE_SEND))); failPut += CH_A to GUILD }
        val r = lock(g, CH_A)
        assertEquals(LockStatus.FAILED, r.status)
        assertTrue(r.error is ModException.BotMissingPermission)
        assertEquals(mapOf(MOD_ROLE to role(MOD_ROLE, 0, bits(Permission.MESSAGE_SEND))), g.overwritesOf(CH_A), "the staff allows were rolled back")
        assertNull(repo.get(GUILD, CH_A))
    }

    @Test
    fun aFailedStaffAllowDoesNotStopTheLockAndIsNotStored() {
        val g = FakeLockGateway().apply { add(CH_A); failPut += CH_A to BOT; failPut += CH_A to MOD_ROLE }
        val r = lock(g, CH_A)
        assertEquals(LockStatus.LOCKED, r.status)
        assertTrue(MOD_ROLE in r.skippedRoles)
        assertEquals(setOf(GUILD, ADMIN_ROLE, HIGH_MOD_ROLE), repo.get(GUILD, CH_A)!!.overwrites.map { it.targetId }.toSet(), "only what was changed is stored")
        assertEquals(LOCK_BITS, g.overwritesOf(CH_A).getValue(GUILD).deny)
    }

    @Test
    fun aPartialUnlockKeepsOnlyWhatIsStillToRestoreAndARetryFinishesIt() {
        val g = FakeLockGateway().apply { add(CH_A, role(MOD_ROLE, 0, 0)) }
        lock(g, CH_A)
        g.failPut += CH_A to MOD_ROLE
        val r = unlock(g, CH_A)
        assertEquals(UnlockStatus.PARTIAL, r.status)
        assertEquals(1, r.failed)
        assertEquals(listOf(MOD_ROLE), repo.get(GUILD, CH_A)!!.overwrites.map { it.targetId }, "restored overwrites are forgotten, the failed one is kept")
        assertFalse(GUILD in g.overwritesOf(CH_A), "@everyone was restored")
        g.failPut.clear()
        assertEquals(UnlockStatus.UNLOCKED, unlock(g, CH_A).status)
        assertNull(repo.get(GUILD, CH_A))
        assertEquals(role(MOD_ROLE, 0, 0), g.overwritesOf(CH_A).getValue(MOD_ROLE))
    }

    @Test
    fun theBotNeedsViewManageChannelsAndManageRoles() {
        for (missing in LOCK_BOT_PERMISSIONS) {
            val g = FakeLockGateway().apply { add(CH_A, perms = LOCK_BOT_PERMISSIONS - missing) }
            assertEquals(LockStatus.NO_PERMISSION, lock(g, CH_A).status, "$missing")
            assertTrue(g.calls.isEmpty())
            assertNull(repo.get(GUILD, CH_A))
        }
        assertEquals(LockStatus.UNSUPPORTED, lock(FakeLockGateway(), CH_A).status, "unknown, invisible or unsupported channel")
    }

    // ---- the whole server ----

    @Test
    fun aServerLockCountsWhatItLockedSkippedAndFailedAndMarksItServerWide() {
        val g = FakeLockGateway().apply {
            add(CH_A); add(CH_B, everyone(allow = bits(Permission.VIEW_CHANNEL), deny = 0))
            add(CH_C, perms = LOCK_BOT_PERMISSIONS - Permission.MANAGE_PERMISSIONS) // cannot manage
            add(CH_D) // locked one by one before
            add(CH_E); failPut += CH_E to GUILD // Discord refuses
            failRole += HIGH_MOD_ROLE
        }
        assertEquals(LockStatus.LOCKED, lock(g, CH_D).status)
        val r = runBlocking { service.lockServer(g, GUILD, "Mody: lock server") }
        assertEquals(ServerLockResult(locked = 2, alreadyLocked = 1, noPermission = 1, failed = 1, skippedRoles = listOf(HIGH_MOD_ROLE)), r)
        assertEquals(listOf(CH_A, CH_B), repo.list(GUILD, serverWideOnly = true).map { it.channel })
        assertTrue(repo.serverLocked(GUILD))
        assertTrue(runBlocking { service.serverLocked(GUILD) })
        assertNull(repo.get(GUILD, CH_E), "the failed channel was rolled back")
        assertFalse(repo.get(GUILD, CH_D)!!.serverWide)
        assertTrue(g.overwritesOf(CH_C).isEmpty())
    }

    @Test
    fun aServerUnlockRestoresEveryServerWideLockAndLeavesTheOthers() {
        val b = everyone(allow = bits(Permission.VIEW_CHANNEL), deny = bits(Permission.MESSAGE_ATTACH_FILES))
        val g = FakeLockGateway().apply { add(CH_A); add(CH_B, b); add(CH_D); add(CH_E, everyone(allow = 1, deny = 0)) }
        lock(g, CH_D)
        runBlocking { service.lockServer(g, GUILD, "x") }
        assertEquals(listOf(CH_A, CH_B, CH_E), repo.list(GUILD, serverWideOnly = true).map { it.channel })
        g.chans.remove(CH_E) // deleted while locked
        val r = runBlocking { service.unlockServer(g, GUILD, "Mody: unlock server") }
        assertEquals(ServerUnlockResult(unlocked = 2, gone = 1, partial = 0), r)
        assertEquals(mapOf(GUILD to b), g.overwritesOf(CH_B))
        assertTrue(g.overwritesOf(CH_A).isEmpty())
        assertEquals(listOf(CH_D), repo.list(GUILD).map { it.channel }, "the channel locked on its own stays locked")
        assertFalse(repo.serverLocked(GUILD))
        assertEquals(ServerUnlockResult(0, 0, 0), runBlocking { service.unlockServer(g, GUILD, "x") })
    }

    @Test
    fun everyDiscordCallCarriesTheAuditReason() {
        val g = FakeLockGateway().apply { add(CH_A); add(CH_B) }
        runBlocking { service.lockServer(g, GUILD, "Mody: lock server - raid") }
        runBlocking { service.unlockServer(g, GUILD, "Mody: unlock server") }
        assertTrue(g.audits.isNotEmpty())
        assertTrue(g.audits.all { it.startsWith("Mody: ") }, g.audits.toString())
        assertTrue(g.audits.any { it == "Mody: lock server - raid" })
    }

    // ---- the commands ----

    private fun cmdLock(g: FakeLockGateway, actor: ModActor = mod, channel: Long? = CH_A, reason: String? = null, server: Boolean = false) =
        runBlocking { executeLock(deps(), service, g, actor, settings, channel, reason, server) }.also { settle() }

    private fun cmdUnlock(g: FakeLockGateway, actor: ModActor = mod, channel: Long? = CH_A, server: Boolean = false) =
        runBlocking { executeUnlock(deps(), service, g, actor, settings, channel, server) }.also { settle() }

    @Test
    fun theCommandsNeedTheModLevelBeforeAnyDiscordCall() {
        val g = FakeLockGateway().apply { add(CH_A) }
        assertEquals("err-insufficient-level", assertFailsWith<ModException> { cmdLock(g, plain) }.key)
        assertEquals("err-insufficient-level", assertFailsWith<ModException> { cmdUnlock(g, plain) }.key)
        assertEquals("err-insufficient-level", assertFailsWith<ModException> { cmdLock(g, plain, channel = null, server = true) }.key)
        assertTrue(g.calls.isEmpty())
        assertNull(repo.get(GUILD, CH_A))
    }

    @Test
    fun lockPostsOneModlogEmbedAndRepliesWithoutPings() {
        val g = FakeLockGateway().apply { add(CH_A); failRole += HIGH_MOD_ROLE }
        val report = cmdLock(g, reason = "spam wave")
        assertEquals(LockReport(false, CH_A, 1, 0, 0, 0, listOf(HIGH_MOD_ROLE)), report)
        assertTrue(g.audits.all { it == "Mody: lock - spam wave" }, g.audits.toString())
        val (channel, embed) = g.posted.single()
        assertEquals(LOG_CHANNEL, channel)
        assertEquals("Channel locked", embed.title)
        val fields = embed.fields.associate { it.name to it.value }
        assertEquals("<@3>", fields["Moderator"])
        assertEquals("<#$CH_A>", fields["Channel"])
        assertEquals("spam wave", fields["Reason"])
        assertEquals("<@&$HIGH_MOD_ROLE>", fields["Roles without access"])
        val reply = lockReply(tr, Locale.EN, report)
        assertTrue(reply.startsWith("Locked <#$CH_A>.") && "<@&$HIGH_MOD_ROLE>" in reply, reply)
        // Locked again: nothing is logged a second time.
        val again = cmdLock(g)
        assertEquals(1, again.alreadyLocked)
        assertEquals(1, g.posted.size)
        assertTrue("already locked" in lockReply(tr, Locale.EN, again))
    }

    @Test
    fun unlockPostsAModlogEmbedOnlyWhenSomethingWasRestored() {
        val g = FakeLockGateway().apply { add(CH_A) }
        assertEquals(1, cmdUnlock(g).notLocked)
        assertTrue(g.posted.isEmpty())
        assertTrue("isn't locked" in unlockReply(tr, Locale.EN, cmdUnlock(g)))
        cmdLock(g)
        g.posted.clear()
        val r = cmdUnlock(g)
        assertEquals(UnlockReport(false, CH_A, 1, 0, 0, 0), r)
        assertEquals("Channel unlocked", g.posted.single().second.title)
        assertTrue(g.audits.last() == "Mody: unlock")
        assertTrue(unlockReply(tr, Locale.EN, r).startsWith("Unlocked <#$CH_A>."))
    }

    @Test
    fun aModeratorCannotUnlockAChannelTheyCannotSee() {
        val g = FakeLockGateway().apply { add(CH_A) }
        cmdLock(g)
        g.blind += mod.userId
        assertEquals("err-lock-channel-unsupported", assertFailsWith<ModException> { cmdUnlock(g) }.key)
        assertTrue(repo.isLocked(GUILD, CH_A))
    }

    @Test
    fun theRealGatewayChecksTheInvokersViewPermissionEvenWithoutAMemberCache() {
        // Proxies stand in for JDA: the guild's member lookup finds nothing (MemberCachePolicy.NONE), the invoker is passed in.
        fun <T> proxy(type: Class<T>, answer: (String, Array<Any?>?) -> Any?): T =
            type.cast(java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, args -> answer(m.name, args) })
        val channel = proxy(net.dv8tion.jda.api.entities.channel.concrete.TextChannel::class.java) { n, _ -> if (n == "getIdLong") CH_A else null }
        val guild = proxy(net.dv8tion.jda.api.entities.Guild::class.java) { n, _ ->
            when (n) { "getGuildChannelById" -> channel; "getMemberById" -> null; else -> null }
        }
        var asked: Permission? = null
        fun member(can: Boolean) = proxy(net.dv8tion.jda.api.entities.Member::class.java) { n, a ->
            if (n == "hasPermission") { asked = (a!![1] as Array<*>)[0] as Permission; can } else null
        }
        val jda = proxy(net.dv8tion.jda.api.JDA::class.java) { _, _ -> null }
        assertTrue(runBlocking { JdaLockGateway(jda, guild, member(true)).memberCanView(CH_A, 3L) })
        assertEquals(Permission.VIEW_CHANNEL, asked)
        assertFalse(runBlocking { JdaLockGateway(jda, guild, member(false)).memberCanView(CH_A, 3L) })
        assertTrue(runBlocking { JdaLockGateway(jda, guild).memberCanView(CH_A, 3L) }, "raid mode passes no member: nothing to check")
    }

    @Test
    fun lockRefusalsAreClearErrors() {
        val g = FakeLockGateway().apply { add(CH_A); add(CH_B, perms = setOf(Permission.VIEW_CHANNEL)) }
        assertEquals("err-lock-bot-permissions", assertFailsWith<ModException> { cmdLock(g, channel = CH_B) }.key)
        assertEquals("err-lock-channel-unsupported", assertFailsWith<ModException> { cmdLock(g, channel = 999L) }.key)
        g.blind += mod.userId
        assertEquals("err-lock-channel-unsupported", assertFailsWith<ModException> { cmdLock(g) }.key, "a moderator can't lock a channel they can't see")
        g.blind.clear()
        assertEquals("err-lock-server-and-channel", assertFailsWith<ModException> { cmdLock(g, channel = CH_A, server = true) }.key)
        assertEquals("err-lock-server-and-channel", assertFailsWith<ModException> { cmdUnlock(g, channel = CH_A, server = true) }.key)
        val failing = FakeLockGateway().apply { add(CH_A); failPut += CH_A to GUILD }
        assertTrue(assertFailsWith<ModException> { cmdLock(failing) } is ModException.BotMissingPermission)
        assertTrue(failing.posted.isEmpty())
        assertFailsWith<ModException> { cmdLock(g, reason = "x".repeat(LOCK_REASON_MAX + 1)) }
        for (key in listOf("err-lock-bot-permissions", "err-lock-channel-unsupported", "err-lock-server-and-channel")) assertTrue(tr.has(key))
    }

    @Test
    fun serverLockAndUnlockThroughTheCommandsReportCountsAndLogOnce() {
        val g = FakeLockGateway().apply { add(CH_A); add(CH_B); add(CH_C, perms = emptySet()); failRole += HIGH_MOD_ROLE }
        val r = cmdLock(g, channel = null, server = true)
        assertEquals(LockReport(true, null, 2, 0, 1, 0, listOf(HIGH_MOD_ROLE)), r)
        val text = lockReply(tr, Locale.EN, r)
        assertTrue("Locked 2 channels." in text && "Skipped 1" in text, text)
        val embed = g.posted.single().second
        assertEquals("Server locked", embed.title)
        assertEquals("2", embed.fields.first { it.name == "Channels locked" }.value)
        assertTrue(g.audits.all { it == "Mody: lock server" })
        g.posted.clear()
        val u = cmdUnlock(g, channel = null, server = true)
        assertEquals(UnlockReport(true, null, 2, 0, 0, 0), u)
        assertTrue("Unlocked 2 channels." in unlockReply(tr, Locale.EN, u))
        assertEquals("Server unlocked", g.posted.single().second.title)
        assertTrue("no server lock" in unlockReply(tr, Locale.EN, cmdUnlock(g, channel = null, server = true)))
    }

    @Test
    fun noLockTouchesTheModActionsTableAndTheModlogGatingApplies() {
        val g = FakeLockGateway().apply { add(CH_A) }
        runBlocking { executeLock(deps(), service, g, mod, settings.copy(logChannelId = null), CH_A, null, false) }.also { settle() }
        assertTrue(g.posted.isEmpty(), "no log channel, no post")
        assertEquals(0, db.count("SELECT COUNT(*) FROM mod_actions"))
    }
}
