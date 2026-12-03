package net.polarsystems.manager

import kotlinx.coroutines.runBlocking
import net.polarsystems.manager.config.GameConfig
import net.polarsystems.manager.config.GameKind
import net.polarsystems.manager.config.HealthConfig
import net.polarsystems.manager.config.HealthKind
import net.polarsystems.manager.config.RestartLimit
import net.polarsystems.manager.games.ControlException
import net.polarsystems.manager.games.GameManager
import net.polarsystems.manager.games.SuperviseEvent
import net.polarsystems.manager.games.UnitControl
import net.polarsystems.manager.games.UnitStatus
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameState
import java.net.ServerSocket
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Records calls; [state] is what `status` reports. */
class FakeControl(@Volatile var state: String) : UnitControl {
    private val log = Collections.synchronizedList(mutableListOf<String>())
    val calls: List<String> get() = log.toList()

    private fun record(what: String, unit: String, newState: String) {
        log += "$what $unit"
        state = newState
    }

    override suspend fun start(unit: String) = record("start", unit, "active")
    override suspend fun stop(unit: String) = record("stop", unit, "inactive")
    override suspend fun restart(unit: String) = record("restart", unit, "active")
    override suspend fun status(unit: String) = UnitStatus(state, "running")
}

/** Ports of the tests in `games.rs`. */
class GamesTest {
    private fun game(id: String, health: HealthConfig = HealthConfig()) =
        GameConfig(GameId(id), GameKind.MINECRAFT, null, true, health, RestartLimit(2, 3600))

    private fun run(block: suspend () -> Unit) = runBlocking { block() }

    @Test
    fun controlGoesThroughTheUnit() = run {
        val fake = FakeControl("inactive")
        val gm = GameManager(listOf(game("mc1")), fake, NOW)
        val mc1 = GameId("mc1")
        assertEquals(GameState.STOPPED, gm.control(mc1, ControlAction.STATUS, NOW))
        assertEquals(GameState.RUNNING, gm.control(mc1, ControlAction.START, NOW))
        assertEquals(GameState.RUNNING, gm.control(mc1, ControlAction.RESTART, NOW))
        assertEquals(GameState.STOPPED, gm.control(mc1, ControlAction.STOP, NOW))
        assertEquals(listOf("start polar-game@mc1.service", "restart polar-game@mc1.service", "stop polar-game@mc1.service"), fake.calls)
        assertFailsWith<ControlException> { gm.control(GameId("nope"), ControlAction.START, NOW) }
        assertTrue(gm.supervise(NOW + 10_000).isEmpty())
    }

    @Test
    fun failedUnitIsRestartedWithARateLimit() = run {
        val fake = FakeControl("failed")
        val gm = GameManager(listOf(game("mc1")), fake, NOW)
        var t = NOW
        repeat(2) {
            assertIs<SuperviseEvent.Restarted>(gm.supervise(t).single())
            fake.state = "failed"
            t += 60
        }
        assertIs<SuperviseEvent.GaveUp>(gm.supervise(t).single())
        assertTrue(gm.supervise(t + 60).isEmpty())
        assertEquals(2, fake.calls.size)
        val mc1 = GameId("mc1")
        gm.control(mc1, ControlAction.START, t)
        fake.state = "failed"
        assertIs<SuperviseEvent.GaveUp>(gm.supervise(t + 120).single())
        gm.control(mc1, ControlAction.START, t)
        fake.state = "failed"
        assertIs<SuperviseEvent.Restarted>(gm.supervise(t + 7200).single())
    }

    @Test
    fun stoppedUnitsAreNeverStartedAndAdminStopsStick() = run {
        val fake = FakeControl("active")
        val gm = GameManager(listOf(game("sw")), fake, NOW)
        val sw = GameId("sw")
        gm.control(sw, ControlAction.START, NOW)
        fake.state = "inactive"
        assertTrue(gm.supervise(NOW + 600).isEmpty())
        gm.control(sw, ControlAction.STOP, NOW)
        fake.state = "failed"
        assertTrue(gm.supervise(NOW + 1200).isEmpty())
        val fresh = GameManager(listOf(game("sw")), fake, NOW)
        fresh.restoreWanted(sw, false)
        assertTrue(fresh.supervise(NOW + 1200).isEmpty())
        assertEquals(listOf("start polar-game@sw.service", "stop polar-game@sw.service"), fake.calls)
    }

    @Test
    fun heartbeatHealthRestartsAfterRepeatedFailures() = run {
        val health = HealthConfig(kind = HealthKind.HEARTBEAT, maxSilenceSecs = 60, failuresBeforeRestart = 2, startupGraceSecs = 100)
        val fake = FakeControl("active")
        val gm = GameManager(listOf(game("mc1", health)), fake, NOW)
        val mc1 = GameId("mc1")
        assertTrue(gm.supervise(NOW + 50).isEmpty())
        gm.heartbeat(mc1, NOW + 150)
        assertTrue(gm.supervise(NOW + 200).isEmpty())
        assertTrue(gm.supervise(NOW + 300).isEmpty())
        val e = gm.supervise(NOW + 330).single()
        assertTrue(e is SuperviseEvent.Restarted && "health" in e.reason, "$e")
    }

    @Test
    fun tcpHealthProbe() = run {
        val listener = ServerSocket(0)
        val health = HealthConfig(kind = HealthKind.TCP, port = listener.localPort, failuresBeforeRestart = 1, startupGraceSecs = 0)
        val fake = FakeControl("active")
        val gm = GameManager(listOf(game("mc1", health)), fake, NOW)
        assertTrue(gm.supervise(NOW + 1).isEmpty())
        listener.close()
        assertIs<SuperviseEvent.Restarted>(gm.supervise(NOW + 2).single())
    }

    @Test
    fun unitStatesMapToGameStates() {
        fun s(a: String) = UnitStatus(a, "").gameState
        assertEquals(GameState.RUNNING, s("active"))
        assertEquals(GameState.FAILED, s("failed"))
        assertEquals(GameState.STOPPED, s("inactive"))
        assertEquals(GameState.STARTING, s("activating"))
        assertEquals(GameState.UNKNOWN, s("weird"))
    }
}
