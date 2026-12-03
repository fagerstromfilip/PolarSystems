package net.polarsystems.polarbot.link

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.proto.MAX_FRAME_BYTES
import java.util.concurrent.Semaphore

private class KtorLinkSocket(private val s: DefaultWebSocketServerSession) : LinkSocket {
    override suspend fun receive(timeoutMs: Long?): String? {
        suspend fun next(): String? {
            while (true) {
                val f = try { s.incoming.receive() } catch (e: ClosedReceiveChannelException) { return null }
                if (f is Frame.Text) return f.readText()
                if (f is Frame.Close) return null
            }
        }
        return if (timeoutMs == null) next() else withTimeoutOrNull(timeoutMs) { next() }
    }

    override suspend fun send(text: String) { runCatching { s.send(Frame.Text(text)) } }
    override suspend fun close() { runCatching { s.close(CloseReason(CloseReason.Codes.NORMAL, "bye")) } }
}

/** `wss://<bot>/v1/manager` behind the reverse proxy; [listen] is a loopback address. At most 256 connections at once (nginx allows a few per address). */
fun startLinkServer(host: String, port: Int, service: LinkService): EmbeddedServer<*, *> {
    val connections = Semaphore(256)
    return embeddedServer(CIO, host = host, port = port) {
        install(WebSockets) {
            maxFrameSize = MAX_FRAME_BYTES.toLong()
            masking = false
        }
        routing {
            webSocket("/v1/manager") {
                if (!connections.tryAcquire()) return@webSocket close(CloseReason(1013, "try again later"))
                try {
                    service.handle(KtorLinkSocket(this))
                } finally {
                    connections.release()
                }
            }
        }
    }.start(wait = false)
}
