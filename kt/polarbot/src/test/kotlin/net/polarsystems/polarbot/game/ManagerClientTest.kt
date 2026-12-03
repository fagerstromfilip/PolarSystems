package net.polarsystems.polarbot.game

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.ErrorCode
import net.polarsystems.proto.ErrorMsg
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameState
import net.polarsystems.proto.Message
import net.polarsystems.proto.Ping
import net.polarsystems.proto.ServerControl
import net.polarsystems.proto.ServerStatus
import net.polarsystems.proto.Text
import net.polarsystems.proto.Welcome
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A manager in the test's hands: the frames the client sent, and a way to push frames to it. */
private class FakeConnector : ManagerConnector {
    val frames = CopyOnWriteArrayList<Envelope>()
    @Volatile var push: (String) -> Unit = {}

    override suspend fun connect(url: String, onText: (String) -> Unit, onClose: () -> Unit): ManagerSocket {
        push = onText
        return object : ManagerSocket {
            override suspend fun send(text: String) { frames += Envelope.decode(text) }
            override fun close() {}
        }
    }

    fun fromManager(message: Message, id: String = "m1") = push(Envelope(net.polarsystems.proto.MsgId(id), ClientName("polarmanager"), message).encode())
}

class ManagerClientTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val connector = FakeConnector()
    private val events = CopyOnWriteArrayList<Message>()
    private val up = CompletableDeferred<Unit>()
    private val client = ManagerClient("ws://127.0.0.1:1/v1/ws", "polarbot", "t".repeat(40), { events += it }, { up.complete(Unit) }, {}, connector)

    @AfterTest fun stop() = scope.cancel()

    private fun connect() = runBlocking {
        client.start(scope)
        withTimeout(3000) { while (connector.frames.isEmpty()) delay(10) }
        connector.fromManager(Message.WelcomeMsg(Welcome(listOf(Capability.CHAT), 30)))
        withTimeout(3000) { up.await() }
    }

    @Test
    fun helloIsTheBotWithItsCapabilitiesAndNoLeakedToken() {
        connect()
        val hello = (connector.frames.first().message as Message.HelloMsg).body
        assertEquals("bot", hello.kind.wire)
        assertTrue(Capability.CONSOLE in hello.capabilities && Capability.SERVER_CONTROL in hello.capabilities && Capability.SERVER_READ in hello.capabilities)
        assertTrue(Capability.RANKS in hello.capabilities && Capability.SERVER_CREATE in hello.capabilities)
        assertEquals("Token(<redacted>)", hello.token.toString())
    }

    @Test
    fun requestsAreMatchedByRefIdAndErrorsBecomeUnavailable() {
        connect()
        val answer = CompletableDeferred<Message>()
        scope.launch { answer.complete(client.request(Message.ServerControlMsg(ServerControl(GameId("mc1"), ControlAction.STATUS)))) }
        val sent = runBlocking { withTimeout(3000) { while (connector.frames.size < 2) delay(10); connector.frames.last() } }
        connector.fromManager(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, null, null, sent.id, null)), "m2")
        assertIs<Message.ServerStatusMsg>(runBlocking { withTimeout(3000) { answer.await() } })

        val failed = CompletableDeferred<Throwable>()
        scope.launch { runCatching { client.request(Message.ServerControlMsg(ServerControl(GameId("mc1"), ControlAction.STOP))) }.onFailure { failed.complete(it) } }
        val sent2 = runBlocking { withTimeout(3000) { while (connector.frames.size < 3) delay(10); connector.frames.last() } }
        connector.fromManager(Message.Error(ErrorMsg(ErrorCode.FORBIDDEN, Text.of(256, "nope"), sent2.id)), "m3")
        val e = runBlocking { withTimeout(3000) { failed.await() } }
        assertIs<ManagerUnavailable>(e)
        assertEquals("nope", e.message)
    }

    @Test
    fun unaskedMessagesGoToTheEventHandlerAndPingsGetPongs() {
        connect()
        connector.fromManager(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.STOPPED, null, null, null, null)))
        runBlocking { withTimeout(3000) { while (events.isEmpty()) delay(10) } }
        assertIs<Message.ServerStatusMsg>(events.single())
        connector.fromManager(Message.PingMsg(Ping(42)))
        val pong = runBlocking { withTimeout(3000) { while (connector.frames.none { it.message is Message.PongMsg }) delay(10); connector.frames.first { it.message is Message.PongMsg } } }
        assertEquals(Ping(42), (pong.message as Message.PongMsg).body)
    }

    @Test
    fun requestWithoutConnectionFailsAtOnce() {
        assertFailsWith<ManagerUnavailable> { runBlocking { client.request(Message.PingMsg(Ping(1))) } }
        assertEquals(false, client.send(Message.PingMsg(Ping(1))))
    }

    @Test
    fun framesReplayedInsideConnectAreNotDropped() {
        val welcome = Envelope(net.polarsystems.proto.MsgId("m1"), ClientName("polarmanager"), Message.WelcomeMsg(Welcome(listOf(Capability.CHAT), 30))).encode()
        val replaying = object : ManagerConnector {
            override suspend fun connect(url: String, onText: (String) -> Unit, onClose: () -> Unit): ManagerSocket {
                onText(welcome)
                return object : ManagerSocket { override suspend fun send(text: String) {}; override fun close() {} }
            }
        }
        val upNow = CompletableDeferred<Unit>()
        ManagerClient("ws://127.0.0.1:1/v1/ws", "polarbot", "t".repeat(40), {}, { upNow.complete(Unit) }, {}, replaying, once = true).start(scope)
        runBlocking { withTimeout(3000) { upNow.await() } }
    }

    @Test
    fun onlyAHelloAnsweredWithAnErrorIsRetriedWithoutTheNewCapabilities() {
        val hellos = CopyOnWriteArrayList<net.polarsystems.proto.Hello>()
        val refusal = Envelope(net.polarsystems.proto.MsgId("m1"), ClientName("polarmanager"), Message.Error(ErrorMsg(ErrorCode.BAD_REQUEST, Text.of(256, "unknown variant"), null))).encode()
        val refusing = object : ManagerConnector {
            override suspend fun connect(url: String, onText: (String) -> Unit, onClose: () -> Unit): ManagerSocket {
                return object : ManagerSocket {
                    override suspend fun send(text: String) { hellos += (Envelope.decode(text).message as Message.HelloMsg).body; if (hellos.size >= 2) onText(refusal); onClose() }
                    override fun close() {}
                }
            }
        }
        ManagerClient("ws://127.0.0.1:1/v1/ws", "polarbot", "t".repeat(40), {}, {}, {}, refusing).start(scope)
        runBlocking { withTimeout(8000) { while (hellos.size < 3) delay(10) } }
        assertTrue(Capability.SERVER_CREATE in hellos[1].capabilities, "a plain close keeps server_create")
        assertTrue(Capability.SERVER_CREATE !in hellos[2].capabilities && Capability.RANKS in hellos[2].capabilities)
    }
}
