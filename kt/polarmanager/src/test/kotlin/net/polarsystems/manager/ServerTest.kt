package net.polarsystems.manager

import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.manager.app.polarmanager
import net.polarsystems.manager.hub.Hub
import net.polarsystems.manager.shim.MAX_EVENTS
import net.polarsystems.manager.shim.MAX_QUERY_BYTES
import net.polarsystems.manager.shim.ShimEvent
import net.polarsystems.manager.shim.ShimException
import net.polarsystems.manager.shim.encode
import net.polarsystems.manager.shim.formatCommand
import net.polarsystems.manager.shim.parseEvent
import net.polarsystems.manager.shim.parseEvents
import net.polarsystems.manager.shim.parsePairs
import net.polarsystems.proto.*
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** A test server on an ephemeral port. */
class TestServer(val hub: Hub) : AutoCloseable {
    val server: EmbeddedServer<*, *> = io.ktor.server.engine.embeddedServer(io.ktor.server.cio.CIO, host = "127.0.0.1", port = 0) { polarmanager(hub, 16) }.start(false)
    val port: Int = runBlocking { server.engine.resolvedConnectors().first().port }
    override fun close() = server.stop(100, 1_000)
}

/** A JDK WebSocket client collecting text frames; `null` marks the close. */
class WsClient(port: Int) {
    val frames = Channel<String?>(Channel.UNLIMITED)
    private val buf = StringBuilder()
    val ws: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(
        URI("ws://127.0.0.1:$port/v1/ws"),
        object : WebSocket.Listener {
            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                buf.append(data)
                if (last) { frames.trySend(buf.toString()); buf.setLength(0) }
                webSocket.request(1)
                return null
            }
            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? { frames.trySend(null); return null }
            override fun onError(webSocket: WebSocket, error: Throwable) { frames.trySend(null) }
        },
    ).join()

    fun send(text: String) { ws.sendText(text, true).join() }
    fun send(from: String, id: String, m: Message) = send(Envelope(MsgId(id), ClientName(from), m).encode())

    /** The next protocol message (skipping keepalive pings), or `null` on close/timeout. */
    fun next(): Message? = runBlocking {
        while (true) {
            val t = withTimeoutOrNull(5_000) { frames.receive() } ?: return@runBlocking null
            val env = Envelope.decode(t)
            assertEquals(MANAGER_NAME, env.from.value)
            if (env.message !is Message.PingMsg) return@runBlocking env.message
        }
        @Suppress("UNREACHABLE_CODE") null
    }
}

fun hello(kind: ClientKind, token: String, caps: List<Capability>) = Message.HelloMsg(Hello(kind, Token(token), caps, Line.of(64, "test/1")))

fun login(port: Int, name: String, kind: ClientKind, caps: List<Capability>): WsClient {
    val ws = WsClient(port)
    ws.send(name, "h", hello(kind, tokenFor(name), caps))
    val w = ws.next() as? Message.WelcomeMsg ?: fail("no welcome")
    assertTrue(w.body.capabilities.all { it in caps })
    return ws
}

fun errorCode(m: Message?) = (m as? Message.Error)?.body?.code

