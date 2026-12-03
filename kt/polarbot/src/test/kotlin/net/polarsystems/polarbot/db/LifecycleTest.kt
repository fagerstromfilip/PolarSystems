package net.polarsystems.polarbot.db

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LifecycleTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun channelDeleteClosesTheOpenTicketsOfThatPanelOnly() {
        val db = openTempDb(tmp)
        val tickets = TicketsRepo(db)
        tickets.open(10, 20, 100, 1, now = 5)
        tickets.open(10, 21, 101, 2, now = 5)
        tickets.open(11, 20, 102, 3, now = 5) // same channel id in another guild
        tickets.open(10, 20, 103, 4, now = 5)
        tickets.close(10, 103, "done", now = 6)
        Lifecycle(db, now = { 50 }).onChannelDelete(10, 20)
        val closed = tickets.byThread(10, 100)!!
        assertEquals(TicketStatus.CLOSED, closed.status)
        assertEquals(50L, closed.closedAt)
        assertEquals(6L, tickets.byThread(10, 103)!!.closedAt, "an already closed ticket keeps its time")
        assertEquals(TicketStatus.OPEN, tickets.byThread(10, 101)!!.status)
        assertEquals(TicketStatus.OPEN, tickets.byThread(11, 102)!!.status)
    }

    @Test
    fun deletedRoleLosesItsLevel() {
        val db = openTempDb(tmp)
        val roles = RolesRepo(db)
        val synced = mutableListOf<Long>()
        val lifecycle = Lifecycle(db, requestVisibilitySync = { synced += it })
        val (guild, gone, kept) = Triple(10L, 11L, 12L)
        roles.setRoleLevel(guild, gone, Level.MOD)
        roles.setRoleLevel(guild, kept, Level.ADMIN)
        lifecycle.onRoleDelete(guild, gone)
        assertEquals(listOf(kept to Level.ADMIN), roles.roleLevels(guild))
        assertEquals(listOf(guild), synced, "the visibility is re-synced when a mapping went")
        // An unmapped role is a no-op (and no sync).
        lifecycle.onRoleDelete(guild, 99)
        assertEquals(1, roles.roleLevels(guild).size)
        assertEquals(1, synced.size)
    }

    @Test
    fun roleDeleteRemovesItsLevel() {
        val db = openTempDb(tmp)
        val roles = RolesRepo(db)
        roles.setRoleLevel(10, 11, Level.OWNER)
        roles.setRoleLevel(20, 11, Level.OWNER) // same role id in another guild stays
        Lifecycle(db).onRoleDelete(10, 11)
        assertEquals(emptyList(), roles.roleLevels(10))
        assertEquals(listOf(11L to Level.OWNER), roles.roleLevels(20))
    }

    @Test
    fun channelDeleteClearsOnlyTheLogChannel() {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        val lifecycle = Lifecycle(db)
        guilds.setLogChannel(10, 5)
        lifecycle.onChannelDelete(10, 6)
        assertEquals(5, guilds.settings(10).logChannelId)
        lifecycle.onChannelDelete(10, 5)
        assertNull(guilds.settings(10).logChannelId)
        lifecycle.onChannelDelete(77, 5) // unknown guild: nothing happens
    }

    @Test
    fun channelDeleteInvalidatesOnlyAfterTheClearCommitted() {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        guilds.setLogChannel(10, 5)
        val seen = mutableListOf<Long?>()
        val lifecycle = Lifecycle(db)
        lifecycle.onChannelDelete(10, 6) { seen += -1 } // not the log channel: no invalidation
        assertEquals(emptyList(), seen)
        lifecycle.onChannelDelete(10, 5) { seen += guilds.settings(10).logChannelId } // already cleared when it runs
        assertEquals(listOf<Long?>(null), seen)
    }

    @Test
    fun guildLeaveDeletesThatGuildsData() {
        val db = openTempDb(tmp)
        val guilds = GuildsRepo(db)
        guilds.setLogChannel(10, 5)
        guilds.setLogChannel(11, 5)
        Lifecycle(db).onGuildLeave(10)
        assertNull(guilds.settings(10).logChannelId)
        assertEquals(5, guilds.settings(11).logChannelId)
    }

    @Test
    fun purgeOnceDeletesOldHistoryAtTheInjectedTime() {
        val db = openTempDb(tmp)
        val modLog = ModLogRepo(db)
        modLog.insertModAction(NewModAction(10, 99, 1, ModActionKind.BAN))
        db.exec("UPDATE mod_actions SET created_at = 0")
        val lifecycle = Lifecycle(db, now = { PUNISHMENT_RETENTION_SECS + 1 })
        assertEquals(1, lifecycle.purgeOnce())
        assertEquals(0, lifecycle.purgeOnce())
        assertEquals(PURGE_INTERVAL_MS, 3_600_000)
    }

    @Test
    fun purgeJobRunsAtOnceThenPeriodicallyAndStopsWhenCancelled() = runBlocking {
        val db = openTempDb(tmp)
        val modLog = ModLogRepo(db)
        val lifecycle = Lifecycle(db, now = { PUNISHMENT_RETENTION_SECS + 1 })
        modLog.insertModAction(NewModAction(10, 99, 1, ModActionKind.BAN))
        db.exec("UPDATE mod_actions SET created_at = 0")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val job = lifecycle.startPurgeJob(scope, intervalMs = 30)
        waitUntil { db.count("SELECT COUNT(*) FROM mod_actions") == 0L }
        // A second round purges what appears later.
        modLog.insertModAction(NewModAction(10, 99, 2, ModActionKind.KICK))
        db.exec("UPDATE mod_actions SET created_at = 0")
        waitUntil { db.count("SELECT COUNT(*) FROM mod_actions") == 0L }
        job.cancelAndJoin()
        assertFalse(job.isActive)
        modLog.insertModAction(NewModAction(10, 99, 3, ModActionKind.KICK))
        db.exec("UPDATE mod_actions SET created_at = 0")
        Thread.sleep(150)
        assertEquals(1, db.count("SELECT COUNT(*) FROM mod_actions"), "a cancelled job purges nothing more")
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun purgeOnceDropsNotesAfter180DaysAndRaidEventsAfter30() {
        val db = openTempDb(tmp)
        val now = 1_800_000_000L
        val notes = NotesRepo(db)
        val raids = RaidRepo(db)
        notes.add(1, 2, 3, "old", now = now - NOTE_RETENTION_SECS - 1)
        notes.add(1, 2, 3, "edge", now = now - NOTE_RETENTION_SECS)
        notes.add(1, 2, 3, "new", now = now - 10)
        raids.recordDetection(1, 12, now - RAID_EVENT_RETENTION_SECS - 1)
        raids.recordDetection(1, 14, now - 5)
        assertEquals(2, Lifecycle(db, now = { now }).purgeOnce())
        assertEquals(listOf("new", "edge"), notes.list(1, 2).map { it.text })
        assertEquals(1, raids.detectionsSince(1, 0))
        assertEquals(0, Lifecycle(db, now = { now }).purgeOnce())
    }

    @Test
    fun guildLeaveRemovesNewTablesAndChannelDeleteDropsItsLock() {
        val db = openTempDb(tmp)
        val locks = LocksRepo(db)
        val lifecycle = Lifecycle(db)
        val none = OverwriteBackup(1, OverwriteTarget.ROLE, false)
        locks.lock(ChannelLock(1, 10, listOf(none)))
        locks.lock(ChannelLock(1, 11, listOf(none.copy(hadOverwrite = true, prevAllow = 4))))
        locks.lock(ChannelLock(2, 10, listOf(none.copy(targetId = 2))))
        lifecycle.onChannelDelete(1, 10)
        assertNull(locks.get(1, 10))
        assertEquals(listOf(11L), locks.list(1).map { it.channel })
        assertEquals(1, locks.list(2).size, "same channel id in another guild stays")
        assertEquals(2, db.count("SELECT COUNT(*) FROM channel_lock_overwrites"), "the deleted channel's overwrites went too")
        NotesRepo(db).add(1, 2, 3, "x")
        CustomPhrasesRepo(db).add(1, "free nitro", "free nitro", 3)
        RaidRepo(db).start(1)
        lifecycle.onGuildLeave(1)
        for (t in listOf("channel_locks", "channel_lock_overwrites", "mod_notes", "custom_phrases", "raid_state")) {
            assertEquals(0, db.count("SELECT COUNT(*) FROM $t WHERE guild_id = 1"), t)
        }
        assertEquals(1, locks.list(2).size)
    }

    private fun waitUntil(cond: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!cond()) {
            assertTrue(System.nanoTime() < end, "timed out")
            Thread.sleep(10)
        }
    }
}
