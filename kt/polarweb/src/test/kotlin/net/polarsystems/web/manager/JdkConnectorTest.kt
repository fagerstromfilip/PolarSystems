package net.polarsystems.web.manager

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.runBlocking
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameInfo
import net.polarsystems.proto.GameKind
import net.polarsystems.proto.GameState
import net.polarsystems.proto.Games
import net.polarsystems.proto.MANAGER_NAME
import net.polarsystems.proto.Message
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.Welcome
import net.polarsystems.web.config.ManagerConfig
import kotlin.test.Test
import kotlin.test.assertEquals

/** The JDK WebSocket transport against a real socket, with the real codec on both ends. */
class JdkConnectorTest {
    @Test fun `hello, welcome and a request over a real WebSocket`() {
        val server = embeddedServer(CIO, port = 0) {
            install(WebSockets)
            routing {
                webSocket("/v1/ws") {
                    for (frame in incoming) {
                        val env = Envelope.decode((frame as Frame.Text).readText())
                        val reply = when (val m = env.message) {
                            is Message.HelloMsg -> if (m.body.token.expose() == TEST_TOKEN) Message.WelcomeMsg(Welcome(m.body.capabilities, 30)) else null
                            is Message.GamesListMsg -> Message.GamesMsg(Games(listOf(GameInfo(GameId("mc1"), GameKind.MINECRAFT, GameState.RUNNING))))
                            else -> null
                        } ?: continue
                        send(Frame.Text(Envelope(MsgId("srv-1"), ClientName(MANAGER_NAME), reply).encode()))
                    }
                }
            }
        }.start(wait = false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val client = ManagerClient(ManagerConfig("ws://127.0.0.1:$port/v1/ws", "polarweb", false), TEST_TOKEN.toByteArray())
            try {
                runBlocking {
                    assertEquals(listOf("mc1"), client.games().map { it.id.value })
                    assertEquals(listOf("mc1"), client.games().map { it.id.value })
                }
            } finally {
                client.close()
            }
        } finally {
            server.stop(0, 0)
        }
    }
}
