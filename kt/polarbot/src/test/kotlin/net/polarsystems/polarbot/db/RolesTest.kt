package net.polarsystems.polarbot.db

import net.polarsystems.polarbot.permissions.Level
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RolesTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun roleLevelsRoundtripAndRemove() {
        val repo = RolesRepo(openTempDb(tmp))
        val g = 10L
        repo.setRoleLevel(g, 1, Level.MOD)
        repo.setRoleLevel(g, 2, Level.ADMIN)
        repo.setRoleLevel(g, 1, Level.OWNER)
        repo.setRoleLevel(11, 3, Level.MOD)
        assertEquals(listOf(1L to Level.OWNER, 2L to Level.ADMIN), repo.roleLevels(g))
        repo.setRoleLevel(g, 1, null)
        assertEquals(listOf(2L to Level.ADMIN), repo.roleLevels(g))
        repo.setRoleLevel(g, 5, null) // removing a missing mapping is fine
    }

    @Test
    fun corruptRoleLevelRowsAreSkipped() {
        val db = openTempDb(tmp)
        db.exec("INSERT INTO role_levels (guild_id, role_id, level) VALUES (10, 0, 2)")
        db.exec("INSERT INTO role_levels (guild_id, role_id, level) VALUES (10, -5, 2)")
        db.exec("INSERT INTO role_levels (guild_id, role_id, level) VALUES (10, 6, 3)")
        assertEquals(listOf(6L to Level.ADMIN), RolesRepo(db).roleLevels(10))
    }

    @Test
    fun levelOrderAndConversions() {
        assertEquals(listOf(Level.USER, Level.MOD, Level.ADMIN, Level.OWNER), Level.entries.sorted())
        assertEquals(listOf(1L, 2L, 3L, 4L), Level.entries.map { it.asI64() })
        for (l in Level.entries) assertEquals(l, Level.fromI64(l.asI64()))
        assertNull(Level.fromI64(0))
        assertNull(Level.fromI64(5))
    }
}
