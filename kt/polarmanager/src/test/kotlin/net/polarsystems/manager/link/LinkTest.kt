package net.polarsystems.manager.link

import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.testHub
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.ConsoleCommand
import net.polarsystems.proto.Envelope
import net.polarsystems.proto.ErrorCode
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GamesList
import net.polarsystems.proto.Issuer
import net.polarsystems.proto.Line
import net.polarsystems.proto.LinkFrame
import net.polarsystems.proto.Message
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.Text
import net.polarsystems.proto.decodeLinkFrame
import net.polarsystems.proto.encode
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A bot in the test's hands: a real WebSocket server on a free port that runs [script] for every connection. */
private class FakeBot(script: suspend DefaultWebSocketServerSession.() -> Unit) {
    val server: EmbeddedServer<*, *> = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
        install(WebSockets)
        routing { webSocket("/v1/manager") { script() } }
    }.start(wait = false)
    val url = "ws://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().first().port }}/v1/manager"
    fun stop() = server.stop(0, 0)
}

private suspend fun DefaultWebSocketServerSession.text(): String = (incoming.receive() as Frame.Text).readText()
private suspend fun DefaultWebSocketServerSession.frame(): LinkFrame = decodeLinkFrame(text())
private suspend fun DefaultWebSocketServerSession.send(f: LinkFrame) = send(Frame.Text(f.encode()))

private fun <T> eventually(check: () -> T?): T = runBlocking { withTimeout(5000) { while (true) { check()?.let { return@withTimeout it }; delay(20) } ; @Suppress("UNREACHABLE_CODE") error("") } }

class LinkTest {
    @Test
    fun theDefaultGrantCarriesRanksAndAnOldLinkIsToppedUp() {
        assertTrue(Capability.RANKS in DEFAULT_GRANT && Capability.LINK_CONFIRM in DEFAULT_GRANT && Capability.MODERATE !in DEFAULT_GRANT && Capability.CONSOLE !in DEFAULT_GRANT)
        val old = listOf(Capability.CHAT, Capability.SERVER_READ, Capability.SERVER_CONTROL)
        assertEquals(old + Capability.LINK_CONFIRM + Capability.RANKS, upgradedCaps(old))
        val narrow = listOf(Capability.CHAT) // an owner who narrowed the grant keeps exactly that
        assertEquals(narrow, upgradedCaps(narrow))
    }

    @TempDir lateinit var tmp: Path
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val bots = mutableListOf<FakeBot>()
    private val token = "ab".repeat(32)

    @AfterTest fun stop() { scope.cancel(); bots.forEach { it.stop() } }

    private fun bot(script: suspend DefaultWebSocketServerSession.() -> Unit) = FakeBot(script).also { bots += it }

    private fun link(url: String, id: String = "0123456789abcdef", caps: List<Capability> = listOf(Capability.CHAT, Capability.SERVER_READ)) =
        StoredLink(id, url, "123456789012345678", "Test Guild", "my-server", caps, token)

    // ---- the store ----

