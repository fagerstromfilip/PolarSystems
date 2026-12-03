package net.polarsystems.polarbot.permissions

import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.openTempDb
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PingRolesTest {
    @TempDir
    lateinit var tmp: Path

    private val g = 1L

    private class Env(val roles: RolesRepo, val scan: ScanRepo, val ping: PingRoles)

    private fun env(exists: (Long, Long) -> Boolean = { _, _ -> true }): Env {
        val db = openTempDb(tmp)
        val roles = RolesRepo(db)
        val scan = ScanRepo(db)
        return Env(roles, scan, PingRoles(roles, scan, exists))
    }

    @Test
    fun theExplicitScannerModRoleWins() = runBlocking {
        val e = env()
        e.roles.setRoleLevel(g, 5, Level.MOD)
        e.scan.updateScanSettings(e.scan.scanSettings(g).copy(modRoleId = 9))
        assertEquals(listOf(9L), e.ping.pingRoles(g))
    }

    @Test
    fun withoutOneThePermsModAndAdminRolesAreUsedCappedAtThree() = runBlocking {
        val e = env()
        e.roles.setRoleLevel(g, 5, Level.MOD)
        e.roles.setRoleLevel(g, 6, Level.USER)
        e.roles.setRoleLevel(g, 7, Level.ADMIN)
        assertEquals(listOf(5L, 7L), e.ping.pingRoles(g))
        e.roles.setRoleLevel(g, 8, Level.MOD)
        e.roles.setRoleLevel(g, 9, Level.MOD)
        assertEquals(listOf(5L, 7L, 8L), e.ping.pingRoles(g))
    }

    @Test
    fun deletedRolesAreSkippedAndNothingMappedMeansNobody() = runBlocking {
        val e = env { _, r -> r != 5L }
        assertTrue(e.ping.pingRoles(g).isEmpty())
        e.roles.setRoleLevel(g, 5, Level.MOD)
        assertTrue(e.ping.pingRoles(g).isEmpty())
        e.roles.setRoleLevel(g, 6, Level.ADMIN)
        assertEquals(listOf(6L), e.ping.pingRoles(g))
    }
}
