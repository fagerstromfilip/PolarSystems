package net.polarsystems.manager.ws

import net.polarsystems.manager.config.MANAGER_TUNING
import io.ktor.websocket.CloseReason
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.manager.app.now
import net.polarsystems.manager.app.nowMs
import net.polarsystems.manager.hub.Hub
import net.polarsystems.manager.hub.MANAGER
import net.polarsystems.proto.DecodeException
import net.polarsystems.proto.EncodeTooLargeException
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.ErrorCode
import net.polarsystems.proto.ErrorMsg
import net.polarsystems.proto.MAX_MESSAGE_CHARS
import net.polarsystems.proto.Message
import net.polarsystems.proto.Origin
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.Text
import net.polarsystems.proto.Welcome
import net.polarsystems.proto.typeName
import org.slf4j.LoggerFactory

// The WebSocket endpoint (Rust `ws.rs`) for PolarBot, PolarCraft and admin tools:
// 1. the first frame must be `hello` within 10 s; its `from` names the client and its token is checked in constant
//    time. A failure answers `error` (`auth_failed`) and closes the connection (1008);
// 2. `welcome` with the granted capabilities (requested ∩ configured);
// 3. then every frame is rate limited, decoded strictly and handed to the hub. The manager pings every
//    `heartbeat_secs`; a client silent for three intervals is dropped.

val HELLO_TIMEOUT_MS: Long get() = MANAGER_TUNING["limits.hello_timeout_secs"] * 1000
private val AUTH_FAIL_DELAY_MS: Long get() = MANAGER_TUNING["limits.auth_fail_delay_ms"]
private val MAX_BAD_FRAMES: Int get() = MANAGER_TUNING["limits.max_bad_frames"].toInt()

private val log = LoggerFactory.getLogger("net.polarsystems.manager.ws")

private fun frame(env: Envelope): Frame? = try {
    Frame.Text(env.encode())
} catch (e: EncodeTooLargeException) {
    log.error("could not encode a message; dropped kind={}", env.message.typeName)
    null
}

private suspend fun refuse(s: DefaultWebSocketSession, code: ErrorCode, message: String) {
    frame(Envelope(MsgId("m0"), MANAGER, Message.Error(ErrorMsg(code, Text.lossy(MAX_MESSAGE_CHARS, message)))))?.let { runCatching { s.send(it) } }
    runCatching { s.close(CloseReason(1008, "policy violation")) }
}

/** Sends [f]; false when the session is already closed (the receive loop then ends and the session is unregistered). */
private suspend fun sendOrClosed(s: DefaultWebSocketSession, f: Frame): Boolean = try {
    s.send(f)
    true
} catch (_: ClosedSendChannelException) {
    false
}

/**
 * One client session. [preauth]: a paired link the manager dialed out to (it authenticated the bot with the link token and
 * TLS, so there is no `hello`): the session starts as that client, with exactly its granted capabilities.
 */
