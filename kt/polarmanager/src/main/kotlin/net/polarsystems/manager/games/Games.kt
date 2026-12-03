package net.polarsystems.manager.games

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.manager.config.GameConfig
import net.polarsystems.manager.config.HealthKind
import net.polarsystems.manager.config.isGameUnit
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameState
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

// Game servers (Rust `games.rs`): each one is its own systemd unit (`polar-game@<id>.service`), so restarting
// PolarManager never kills a game. Units are driven through `systemctl` (ruling R5-2; the same D-Bus calls, so the
// polkit rule applies unchanged) behind [UnitControl]. The supervisor restarts crashed or hung servers, at most
// `restart_limit.max` times per window. It never starts a stopped (`inactive`) server: that is always somebody's
// decision. An admin stop also suppresses restarts of a unit that ends up `failed` while stopping, and survives a
// restart of PolarManager ([GameManager.restoreWanted]).

class ControlException(message: String) : Exception(message)

/** systemd's `ActiveState` and `SubState` of a unit. */
data class UnitStatus(val activeState: String, val subState: String) {
    val gameState: GameState
        get() = when (activeState) {
            "active", "reloading", "refreshing" -> GameState.RUNNING
            "activating" -> GameState.STARTING
            "deactivating" -> GameState.STOPPING
            "inactive", "maintenance" -> GameState.STOPPED
            "failed" -> GameState.FAILED
            else -> GameState.UNKNOWN
        }
}

/** Start/stop/restart/status of a systemd unit; only ever handed `polar-game@` units. Throws [ControlException]. */
interface UnitControl {
    suspend fun start(unit: String)
    suspend fun stop(unit: String)
    suspend fun restart(unit: String)
    suspend fun status(unit: String): UnitStatus
}

/**
 * `systemctl` (no shell, fixed arguments, 5 s timeout). Jobs are queued with `--no-block`, as Rust's `StartUnit`
 * returns once the job is enqueued; `--no-ask-password` so a missing polkit rule fails instead of prompting.
 */
class SystemctlUnitControl(private val systemctl: String = "systemctl") : UnitControl {
    private suspend fun run(vararg args: String): String = withContext(Dispatchers.IO) {
        val proc = try {
            ProcessBuilder(listOf(systemctl, "--no-ask-password") + args)
                .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
                .redirectErrorStream(true)
                .start()
        } catch (e: java.io.IOException) {
            net.polarsystems.db.SpawnGuard.check(e, "systemctl")
            throw ControlException("systemctl error: cannot run systemctl")
        }
        val out = java.util.concurrent.CompletableFuture.supplyAsync { proc.inputStream.readBytes().toString(Charsets.UTF_8) }
        if (!proc.waitFor(5, TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            throw ControlException("systemctl error: timed out")
        }
        val text = out.get()
        if (proc.exitValue() != 0) throw ControlException("systemctl error: ${text.lineSequence().firstOrNull()?.take(200).orEmpty()}")
        text
    }

    override suspend fun start(unit: String) { run("--no-block", "start", unit) }
    override suspend fun stop(unit: String) { run("--no-block", "stop", unit) }
    override suspend fun restart(unit: String) { run("--no-block", "restart", unit) }

    override suspend fun status(unit: String): UnitStatus {
        val lines = run("show", "--property=ActiveState", "--property=SubState", unit).lines()
        fun prop(k: String) = lines.firstOrNull { it.startsWith("$k=") }?.substringAfter('=')?.ifEmpty { null } ?: "unknown"
        return UnitStatus(prop("ActiveState"), prop("SubState"))
    }
}

/** What the supervisor did, for logs and the bot. */
sealed interface SuperviseEvent {
    val game: GameId
    data class Restarted(override val game: GameId, val reason: String) : SuperviseEvent
    data class GaveUp(override val game: GameId) : SuperviseEvent
    data class RestartFailed(override val game: GameId, val error: String) : SuperviseEvent
}

private class Runtime(var startedAt: Long) {
    /** What an admin last asked for; `null` until then (follow systemd). */
    var wantedRunning: Boolean? = null
    var consecutiveFailures = 0L
    /** Times of automatic restarts inside the window. */
    val restarts = ArrayDeque<Long>()
    /** Auto-restart gave up (too many restarts) until an admin starts the server. */
    var gaveUp = false
    var lastCheck = 0L
}

private class Game(val config: GameConfig, val unit: String, val rt: Runtime)

class GameManager(configs: List<GameConfig>, private val control: UnitControl, now: Long) {
    private val log = LoggerFactory.getLogger(GameManager::class.java)
    private val games = configs.map { Game(it, it.unitName, Runtime(now)) }

    /** Last message (PolarCraft) or poll (PolarScript) per game. */
    private val heartbeats = HashMap<GameId, Long>()

    fun config(id: GameId): GameConfig? = find(id)?.config
    private fun find(id: GameId) = games.firstOrNull { it.config.id == id }
    val ids: List<GameId> get() = games.map { it.config.id }

