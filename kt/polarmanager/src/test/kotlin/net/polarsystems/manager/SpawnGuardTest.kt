package net.polarsystems.manager

import net.polarsystems.db.SpawnGuard
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpawnGuardTest {
    @BeforeTest fun fresh() = SpawnGuard.resetForTest()

    private val broken = IOException("Cannot run program \"systemctl\": error=0, Incorrect Java version: 25.0.5+8 jspawnhelper version 25.0.5.1+2")

    /** A spawner that fails like a JVM that outlived its Java package upgrade. */
    private fun spawn(fail: IOException, exits: MutableList<Int>) =
        try { throw fail } catch (e: IOException) { SpawnGuard.check(e, "systemctl") { exits += it } }

    @Test fun `broken spawn requests one restart`() {
        val exits = mutableListOf<Int>()
        repeat(3) { spawn(broken, exits) }
        assertEquals(listOf(SpawnGuard.EXIT_RESPAWN), exits)
        assertEquals(75, SpawnGuard.EXIT_RESPAWN)
    }

    @Test fun `cause chain is searched`() {
        val exits = mutableListOf<Int>()
        spawn(IOException("wrapped", IOException("This command is not for general use")), exits)
        assertEquals(1, exits.size)
    }

    @Test fun `missing binary does not restart`() {
        val exits = mutableListOf<Int>()
        spawn(IOException("Cannot run program \"tesseract\": error=2, No such file or directory"), exits)
        assertTrue(exits.isEmpty())
    }
}