suspend fun wsSession(s: DefaultWebSocketSession, hub: Hub, peer: String, preauth: net.polarsystems.manager.auth.ClientInfo? = null,
    /** A paired link only: a frame that is a link frame (`{"t":...}`, not a game envelope) goes here; true ends the session. */
    onLinkFrame: ((String) -> Boolean)? = null,
) {
    // 1. hello
    val first = if (preauth != null) null else withTimeoutOrNull(HELLO_TIMEOUT_MS) {
        try {
            s.incoming.receive()
        } catch (_: ClosedReceiveChannelException) {
            null
        }
    }
    if (preauth == null && first == null) return
    if (preauth == null && first !is Frame.Text) return refuse(s, ErrorCode.AUTH_FAILED, "the first frame must be a hello")
    val env = if (preauth != null) Envelope(MsgId("link-1"), preauth.name, Message.HelloMsg(net.polarsystems.proto.Hello(preauth.kind, net.polarsystems.proto.Token("x".repeat(32)), preauth.capabilities, net.polarsystems.proto.Line.of(64, "link")))) else try {
        Envelope.decode((first as Frame.Text).readText())
    } catch (e: DecodeException) {
        log.warn("invalid hello peer={} error={}", peer, e.message)
        return refuse(s, e.code, e.message.orEmpty())
    }
    val hello = (env.message as? Message.HelloMsg)?.body ?: return refuse(s, ErrorCode.AUTH_FAILED, "the first message must be hello")
    val info = preauth ?: hub.clients.verify(env.from, hello.token.expose())?.takeIf { it.kind == hello.kind }
    if (info == null) {
        log.warn("authentication failed peer={} client={}", peer, env.from)
        delay(AUTH_FAIL_DELAY_MS)
        return refuse(s, ErrorCode.AUTH_FAILED, "authentication failed")
    }
    val granted = info.copy(
        capabilities = info.capabilities.filter { it in hello.capabilities },
        modern = preauth != null || hello.kind != net.polarsystems.proto.ClientKind.BOT || hello.capabilities.any { it == net.polarsystems.proto.Capability.SERVER_READ || it == net.polarsystems.proto.Capability.SERVER_CREATE },
    )
    val name = granted.name
    val (connId, outbound) = hub.register(granted, now())
    log.info("client connected peer={} client={} kind={} software={} capabilities={}", peer, name, granted.kind.wire, hello.software, granted.capabilities.map { it.wire })
    hub.recordEvent(name.value, Origin.forKind(granted.kind), "client_connected", granted.game, "peer=$peer software=${hello.software} capabilities=${granted.capabilities.joinToString(",") { it.wire }}")
    val welcome = Envelope(env.id, MANAGER, Message.WelcomeMsg(Welcome(granted.capabilities, hub.heartbeatSecs, granted.game)))
    if (runCatching { frame(welcome)?.let { s.send(it) } }.isFailure) {
        hub.unregister(name, connId)
        return
    }

    // 2. the session
    val heartbeatMs = hub.heartbeatSecs * 1000
    val lastRx = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
    var reason = "connection closed"
    try {
        coroutineScope {
            val out = launch {
                for (e in outbound) frame(e)?.let { if (hub.debugEnabled()) hub.debugFrame(granted, "out", e.message, (it as? Frame.Text)?.readText().orEmpty()); if (!sendOrClosed(s, it)) return@launch }
                // The hub closed this session: a newer connection replaced it.
                reason = "replaced by a newer connection"
                runCatching { s.close(CloseReason(1000, "bye")) }
            }
            val pinger = launch {
                while (true) {
                    delay(heartbeatMs)
                    frame(hub.ping(nowMs()))?.let { if (!sendOrClosed(s, it)) return@launch }
                }
            }
            val watchdog = launch {
                while (true) {
                    delay(1_000)
                    if ((System.nanoTime() - lastRx.get()) / 1_000_000 > heartbeatMs * 3) {
                        reason = "keepalive timeout"
                        runCatching { s.close(CloseReason(1000, "bye")) }
                        return@launch
                    }
                }
            }
            var badFrames = 0
            var lastRateError = 0L
            try {
                for (f in s.incoming) {
                    lastRx.set(System.nanoTime())
                    when (f) {
                        is Frame.Text -> {
                            if (!hub.limits.check(name, granted.ratePerSec, granted.rateBurst, 1)) {
                                // At most one rate-limit error per second.
                                if (System.nanoTime() - lastRateError >= 1_000_000_000L) {
                                    lastRateError = System.nanoTime()
                                    hub.reject(name, ErrorCode.RATE_LIMITED, "rate limit exceeded; message dropped")
                                }
                                continue
                            }
                            val raw = f.readText()
                            if (onLinkFrame != null && raw.startsWith("{\"t\":")) {
                                if (onLinkFrame(raw)) { reason = "link ended"; break }
                                continue
                            }
                            try {
                                val e = Envelope.decode(raw)
                                badFrames = 0
                                if (e.message is Message.HelloMsg) {
                                    hub.reject(name, ErrorCode.BAD_REQUEST, "already authenticated")
                                    continue
                                }
                                hub.debugFrame(granted, "in", e.message, raw)
                                hub.handle(granted, e, now())
                            } catch (e: DecodeException) {
                                badFrames++
                                hub.reject(name, e.code, e.message.orEmpty())
                                if (badFrames >= MAX_BAD_FRAMES) {
                                    reason = "too many invalid frames"
                                    break
                                }
                            }
                        }
                        is Frame.Binary -> hub.reject(name, ErrorCode.BAD_REQUEST, "binary frames are not supported")
                        else -> {}
                    }
                }
            } finally {
                out.cancel()
                pinger.cancel()
                watchdog.cancel()
            }
        }
    } finally {
        // Also when a child failed (e.g. a send on a session the watchdog closed): never leave a dead session registered.
        hub.unregister(name, connId)
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { hub.recordEvent(name.value, Origin.forKind(granted.kind), "client_disconnected", granted.game, reason) }
        runCatching { s.close(CloseReason(1000, "bye")) }
        log.info("client disconnected peer={} client={} reason={}", peer, name, reason)
    }
}
