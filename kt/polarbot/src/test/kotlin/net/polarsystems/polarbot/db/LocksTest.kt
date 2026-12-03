package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocksTest {
    @TempDir
    lateinit var tmp: Path

    private fun role(id: Long, had: Boolean = false, allow: Long = 0, deny: Long = 0) =
        OverwriteBackup(id, OverwriteTarget.ROLE, had, allow, deny)

    @Test
    fun storesEveryTouchedOverwriteExactly() {
        val repo = LocksRepo(openTempDb(tmp))
        val big = (1L shl 50) or 0x800L // a permission bit set above 2^32
        val everyone = role(1, had = true, allow = big, deny = 0x400)
        val mod = role(500) // no overwrite before
        val bot = OverwriteBackup(900, OverwriteTarget.MEMBER, true, 0x800, 0)
        assertTrue(repo.lock(ChannelLock(1, 10, listOf(bot, mod, everyone), lockedAt = 77)))
        assertTrue(repo.lock(ChannelLock(1, 11, listOf(role(1)), serverWide = true), now = 88))
        // Overwrites come back ordered by target id.
        assertEquals(ChannelLock(1, 10, listOf(everyone, mod, bot), false, 77), repo.get(1, 10))
        assertEquals(ChannelLock(1, 11, listOf(role(1)), true, 88), repo.get(1, 11))
        assertNull(repo.get(1, 12))
        assertNull(repo.get(2, 10))
    }

    @Test
    fun aSecondLockKeepsTheFirstPreviousState() {
        val db = openTempDb(tmp)
        val repo = LocksRepo(db)
        assertTrue(repo.lock(ChannelLock(1, 10, listOf(role(1, true, 8, 2), role(500)), lockedAt = 1)))
        // The channel is already locked: its overwrites now are the locked ones, which must not replace the stored state.
        assertFalse(repo.lock(ChannelLock(1, 10, listOf(role(1, true, 0, 0x800), role(500, true, 0x800, 0), role(600)), lockedAt = 2)))
        val got = repo.get(1, 10)!!
        assertEquals(listOf(role(1, true, 8, 2), role(500)), got.overwrites)
        assertEquals(1L, got.lockedAt)
        assertEquals(2, db.count("SELECT COUNT(*) FROM channel_lock_overwrites"), "the rejected second lock wrote no children")
    }

    @Test
    fun removeOverwritesKeepsWhatIsLeftAndDropsTheLockWithTheLastOne() {
        val db = openTempDb(tmp)
        val repo = LocksRepo(db)
        repo.lock(ChannelLock(1, 10, listOf(role(1, true, 8, 2), role(500), role(600))))
        assertFalse(repo.removeOverwrites(1, 10, listOf(1L, 500L)))
        assertEquals(listOf(role(600)), repo.get(1, 10)!!.overwrites)
        assertFalse(repo.removeOverwrites(1, 10, emptyList()))
        assertTrue(repo.removeOverwrites(1, 10, listOf(600L)))
        assertNull(repo.get(1, 10))
        assertEquals(0, db.count("SELECT COUNT(*) FROM channel_lock_overwrites"))
    }

    @Test
    fun lockOrMergeIgnoresLeftoversButNotAnActiveLock() {
        val db = openTempDb(tmp)
        val repo = LocksRepo(db)
        // Leftover of a partly failed unlock: only role 500 is still stored, no @everyone (target 1) backup.
        repo.lock(ChannelLock(1, 10, listOf(role(500, true, 3, 4))))
        assertFalse(repo.isLocked(1, 10))
        assertEquals(setOf(1L, 600L), repo.lockOrMerge(ChannelLock(1, 10, listOf(role(1), role(500, true, 99, 0), role(600)), serverWide = true)))
        val got = repo.get(1, 10)!!
        assertEquals(listOf(role(1), role(500, true, 3, 4), role(600)), got.overwrites, "the older backup of role 500 wins")
        assertTrue(got.serverWide)
        assertTrue(repo.isLocked(1, 10))
        assertNull(repo.lockOrMerge(ChannelLock(1, 10, listOf(role(1, true, 1, 1)))), "active: nothing written")
        assertEquals(role(1), repo.get(1, 10)!!.overwrites.first())
    }

    @Test
    fun aMergedLockTakesTheNewServerWideFlag() {
        val repo = LocksRepo(openTempDb(tmp))
        repo.lock(ChannelLock(1, 10, listOf(role(500)), serverWide = true)) // leftover of a server lock
        assertEquals(setOf(1L), repo.lockOrMerge(ChannelLock(1, 10, listOf(role(1)), serverWide = false)))
        assertFalse(repo.get(1, 10)!!.serverWide)
        assertTrue(repo.list(1, serverWideOnly = true).isEmpty())
    }

    @Test
    fun serverLockedCountsOnlyActiveLocks() {
        val repo = LocksRepo(openTempDb(tmp))
        repo.lock(ChannelLock(1, 10, listOf(role(500)), serverWide = true))
        assertFalse(repo.serverLocked(1), "no @everyone backup: a leftover")
        repo.lock(ChannelLock(1, 11, listOf(role(1)), serverWide = true))
        assertTrue(repo.serverLocked(1))
        assertFalse(repo.serverLocked(2))
    }

    @Test
    fun lockIsAtomic() {
        val db = openTempDb(tmp)
        val repo = LocksRepo(db)
        // A bad child (validated up front) leaves nothing behind.
        assertFailsWith<IllegalArgumentException> { repo.lock(ChannelLock(1, 10, listOf(role(1), role(1)))) }
        assertFailsWith<IllegalArgumentException> { repo.lock(ChannelLock(1, 10, emptyList())) }
        assertEquals(0, db.count("SELECT COUNT(*) FROM channel_locks"))
        assertEquals(0, db.count("SELECT COUNT(*) FROM channel_lock_overwrites"))
    }

    @Test
    fun listServerLockedAndRemove() {
        val db = openTempDb(tmp)
        val repo = LocksRepo(db)
        assertFalse(repo.serverLocked(1))
        repo.lock(ChannelLock(1, 12, listOf(role(1), role(5)), serverWide = true))
        repo.lock(ChannelLock(1, 10, listOf(role(1))))
        repo.lock(ChannelLock(1, 11, listOf(role(1)), serverWide = true))
        repo.lock(ChannelLock(2, 10, listOf(role(2)), serverWide = true))
        assertEquals(listOf(10L, 11L, 12L), repo.list(1).map { it.channel })
        assertEquals(listOf(11L, 12L), repo.list(1, serverWideOnly = true).map { it.channel })
        assertEquals(2, repo.list(1).last().overwrites.size)
        assertTrue(repo.serverLocked(1))
        // Removing a lock (also of a channel that no longer exists on Discord) drops its overwrites too.
        assertTrue(repo.remove(1, 11))
        assertFalse(repo.remove(1, 11), "a channel that was deleted and cleaned up is not an error")
        assertEquals(listOf(10L, 12L), repo.list(1).map { it.channel })
        assertEquals(3, db.count("SELECT COUNT(*) FROM channel_lock_overwrites WHERE guild_id = 1") + 0, "overwrites of 10 and 12")
        assertEquals(1, repo.list(2).size)
        assertEquals(listOf(role(2)), repo.get(2, 10)!!.overwrites)
    }

    @Test
    fun locksSurviveARestart() {
        val file = tmp.resolve("restart.db")
        val first = Db.open(file)
        LocksRepo(first).lock(ChannelLock(1, 10, listOf(role(1, true, 3, 4))))
        first.close()
        Db.open(file).use { assertEquals(listOf(role(1, true, 3, 4)), LocksRepo(it).get(1, 10)!!.overwrites) }
    }

    @Test
    fun validation() {
        val db = openTempDb(tmp)
        val repo = LocksRepo(db)
        assertFailsWith<IllegalArgumentException> { repo.lock(ChannelLock(1, 1, listOf(role(1, true, allow = -1)))) }
        assertFailsWith<IllegalArgumentException> { repo.lock(ChannelLock(1, 1, listOf(role(1, false, deny = 4)))) }
        assertFailsWith<IllegalArgumentException> { repo.lock(ChannelLock(1, 1, listOf(role(0)))) }
        assertFailsWith<SQLException> {
            db.exec("INSERT INTO channel_lock_overwrites (guild_id, channel_id, target_id, target_type, had_overwrite) VALUES (1, 1, 1, 'user', 0)")
        }
        assertFailsWith<SQLException> {
            db.exec("INSERT INTO channel_lock_overwrites (guild_id, channel_id, target_id, target_type, had_overwrite) VALUES (1, 1, 1, 'role', 2)")
        }
    }
}