/** A minimal HTTP/1.1 GET with the target sent as is: (status, body). */
fun httpGet(port: Int, target: String): Pair<Int, String> = Socket("127.0.0.1", port).use { s ->
    s.getOutputStream().write("GET $target HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray())
    val out = ByteArrayOutputStream()
    s.getInputStream().copyTo(out)
    val text = out.toString(Charsets.UTF_8)
    val status = text.split(Regex("\\s+"))[1].toInt()
    val head = text.substringBefore("\r\n\r\n")
    var body = text.substringAfter("\r\n\r\n", "")
    if (head.lowercase().contains("transfer-encoding: chunked")) body = dechunk(body)
    status to body
}

private fun dechunk(s: String): String {
    val out = StringBuilder()
    var rest = s
    while (true) {
        val size = rest.substringBefore("\r\n").trim().toInt(16)
        if (size == 0) return out.toString()
        rest = rest.substringAfter("\r\n")
        out.append(rest.substring(0, size))
        rest = rest.substring(size + 2)
    }
}

private const val SID = "76561198000000001"

/** Ports of `server_tests.rs` (over real sockets) and the unit tests of `shim.rs`. */
class ServerTest {
    private val servers = mutableListOf<TestServer>()
    private fun server(): TestServer = TestServer(testHub().first).also(servers::add)

    @AfterTest
    fun stop() = servers.forEach { it.close() }

    @Test
    fun authRejectsBadTokensNamesKindsAndNonHello() {
        val s = server()
        var ws = WsClient(s.port)
        ws.send("bot", "h", hello(ClientKind.BOT, tokenFor("pc"), emptyList()))
        assertEquals(ErrorCode.AUTH_FAILED, errorCode(ws.next()))
        assertNull(ws.next(), "closed after a failed login")
        ws = WsClient(s.port)
        ws.send("ghost", "h", hello(ClientKind.BOT, tokenFor("ghost"), emptyList()))
        assertEquals(ErrorCode.AUTH_FAILED, errorCode(ws.next()))
        ws = WsClient(s.port)
        ws.send("bot", "h", hello(ClientKind.ADMIN, tokenFor("bot"), emptyList()))
        assertEquals(ErrorCode.AUTH_FAILED, errorCode(ws.next()))
        ws = WsClient(s.port)
        ws.send("""{"v":1,"id":"h","type":"hello","from":"bot","data":{"kind":"bot","capabilities":[],"software":"x"}}""")
        assertEquals(ErrorCode.BAD_REQUEST, errorCode(ws.next()))
        assertNull(ws.next())
        ws = WsClient(s.port)
        ws.send("bot", "p", Message.PingMsg(Ping(1)))
        assertEquals(ErrorCode.AUTH_FAILED, errorCode(ws.next()))
        assertEquals(0, s.hub.sessionCount)
    }

    @Test
    fun silentClientIsDroppedAfterTheKeepaliveTimeoutAndCanReconnect() {
        val s = TestServer(testHub(heartbeatSecs = 1).first).also(servers::add)
        login(s.port, "pc", ClientKind.POLARCRAFT, listOf(Capability.CHAT)) // then says nothing
        assertEquals(1, s.hub.sessionCount)
        val deadline = System.nanoTime() + 15_000_000_000L
        while (s.hub.sessionCount > 0 && System.nanoTime() < deadline) Thread.sleep(100)
        assertEquals(0, s.hub.sessionCount, "the silent session is unregistered after three heartbeats")
        val again = login(s.port, "pc", ClientKind.POLARCRAFT, listOf(Capability.CHAT))
        assertEquals(1, s.hub.sessionCount)
        again.ws.abort()
    }

    @Test
    fun capabilitiesAreTheRequestedSubset() {
        val s = server()
        val pc = login(s.port, "pc", ClientKind.POLARCRAFT, listOf(Capability.CHAT))
        pc.send("pc", "1", Message.LinkRequestMsg(LinkRequest(GameId("mc1"), Identity(minecraft = MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Notch"))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(pc.next()))
        pc.send("pc", "2", hello(ClientKind.POLARCRAFT, tokenFor("pc"), emptyList()))
        assertEquals(ErrorCode.BAD_REQUEST, errorCode(pc.next()))
        pc.send("""{"v":2,"id":"3","type":"ping","from":"pc","data":{"ts":1}}""")
        assertEquals(ErrorCode.UNSUPPORTED_VERSION, errorCode(pc.next()))
        pc.send("""{"v":1,"id":"4","type":"teleport","from":"pc","data":{}}""")
        assertEquals(ErrorCode.UNKNOWN_TYPE, errorCode(pc.next()))
    }

    @Test
    fun chatRoutesBetweenTwoWebsocketClients() {
        val s = server()
        val bot = login(s.port, "bot", ClientKind.BOT, listOf(Capability.CHAT))
        val pc = login(s.port, "pc", ClientKind.POLARCRAFT, listOf(Capability.CHAT))
        pc.send("pc", "1", Message.ChatMsg(Chat(Origin.MINECRAFT, null, Identity(minecraft = MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Notch"), Text.of(2000, "hello discord"))))
        assertEquals("hello discord", (bot.next() as Message.ChatMsg).body.text.value)
        bot.send("bot", "2", Message.ChatMsg(Chat(Origin.DISCORD, GameId("mc1"), Identity(discord = DiscordId("80351110224678912")), Line.of(64, "polar"), Text.of(2000, "hello minecraft"))))
        assertEquals("hello minecraft", (pc.next() as Message.ChatMsg).body.text.value)
    }

    @Test
    fun websocketRateLimit() {
        val s = server()
        var ws = login(s.port, "slow", ClientKind.ADMIN, emptyList())
        for (i in 0 until 5) ws.send("slow", "p$i", Message.PingMsg(Ping(i.toLong())))
        var pongs = 0
        var limited = 0
        repeat(3) {
            when (val m = ws.next()) {
                is Message.PongMsg -> pongs++
                is Message.Error -> if (m.body.code == ErrorCode.RATE_LIMITED) limited++ else fail("$m")
                else -> fail("$m")
            }
        }
        assertEquals(2 to 1, pongs to limited, "one error per second at most")
        ws.ws.abort()
        ws = login(s.port, "slow", ClientKind.ADMIN, emptyList())
        ws.send("slow", "q", Message.PingMsg(Ping(9)))
        assertEquals(ErrorCode.RATE_LIMITED, errorCode(ws.next()))
    }

    @Test
    fun shimAuthAndErrors() {
        val s = server()
        val tok = tokenFor("sw")
        assertEquals(401, httpGet(s.port, "/stormworks/v1/verified").first)
        assertEquals(401, httpGet(s.port, "/stormworks/v1/verified?token=${tokenFor("bot")}").first, "the bot's token is not a PolarScript token")
        assertEquals(200 to "", httpGet(s.port, "/stormworks/v1/verified?token=$tok"))
        assertEquals(404, httpGet(s.port, "/stormworks/v1/teleport?token=$tok").first)
        assertEquals(400, httpGet(s.port, "/stormworks/v1/verified?token=$tok&x=1").first)
        val events = encode("t=chat&steam_id=1&name=x&text=y")
        assertEquals(400, httpGet(s.port, "/stormworks/v1/poll?token=$tok&events=$events").first)
        // Over the limit: refused. Ktor CIO caps the request line itself and answers 400 before the shim's 414 (R5-10).
        val long = "a".repeat(MAX_QUERY_BYTES)
        assertTrue(httpGet(s.port, "/stormworks/v1/poll?token=$tok&events=$long").first in setOf(400, 414))
        // Just under it the shim itself answers (here: the record is one over-long key).
        val near = "a".repeat(MAX_QUERY_BYTES - 200)
        val (st, body) = httpGet(s.port, "/stormworks/v1/poll?token=$tok&events=$near")
        assertEquals(400, st)
        assertTrue("malformed request" in body, body)
    }

    @Test
    fun shimPollRelaysEventsAndReturnsCommands() {
        val s = server()
        val tok = tokenFor("sw")
        val bot = login(s.port, "bot", ClientKind.BOT, listOf(Capability.CHAT, Capability.LINK_CONFIRM, Capability.MODERATE))
        val batch = "t=chat&steam_id=$SID&name=Sam&text=${encode("hello from stormworks")}\nt=link&steam_id=$SID&name=Sam"
        val (status, body) = httpGet(s.port, "/stormworks/v1/poll?token=$tok&events=${encode(batch)}")
        assertEquals(200, status)
        val lines = body.lines()
        assertEquals("v=1", lines[0])
        assertTrue(lines[1].startsWith("t=link_code&ref=sw"), lines[1])
        val code = lines[1].split('&').firstNotNullOf { it.removePrefix("code=").takeIf { r -> r != it } }
        val chat = (bot.next() as Message.ChatMsg).body
        assertEquals(Origin.STORMWORKS, chat.origin)
        assertEquals("hello from stormworks", chat.text.value)
        bot.send("bot", "lc", Message.LinkConfirmMsg(LinkConfirm(LinkCodeStr(code), DiscordId("80351110224678912"), Line.of(64, "polar"))))
        assertTrue((bot.next() as Message.LinkResultMsg).body.ok)
        assertEquals("$SID\n", httpGet(s.port, "/stormworks/v1/verified?token=$tok").second)
        bot.send(
            "bot", "b",
            Message.ModerationMsg(Moderation(ModAction.TEMPBAN, Identity(discord = DiscordId("80351110224678912")), Text.of(512, "spam"), 600uL, Issuer(Line.of(64, "Mod")), Origin.DISCORD)),
        )
        assertTrue((bot.next() as Message.ModerationResultMsg).body.ok)
        val poll = httpGet(s.port, "/stormworks/v1/poll?token=$tok").second.lines()
        assertEquals("v=1", poll[0])
        assertTrue(poll[1].startsWith("t=link_result&ok=1&steam_id=$SID"), poll.joinToString("\n"))
        assertTrue(poll[2].startsWith("t=tempban&steam_id=$SID&reason=spam&by=Mod&case="), poll.joinToString("\n"))
        assertTrue(poll[2].endsWith("&duration=600"))
        assertEquals(200 to "ok\n", httpGet(s.port, "/stormworks/v1/warn?token=$tok&steam_id=$SID&reason=${encode("no griefing")}"))
        val warn = (bot.next() as Message.ModerationMsg).body
        assertEquals(ModAction.WARN, warn.action)
        assertEquals(Origin.STORMWORKS, warn.origin)
        assertTrue(warn.target.discord != null, "fanned out with the linked Discord id")
    }

    @Test
    fun shimRateLimitAndLoopbackHeartbeat() {
        val s = server()
        val tok = tokenFor("sw")
        val batch = List(8) { "t=join&steam_id=$SID&name=Sam" }.joinToString("\n")
        assertEquals(200, httpGet(s.port, "/stormworks/v1/poll?token=$tok&events=${encode(batch)}").first)
        assertTrue(s.hub.games.lastHeartbeat(GameId("stormworks")) != null, "a poll is a heartbeat")
        assertEquals(200, httpGet(s.port, "/stormworks/v1/poll?token=$tok").first)
        assertEquals(429, httpGet(s.port, "/stormworks/v1/poll?token=$tok").first)
    }

    @Test
    fun shimSaveRequestRoundTrip() {
        val s = server()
        val tok = tokenFor("sw")
        val (status, body) = httpGet(s.port, "/stormworks/v1/save?token=$tok")
        assertEquals(200, status)
        val r = body.trim().removePrefix("ref=")
        fun statusOf(r: String) = httpGet(s.port, "/stormworks/v1/save_status?token=$tok&ref=$r").second
        assertEquals("pending\n", statusOf(r))
        assertEquals(listOf("v=1", "t=save&ref=$r"), httpGet(s.port, "/stormworks/v1/poll?token=$tok").second.lines().filter { it.isNotEmpty() })
        assertEquals("v=1\n", httpGet(s.port, "/stormworks/v1/poll?token=$tok").second)
        assertEquals(200, httpGet(s.port, "/stormworks/v1/poll?token=$tok&events=${encode("t=saved&ref=$r&ok=1")}").first)
        assertEquals("ok\n", statusOf(r))
        assertEquals("unknown\n", statusOf("m999999"))
        assertEquals(401, httpGet(s.port, "/stormworks/v1/save?token=wrong-token-0123456789abcdefghij").first)
    }

    @Test
    fun healthz() = assertEquals(200 to "ok\n", httpGet(server().port, "/healthz"))

    // shim.rs unit tests

    private val sw = GameId("stormworks")

    @Test
    fun parsesEveryEventType() {
        val batch = "t=chat&steam_id=$SID&name=Sam&text=hello%20world%26more\nt=join&steam_id=$SID&name=Sam\r\nt=leave&steam_id=$SID&name=Sam\n\n" +
            "t=warn&steam_id=$SID&reason=griefing&by=Admin\nt=kick&steam_id=$SID\nt=ban&steam_id=$SID&reason=x&duration=3600\nt=ban&steam_id=$SID&reason=x\n" +
            "t=link&steam_id=$SID&name=Sam\nt=unlink&steam_id=$SID\nt=status&players=3&max_players=16\nt=console_output&ref=m5&output=done\n" +
            "t=mute&steam_id=$SID&reason=spam&duration=600"
        val msgs = parseEvents(batch, sw).map { (it as ShimEvent.Msg).message }
        assertEquals(
            listOf("chat", "player_join", "player_leave", "moderation", "moderation", "moderation", "moderation", "link_request", "unlink", "server_status", "console_output", "moderation"),
            msgs.map { it.typeName },
        )
        val mute = (msgs[11] as Message.ModerationMsg).body
        assertEquals(ModAction.MUTE to 600uL, mute.action to mute.durationSecs)
        val c = (msgs[0] as Message.ChatMsg).body
        assertEquals("hello world&more", c.text.value)
        assertEquals(Origin.STORMWORKS, c.origin)
        assertEquals(
            listOf(ModAction.WARN to null, ModAction.KICK to null, ModAction.TEMPBAN to 3600uL, ModAction.BAN to null),
            msgs.subList(3, 7).map { (it as Message.ModerationMsg).body.let { m -> m.action to m.durationSecs } },
        )
    }

    @Test
    fun parsesSaveAnswers() {
        assertEquals(ShimEvent.Saved(MsgId("s3"), true), parseEvent("t=saved&ref=s3&ok=1", sw))
        for (bad in listOf("t=saved&ref=s3", "t=saved&ref=s3&ok=yes", "t=saved&ok=1", "t=saved&ref=a%20b&ok=1", "t=saved&ref=s3&ok=1&x=2")) {
            assertFailsWith<ShimException>(bad) { parseEvent(bad, sw) }
        }
    }

    @Test
    fun rejectsMalformedEvents() {
        for (bad in listOf(
            "t=teleport&steam_id=1", "steam_id=76561198000000001", "t=chat&steam_id=$SID&name=Sam", "t=chat&steam_id=$SID&name=Sam&text=hi&extra=1",
            "t=chat&steam_id=$SID&name=Sam&text=hi&text=again", "t=chat&steam_id=123&name=Sam&text=hi", "t=chat&steam_id=$SID&name=&text=hi",
            "t=chat&steam_id=$SID&name=Sam&text=%20", "t=chat&steam_id=$SID&name=Sam&text=a%00b", "t=chat&steam_id=$SID&name=Sam&text=${"a".repeat(2001)}",
            "t=ban&steam_id=$SID&duration=soon", "t=ban&steam_id=$SID&duration=0", "t=status&players=-1",
        )) {
            assertFailsWith<ShimException>(bad) { parseEvents(bad, sw) }
        }
        assertFailsWith<ShimException> { parseEvents(List(MAX_EVENTS + 1) { "t=kick&steam_id=$SID" }.joinToString("\n"), sw) }
        assertEquals(MAX_EVENTS, parseEvents(List(MAX_EVENTS) { "t=kick&steam_id=$SID" }.joinToString("\n"), sw).size)
        assertFailsWith<ShimException> { parsePairs("a=1&a=2") }
        assertFailsWith<ShimException> { parsePairs("${"k".repeat(33)}=1") }
    }

    @Test
    fun encodingMatchesPolarscript() {
        assertEquals("a%20b%26c%3Dd%2F%C3%A9~._-", encode("a b&c=d/é~._-"))
        val v = "line1\nline2 + 100%"
        assertEquals(v, parsePairs("x=${encode(v)}")["x"])
    }

    @Test
    fun formatsCommands() {
        fun env(m: Message) = Envelope(MsgId("m1"), ClientName("polarmanager"), m)
        val sid = SteamId(SID)
        assertEquals(
            "t=tempban&steam_id=$SID&reason=spam%20%26%20scam&by=Mod&case=4&duration=60",
            formatCommand(env(Message.ModerationMsg(Moderation(ModAction.TEMPBAN, Identity(steam = sid), Text.of(512, "spam & scam"), 60uL, Issuer(Line.of(64, "Mod")), Origin.DISCORD, null, 4)))),
        )
        assertNull(formatCommand(env(Message.ModerationMsg(Moderation(ModAction.BAN, Identity(discord = DiscordId("5")), Text.of(512, "x"), null, Issuer(Line.of(64, "Mod")), Origin.DISCORD)))))
        assertEquals("t=link_code&ref=sw1-0&steam_id=$SID&code=0123456789&expires=300", formatCommand(env(Message.LinkCodeMsg(LinkCode(MsgId("sw1-0"), Identity(steam = sid), LinkCodeStr("0123456789"), 300)))))
        assertEquals("t=ranks&steam_id=$SID&ranks=admin,a%2Cb", formatCommand(env(Message.RanksUpdateMsg(RanksUpdate(Identity(steam = sid), listOf(Line.of(64, "admin"), Line.of(64, "a,b")))))))
        assertEquals("t=error&code=rate_limited&message=slow%20down", formatCommand(env(Message.Error(ErrorMsg(ErrorCode.RATE_LIMITED, Text.of(256, "slow down"))))))
        assertNull(formatCommand(env(Message.PingMsg(Ping(1)))))
    }
}
