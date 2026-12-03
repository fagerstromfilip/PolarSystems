package net.polarsystems.manager.app

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.plugins.origin
import io.ktor.server.request.queryString
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.close
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import net.polarsystems.manager.EXIT_CONFIG
import net.polarsystems.manager.auth.AuthSetupException
import net.polarsystems.manager.auth.Clients
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.GameManager
import net.polarsystems.manager.games.SystemctlUnitControl
import net.polarsystems.manager.games.UnitControl
import net.polarsystems.manager.hub.Hub
import net.polarsystems.manager.platform.readSecret
import net.polarsystems.manager.scan.PolarChatScanner
import net.polarsystems.manager.shim.Shim
import net.polarsystems.manager.ws.wsSession
import net.polarsystems.proto.MAX_FRAME_BYTES
import org.slf4j.LoggerFactory
import java.net.InetAddress
import java.nio.file.Path

// Startup, background jobs, the HTTP server and graceful shutdown (Rust `app.rs`). One Ktor CIO server (ruling R5-1)
// on `[server] bind` serves `GET /v1/ws`, `GET /stormworks/v1/{endpoint}` and `GET /healthz`.

private val log = LoggerFactory.getLogger("net.polarsystems.manager.app")

/** Unix seconds. */
fun now(): Long = System.currentTimeMillis() / 1000

/** Unix milliseconds. */
fun nowMs(): Long = System.currentTimeMillis()

/** Builds the hub with the real systemd control; the last admin start/stop of each game survives a restart. */
fun buildHub(
    config: Config, clients: Clients, control: UnitControl = SystemctlUnitControl(),
    creator: net.polarsystems.manager.games.GameCreator? = net.polarsystems.manager.games.GameCreator.forConfig(config),
): Hub {
    val store = Store.open(config.database.path)
    val games = GameManager(config.games, control, now())
    for (id in games.ids) {
        try {
            store.lastServerControl(id)?.let { games.restoreWanted(id, it) }
        } catch (e: Exception) {
            log.warn("could not read the last server control game={} error={}", id, e.toString())
        }
    }
    return Hub(store, PolarChatScanner(config.scan), games, clients, config.server.heartbeatSecs, creator = creator, debugConfig = config.log.debug, debugFlag = debugFlagPath(config), logRequests = true)
}

/** The file `polarmanager debug on` creates (next to the database). */
fun debugFlagPath(config: Config): java.nio.file.Path = config.database.path.resolveSibling("debug.on")

/** Retention purge, supervisor, sweeps and threat-list reloads until [scope] is cancelled. */
fun startJobs(scope: CoroutineScope, hub: Hub, refreshHours: Long): List<Job> = listOf(
    scope.launch {
        while (isActive) {
            try {
                val stats = withContext(Dispatchers.IO) { hub.store.purge(now()) }
                log.info("retention purge done stats={}", stats)
                hub.debug("manager", "action", null, "retention purge $stats")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.error("retention purge failed error={}", e.toString())
            }
            delay(3_600_000)
        }
    },
    scope.launch {
        while (isActive) {
            delay(5_000)
            val now = now()
            hub.reportSupervision(hub.games.superviseDue(now))
            hub.sweep(now)
        }
    },
    scope.launch {
        while (isActive) {
            try {
                withContext(Dispatchers.IO) { hub.scanner.reload() }?.let { log.info("threat lists loaded hosts={}", it) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.error("threat-list reload failed error={}", e.toString())
            }
            delay(maxOf(refreshHours, 1) * 3_600_000)
        }
    },
)

private fun isLoopback(host: String): Boolean = try {
    InetAddress.getByName(host).isLoopbackAddress
} catch (_: Exception) {
    false
}

/** The Ktor application: the three routes. */
fun Application.polarmanager(hub: Hub, maxConnections: Int) {
    install(WebSockets) {
        maxFrameSize = MAX_FRAME_BYTES.toLong()
        masking = false
    }
    val connections = Semaphore(maxConnections)
    val shim = Shim(hub, ::now)
    routing {
        get("/healthz") { call.respondText("ok\n", ContentType.Text.Plain.withCharset(Charsets.UTF_8)) }
        get("/stormworks/v1/{endpoint}") {
            val r = shim.handle(isLoopback(call.request.origin.remoteAddress), call.parameters["endpoint"].orEmpty(), call.request.queryString())
            call.respondText(r.body, ContentType.Text.Plain.withCharset(Charsets.UTF_8), HttpStatusCode.fromValue(r.status))
        }
        webSocket("/v1/ws") {
            // Over the limit: closed at once (1013, try again later); Rust answers HTTP 503 before the upgrade.
            if (!connections.tryAcquire()) {
                log.warn("connection limit reached; WebSocket refused")
                close(io.ktor.websocket.CloseReason(1013, "try again later"))
                return@webSocket
            }
            try {
                wsSession(this, hub, call.request.origin.remoteAddress)
            } finally {
                connections.release()
            }
        }
    }
}

fun startServer(hub: Hub, config: Config, port: Int = config.server.bind.port): EmbeddedServer<*, *> =
    embeddedServer(CIO, host = config.server.bind.address.hostAddress, port = port) {
        polarmanager(hub, config.server.maxConnections.toInt())
    }.start(wait = false)

/** Runs PolarManager until SIGTERM/SIGINT; the process exit status. */
fun run(config: Config, configPath: Path): Int {
    val clients = try {
        Clients.load(config.clients) { readSecret(it) }
    } catch (e: AuthSetupException) {
        log.error("client tokens error={}", e.message)
        return EXIT_CONFIG
    }
    log.info("starting polarmanager config={}", configPath)
    val hub = try {
        buildHub(config, clients)
    } catch (e: Exception) {
        log.error("fatal error error={}", e.toString())
        return 1
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    startJobs(scope, hub, config.scan.refreshHours)
    net.polarsystems.manager.link.LinkDialer(net.polarsystems.manager.link.LinkStore(net.polarsystems.manager.link.linksDir(config)), hub, net.polarsystems.manager.link.newHttpClient(), scope).start()
    val server = try {
        startServer(hub, config)
    } catch (e: Exception) {
        log.error("fatal error error={}", e.toString())
        return 1
    }
    log.info("listening addr={} games={} clients={}", config.server.bind, config.games.size, config.clients.size)
    val stopped = java.util.concurrent.CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread({
            log.info("shutting down")
            scope.cancel()
            // Gives WebSocket sessions a moment to send their close frames.
            server.stop(1_000, 3_000)
            hub.store.close()
            log.info("stopped")
            stopped.countDown()
            // SIGTERM (systemd) must end in status 0, but the JVM exits 143 after the hooks (as the bot does).
            Runtime.getRuntime().halt(0)
        }, "polarmanager-shutdown"),
    )
    stopped.await()
    return 0
}
