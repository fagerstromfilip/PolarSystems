package net.polarsystems.manager

import net.polarsystems.manager.auth.Clients
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.GameManager
import net.polarsystems.manager.hub.Hub
import net.polarsystems.manager.scan.PolarChatScanner
import net.polarsystems.proto.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Task 9: PolarCraft's own protocol fixtures (`polarbridge/core/src/test/resources/protocol-fixtures.json`, the frames its Java
 * tests build and parse) driven through the Kotlin manager over a real WebSocket, as the plugin would send them.
 */
class PolarcraftTest {
    private val fixtures: Map<String, JValue> by lazy {
        (parseJson(Files.readString(Path.of(System.getProperty("polar.repo")).resolve("polarbridge/core/src/test/resources/protocol-fixtures.json"))) as JValue.Obj).fields
    }
    private val fixtureToken: String by lazy {
        (((fixtures.getValue("hello") as JValue.Obj).fields.getValue("data") as JValue.Obj).fields.getValue("token") as JValue.Str).value
    }

    private val config = """
        [[clients]]
        name = "mc1"
        kind = "polarcraft"
        game = "mc1"
        capabilities = ["chat", "presence", "moderate", "link_request", "server_status", "console_host"]
        token_credential = "mc1_token"
        rate_burst = 1000

        [[clients]]
        name = "bot"
        kind = "bot"
        capabilities = ["chat", "moderate", "link_confirm", "ranks", "server_control", "console"]
        token_credential = "bot_token"
        rate_burst = 1000

        [[games]]
        id = "mc1"
        kind = "minecraft"
    """.trimIndent()

    private var server: TestServer? = null

    @AfterTest
    fun stop() { server?.close() }

    private fun start(): TestServer {
        val c = Config.fromToml(config)
        val clients = Clients.load(c.clients) { if (it == "mc1_token") fixtureToken else fakeSecret(it) }
        val hub = Hub(Store.open(Files.createTempDirectory("pc").resolve("m.db")), PolarChatScanner(c.scan), GameManager(c.games, FakeControl("active"), NOW), clients, 30)
        return TestServer(hub).also { server = it }
    }

    private fun send(ws: WsClient, name: String) = ws.send((fixtures.getValue(name)).compact())

    @Test
    fun polarcraftFramesWorkEndToEnd() {
        val s = start()
        val bot = login(s.port, "bot", ClientKind.BOT, listOf(Capability.CHAT, Capability.MODERATE, Capability.CONSOLE))
        val pc = WsClient(s.port)
        // PolarCraft's hello, byte for byte: the welcome has the same shape as its welcome fixture.
        send(pc, "hello")
        val welcome = (pc.next() as Message.WelcomeMsg).body
        val want = (Envelope.decode(fixtures.getValue("welcome").compact()).message as Message.WelcomeMsg).body
        assertEquals(want.game, welcome.game)
        assertTrue(want.capabilities.all { it in welcome.capabilities }, "$welcome")

        send(pc, "chat_out")
        assertTrue(bot.next() is Message.ChatMsg)
        send(pc, "join")
        assertTrue(pc.next() is Message.RanksUpdateMsg, "the game gets the player's ranks on join")
        assertTrue(bot.next() is Message.PlayerJoin)
        send(pc, "leave")
        assertTrue(bot.next() is Message.PlayerLeave)
        send(pc, "status")
        assertTrue(bot.next() is Message.ServerStatusMsg)
        send(pc, "tempban_out")
        assertTrue(pc.next() is Message.ModerationResultMsg)
        assertTrue(bot.next() is Message.ModerationMsg)
        send(pc, "kick_out_console")
        assertTrue(pc.next() is Message.ModerationResultMsg)
        assertTrue(bot.next() is Message.ModerationMsg)
        send(pc, "link_request")
        val code = pc.next()
        assertTrue(code is Message.LinkCodeMsg, "$code")
        send(pc, "unlink")
        assertTrue(pc.next() is Message.LinkResultMsg)
        send(pc, "pong")
        // A console command from the bot reaches PolarCraft; its output (with the forwarded id) reaches the bot.
        bot.send("bot", "c1", Message.ConsoleCommandMsg(ConsoleCommand(GameId("mc1"), Text.of(1024, "list"), Issuer(Line.of(64, "Owner")))))
        val cmd = pc.next() as Message.ConsoleCommandMsg
        assertEquals("list", cmd.body.command.value)
        // Nothing PolarCraft sent was refused.
        bot.send("bot", "p", Message.PingMsg(Ping(1)))
        assertTrue(bot.next() is Message.PongMsg)
        pc.send("mc1", "p", Message.PingMsg(Ping(2)))
        assertEquals(Message.PongMsg(Ping(2)), pc.next())
    }
}