    @Test
    fun storeKeepsTheTokenOnlyInAPrivateFile() {
        val store = LinkStore(tmp.resolve("links"))
        val l = link("wss://b/v1/manager")
        store.add(l)
        assertEquals(listOf(l), store.list())
        val file = tmp.resolve("links/${l.linkId}.json")
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(tmp.resolve("links"))))
        assertFalse(l.toString().contains(token))
        Files.writeString(tmp.resolve("links/junk.json"), "not json")
        Files.writeString(tmp.resolve("links/ffffffffffffffff.json"), Files.readString(file)) // name and content disagree
        assertEquals(listOf(l), store.list())
        assertTrue(store.remove(l.linkId))
        assertFalse(store.remove(l.linkId))
        assertFalse(store.remove("../../etc/passwd"))
    }

    // ---- pairing ----

    @Test
    fun pairingShowsTheCodeAsksTheOwnerAndHandsOverAFreshToken() {
        val seen = CompletableDeferred<LinkFrame.PairAccept>()
        val b = bot {
            val begin = frame() as LinkFrame.PairBegin
            assertEquals("my-server", begin.managerName)
            send(LinkFrame.PairCode("ABCDEFGHJKLM", 600))
            send(LinkFrame.PairOffer("123456789012345678", "Test Guild", "55"))
            val accept = frame() as LinkFrame.PairAccept
            seen.complete(accept)
            send(LinkFrame.PairDone("0123456789abcdef"))
        }
        var shown = ""
        var asked: Pair<String, String>? = null
        val http = newHttpClient()
        val l = runBlocking { pair(http, b.url, "my-server", listOf(Capability.CHAT), { shown = it }, { o -> asked = o.guildName to o.guildId; true }) }
        http.close()
        assertEquals("ABCDEFGHJKLM", shown)
        assertEquals("Test Guild" to "123456789012345678", asked)
        assertEquals(runBlocking { seen.await() }.token, l.token, "the token the bot got is the one stored")
        assertEquals(64, l.token.length)
        assertEquals("0123456789abcdef", l.linkId)
        assertEquals(listOf(Capability.CHAT), l.caps)
    }

    @Test
    fun aDeclinedGuildIsRejectedAndNothingIsReturned() {
        val got = CompletableDeferred<LinkFrame>()
        val b = bot {
            frame(); send(LinkFrame.PairCode("ABCDEFGHJKLM", 600)); send(LinkFrame.PairOffer("1", "Strangers", "2")); got.complete(frame())
        }
        val http = newHttpClient()
        val e = assertFailsWith<PairingFailed> { runBlocking { pair(http, b.url, "m", DEFAULT_GRANT, {}, { _ -> false }) } }
        http.close()
        assertTrue("declined" in e.message!!)
        assertEquals(LinkFrame.PairReject, runBlocking { got.await() })
    }

    @Test
    fun aBotErrorOrAnUnreachableBotIsExplained() {
        val b = bot { frame(); send(LinkFrame.PairError("too many pairings are in progress")) }
        val http = newHttpClient()
        assertTrue("too many" in assertFailsWith<PairingFailed> { runBlocking { pair(http, b.url, "m", DEFAULT_GRANT, {}, { _ -> true }) } }.message!!)
        assertTrue("could not reach" in assertFailsWith<PairingFailed> { runBlocking { pair(http, "ws://127.0.0.1:1/v1/manager", "m", DEFAULT_GRANT, {}, { _ -> true }) } }.message!!)
        http.close()
    }

    @Test
    fun theBotAddressMustBeSecureOrLocal() {
        for (bad in listOf("ws://bot.example/v1/manager", "http://127.0.0.1/", "wss://", "nonsense")) assertFailsWith<PairingFailed>(bad) { checkBotUrl(bad) }
        for (good in listOf("wss://bot.polarsystems.net/v1/manager", LOCAL_BOT_URL, "ws://localhost:8788/x")) checkBotUrl(good)
    }

    // ---- the command line ----

    private val config get() = Config.fromToml("[database]\npath = \"${tmp.resolve("m.db")}\"")

    @Test
    fun cliLinkStoresTheLinkAndUnlinkRemovesIt() {
        val b = bot { frame(); send(LinkFrame.PairCode("ABCDEFGHJKLM", 600)); send(LinkFrame.PairOffer("42", "Guild Z", "7")); frame(); send(LinkFrame.PairDone("00112233445566ff")) }
        val out = mutableListOf<String>()
        assertEquals(0, runLinkCommand("link", listOf("server"), config, b.url, false, null, false, null, out::add, out::add, { "42" }))
        assertTrue(out.any { "ABCD-EFGH-JKLM" in it && "/link polarmanager" in it })
        assertEquals(listOf("00112233445566ff"), LinkStore(linksDir(config)).list().map { it.linkId })
        assertEquals(DEFAULT_GRANT, LinkStore(linksDir(config)).list().single().caps, "console is not granted by default")
        assertEquals(0, runLinkCommand("unlink", emptyList(), config, null, false, null, false, null, out::add, out::add))
        assertTrue(LinkStore(linksDir(config)).list().isEmpty())
        assertEquals(1, runLinkCommand("unlink", emptyList(), config, null, false, null, false, null, out::add, out::add))
    }

    @Test
    fun cliRefusesBadGrantsAndMoreThanMaxGuilds() {
        val err = mutableListOf<String>()
        assertEquals(2, runLinkCommand("link", listOf("bot"), config, "wss://x/y", false, listOf(Capability.SERVER_STATUS), false, null, {}, err::add))
        assertEquals(2, runLinkCommand("link", listOf("bot"), config, "wss://x/y", false, null, false, "Bad Name", {}, err::add))
        assertEquals(2, runLinkCommand("link", listOf("nonsense"), config, null, false, null, false, null, {}, err::add))
        val c = Config.fromToml("[database]\npath = \"${tmp.resolve("m.db")}\"\n[pairing]\nmax_guilds = 1")
        LinkStore(linksDir(c)).add(link("wss://b/v1/manager"))
        assertEquals(1, runLinkCommand("link", listOf("bot"), c, "wss://x/y", false, null, false, null, {}, err::add))
        assertTrue(err.any { "max_guilds" in it })
    }

    // ---- the dialer: a linked bot runs the ordinary protocol with exactly its granted capabilities ----

    @Test
    fun aLinkedBotGetsOnlyWhatItWasGranted() {
        val (hub, _) = testHub()
        val replies = CompletableDeferred<Pair<Message, Message>>()
        val b = bot {
            val hello = frame() as LinkFrame.LinkHello
            assertEquals(token, hello.token)
            send(LinkFrame.LinkWelcome("123456789012345678"))
            val welcome = Envelope.decode(text()).message as Message.WelcomeMsg
            assertEquals(listOf(Capability.CHAT, Capability.SERVER_READ), welcome.body.capabilities)
            val from = ClientName("link-0123456789abcdef")
            send(Frame.Text(Envelope(MsgId("1"), from, Message.GamesListMsg(GamesList)).encode()))
            val games = Envelope.decode(text()).message
            send(Frame.Text(Envelope(MsgId("2"), from, Message.ConsoleCommandMsg(ConsoleCommand(GameId("mc1"), Text.of(100, "stop"), Issuer(Line.of(8, "x"))))).encode()))
            replies.complete(games to Envelope.decode(text()).message)
        }
        val store = LinkStore(tmp.resolve("links")).also { it.add(link(b.url)) }
        val http = newHttpClient()
        LinkDialer(store, hub, http, scope, pollMs = 50).start()
        val (games, console) = runBlocking { withTimeout(8000) { replies.await() } }
        assertIs<Message.GamesMsg>(games)
        assertEquals(ErrorCode.FORBIDDEN, (console as Message.Error).body.code, "console was not granted")
        assertTrue(hub.store.auditCount() > 0, "the link coming up is audited")
        http.close()
    }

    @Test
    fun aBotThatForgotTheLinkMakesTheManagerForgetItToo() {
        val (hub, _) = testHub()
        val b = bot { frame(); send(LinkFrame.LinkDenied) }
        val store = LinkStore(tmp.resolve("links")).also { it.add(link(b.url)) }
        val http = newHttpClient()
        LinkDialer(store, hub, http, scope, pollMs = 50).start()
        eventually { if (store.list().isEmpty()) true else null }
        http.close()
    }

    @Test
    fun unlinkingLocallyTellsTheConnectedBot() {
        val (hub, _) = testHub()
        val told = CompletableDeferred<LinkFrame>()
        val b = bot {
            frame(); send(LinkFrame.LinkWelcome("1")); text() // the welcome
            while (true) { val t = text(); if (t.startsWith("{\"t\":")) { told.complete(decodeLinkFrame(t)); break } }
        }
        val store = LinkStore(tmp.resolve("links")).also { it.add(link(b.url)) }
        val http = newHttpClient()
        LinkDialer(store, hub, http, scope, pollMs = 50).start()
        eventually { if (hub.store.auditCount() > 0) true else null } // connected
        store.remove("0123456789abcdef")
        assertEquals(LinkFrame.LinkRevoked, runBlocking { withTimeout(8000) { told.await() } })
        http.close()
    }
}