    /** Sets what an admin last asked for (from the audit log at startup). */
    fun restoreWanted(id: GameId, wantedRunning: Boolean) {
        find(id)?.let { synchronized(it.rt) { it.rt.wantedRunning = wantedRunning } }
    }

    fun heartbeat(id: GameId, now: Long) = synchronized(heartbeats) { heartbeats[id] = now }
    fun lastHeartbeat(id: GameId): Long? = synchronized(heartbeats) { heartbeats[id] }

    /** Every configured game with its current state (`unknown` when systemd can't be asked). */
    suspend fun overview(): List<Pair<GameConfig, GameState>> = games.map { g ->
        g.config to try {
            control.status(g.unit).gameState
        } catch (e: ControlException) {
            log.warn("could not read unit state game={} error={}", g.config.id, e.message)
            GameState.UNKNOWN
        }
    }

    /** Runs an admin action and returns the state afterwards. Start/restart re-enable auto-restart; stop disables it. */
    suspend fun control(id: GameId, action: ControlAction, now: Long): GameState {
        val game = find(id) ?: throw ControlException("refusing to control `$id`: not a polar-game@ unit")
        if (!isGameUnit(game.unit)) throw ControlException("refusing to control `${game.unit}`: not a polar-game@ unit")
        when (action) {
            ControlAction.START, ControlAction.RESTART -> {
                if (action == ControlAction.START) control.start(game.unit) else control.restart(game.unit)
                synchronized(game.rt) {
                    game.rt.wantedRunning = true
                    game.rt.gaveUp = false
                    game.rt.consecutiveFailures = 0
                    game.rt.startedAt = now
                }
            }
            ControlAction.STOP -> {
                control.stop(game.unit)
                synchronized(game.rt) { game.rt.wantedRunning = false }
            }
            ControlAction.STATUS -> {}
        }
        return control.status(game.unit).gameState
    }

    /** One health pass over every game with `auto_restart`. */
    suspend fun supervise(now: Long): List<SuperviseEvent> = superviseWhere(now) { true }

    /** [supervise] for the games whose `health.interval_secs` has passed since their last check. */
    suspend fun superviseDue(now: Long): List<SuperviseEvent> = superviseWhere(now) { g ->
        synchronized(g.rt) {
            if (now - g.rt.lastCheck >= g.config.health.intervalSecs) {
                g.rt.lastCheck = now
                true
            } else {
                false
            }
        }
    }

    private suspend fun superviseWhere(now: Long, due: (Game) -> Boolean): List<SuperviseEvent> =
        games.filter { it.config.autoRestart && due(it) }.mapNotNull { superviseOne(it, now) }

    private suspend fun superviseOne(game: Game, now: Long): SuperviseEvent? {
        val id = game.config.id
        synchronized(game.rt) { if (game.rt.gaveUp || game.rt.wantedRunning == false) return null }
        val state = try {
            control.status(game.unit).gameState
        } catch (e: ControlException) {
            log.warn("could not read unit state game={} error={}", id, e.message)
            return null
        }
        val reason = when (state) {
            GameState.FAILED -> "unit failed"
            // Stopped is never restarted: a crash ends in `failed`, so `inactive` means somebody stopped it.
            GameState.RUNNING -> {
                val healthy = healthy(game, now)
                synchronized(game.rt) {
                    val inGrace = now < game.rt.startedAt + game.config.health.startupGraceSecs
                    if (healthy || inGrace) {
                        game.rt.consecutiveFailures = 0
                        null
                    } else {
                        game.rt.consecutiveFailures++
                        log.warn("health check failed game={} failures={}", id, game.rt.consecutiveFailures)
                        if (game.rt.consecutiveFailures >= game.config.health.failuresBeforeRestart) "health check failed" else null
                    }
                }
            }
            else -> null
        } ?: return null
        synchronized(game.rt) {
            val window = game.config.restartLimit.windowSecs
            while (game.rt.restarts.firstOrNull()?.let { it <= now - window } == true) game.rt.restarts.removeFirst()
            if (game.rt.restarts.size >= game.config.restartLimit.max) {
                game.rt.gaveUp = true
                log.error("too many automatic restarts; auto-restart disabled until the server is started again game={}", id)
                return SuperviseEvent.GaveUp(id)
            }
            game.rt.restarts.addLast(now)
            game.rt.consecutiveFailures = 0
            game.rt.startedAt = now
        }
        log.warn("restarting game server game={} reason={}", id, reason)
        return try {
            control.restart(game.unit)
            SuperviseEvent.Restarted(id, reason)
        } catch (e: ControlException) {
            SuperviseEvent.RestartFailed(id, e.message.orEmpty())
        }
    }

    private suspend fun healthy(game: Game, now: Long): Boolean {
        val h = game.config.health
        return when (h.kind) {
            HealthKind.NONE -> true
            HealthKind.TCP -> {
                val port = h.port ?: return true
                withContext(Dispatchers.IO) {
                    withTimeoutOrNull(3_000) {
                        runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 3_000) } }.isSuccess
                    } ?: false
                }
            }
            HealthKind.HEARTBEAT -> lastHeartbeat(game.config.id)?.let { now - it <= h.maxSilenceSecs } ?: false
        }
    }
}
