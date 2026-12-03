package net.polarsystems.manager

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import net.polarsystems.manager.auth.ClientInfo
import net.polarsystems.manager.auth.Clients
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Account
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.GameManager
import net.polarsystems.manager.hub.Hub
import net.polarsystems.manager.hub.MANAGER
import net.polarsystems.manager.hub.SaveStatus
import net.polarsystems.manager.scan.PolarChatScanner
import net.polarsystems.proto.*
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

const val TEST_CONFIG = """
[[clients]]
name = "bot"
kind = "bot"
capabilities = ["chat", "moderate", "link_confirm", "ranks", "server_control", "console", "server_read"]
token_credential = "bot_token"

[[clients]]
name = "pc"
kind = "polarcraft"
game = "mc1"
capabilities = ["chat", "presence", "moderate", "link_request", "server_status", "console_host"]
token_credential = "pc_token"

[[clients]]
name = "sw"
kind = "polarscript"
game = "stormworks"
capabilities = ["chat", "presence", "moderate", "link_request", "server_status", "console_host"]
token_credential = "sw_token"
rate_per_sec = 1
rate_burst = 10

[[clients]]
name = "slow"
kind = "admin"
capabilities = ["chat"]
token_credential = "slow_token"
rate_per_sec = 1
rate_burst = 2

[[games]]
id = "mc1"
kind = "minecraft"

[[games]]
id = "stormworks"
kind = "stormworks"
admin_ranks = ["admin"]
"""

/** A hub on a fresh database with fake systemd ([FakeControl] starts `inactive`). */
fun testHub(config: String = TEST_CONFIG, heartbeatSecs: Long = 30, creator: net.polarsystems.manager.games.GameCreator? = null, logRequests: Boolean = false, debug: Boolean = false): Pair<Hub, FakeControl> {
    val c = Config.fromToml(config)
    val fake = FakeControl("inactive")
    val dir = Files.createTempDirectory("hub")
    val hub = Hub(Store.open(dir.resolve("m.db")), PolarChatScanner(c.scan), GameManager(c.games, fake, NOW), Clients.load(c.clients, ::fakeSecret), heartbeatSecs, creator = creator, logRequests = logRequests, debugConfig = debug)
    return hub to fake
}

/** Ports of `hub/tests.rs`. */
class HubTest {
    private fun info(hub: Hub, name: String): ClientInfo = hub.clients.get(ClientName(name))!!
    private fun connect(hub: Hub, name: String): Pair<ClientInfo, Channel<Envelope>> = info(hub, name).let { it to hub.register(it, NOW).second }

    private fun drain(ch: Channel<Envelope>): List<Message> = buildList {
        while (true) {
            val env = ch.tryReceive().getOrNull() ?: break
            assertEquals(MANAGER, env.from)
            add(env.message)
        }
    }

    private fun env(from: ClientInfo, id: String, m: Message) = Envelope(MsgId(id), from.name, m)
    private val uuid = MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")
    private val did = DiscordId("80351110224678912")
    private fun game(id: String) = GameId(id)
    private fun line(s: String) = Line.of(64, s)
    private fun chat(origin: Origin, game: GameId?, author: Identity, text: String) =
        Message.ChatMsg(Chat(origin, game, author, line("Someone"), Text.of(MAX_CHAT_CHARS, text)))

    private fun errorCode(ms: List<Message>) = ms.filterIsInstance<Message.Error>().firstOrNull()?.body?.code
    private fun mod(action: ModAction, target: Identity, origin: Origin, game: GameId? = null, case: Long? = null, issuer: Identity? = null) =
        Message.ModerationMsg(Moderation(action, target, Text.of(512, "r"), null, Issuer(line("Mod"), issuer), origin, game, case))

    private fun Hub.h(c: ClientInfo, e: Envelope, now: Long = NOW) = runBlocking { handle(c, e, now) }

    @Test
    fun chatIsRoutedBetweenGameAndBot() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        val swQ = hub.queueSession(info(hub, "sw"), NOW)
        hub.h(pc, env(pc, "1", chat(Origin.MINECRAFT, null, Identity(minecraft = uuid), "hello from minecraft")))
        val got = drain(botRx)
        assertTrue(got.size == 1 && (got[0] as Message.ChatMsg).body.let { it.text.value == "hello from minecraft" && it.game == game("mc1") }, "$got")
        assertTrue(drain(pcRx).isEmpty(), "no echo to the sender")
        assertEquals(0, swQ.size, "game chat goes to Discord only")
        hub.h(bot, env(bot, "2", chat(Origin.DISCORD, game("mc1"), Identity(discord = did), "hi minecraft")))
        assertIs<Message.ChatMsg>(drain(pcRx).single())
        assertEquals(0, swQ.size)
        hub.h(bot, env(bot, "3", chat(Origin.DISCORD, null, Identity(discord = did), "hi everyone")))
        assertEquals(1, drain(pcRx).size)
        assertEquals(1, swQ.size)
    }

    @Test
    fun botListsGames() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        hub.h(bot, env(bot, "1", Message.GamesListMsg(GamesList)))
        assertEquals(listOf("mc1", "stormworks"), (drain(botRx).single() as Message.GamesMsg).body.games.map { it.id.value })
    }

    @Test
    fun originGameAndCapabilityChecks() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        hub.h(pc, env(pc, "1", chat(Origin.DISCORD, null, Identity(minecraft = uuid), "x")))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(pcRx)))
        hub.h(pc, env(pc, "2", chat(Origin.MINECRAFT, game("stormworks"), Identity(minecraft = uuid), "x")))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(pcRx)))
        hub.h(pc, env(pc, "3", Message.ServerControlMsg(ServerControl(game("mc1"), ControlAction.RESTART))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(pcRx)))
        hub.h(bot, env(bot, "4", Message.PlayerJoin(Presence(game("mc1"), Identity(minecraft = uuid), line("x")))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(botRx)))
        hub.h(bot, Envelope(MsgId("5"), pc.name, Message.PingMsg(Ping(1))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(botRx)))
        val limited = pc.copy(capabilities = listOf(Capability.CHAT))
        hub.h(limited, env(limited, "6", Message.LinkRequestMsg(LinkRequest(game("mc1"), Identity(minecraft = uuid), line("x")))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(pcRx)))
        hub.h(pc, env(pc, "7", Message.PingMsg(Ping(9))))
        assertEquals(listOf<Message>(Message.PongMsg(Ping(9))), drain(pcRx))
    }

    /** Runs the link flow for [uuid] ↔ [did]. */
    private fun link(hub: Hub, bot: ClientInfo, pc: ClientInfo, botRx: Channel<Envelope>, pcRx: Channel<Envelope>) {
        hub.h(pc, env(pc, "lr", Message.LinkRequestMsg(LinkRequest(game("mc1"), Identity(minecraft = uuid), line("Notch")))))
        val code = (drain(pcRx).single() as Message.LinkCodeMsg).body
        assertEquals("lr", code.refId.value)
        assertEquals(300, code.expiresInSecs)
        assertEquals(10, code.code.value.length)
        // wrong guesses from many other users must not refuse a correct code
        for (i in 0 until 40) {
            hub.h(bot, env(bot, "x$i", Message.LinkConfirmMsg(LinkConfirm(LinkCodeStr("0000000000"), DiscordId("9${1000 + i}"), line("x")))), NOW + 29)
            assertTrue(!(drain(botRx).single() as Message.LinkResultMsg).body.ok)
        }
        hub.h(bot, env(bot, "lc", Message.LinkConfirmMsg(LinkConfirm(code.code, did, line("polar")))), NOW + 30)
        val r = (drain(botRx).single() as Message.LinkResultMsg).body
        assertTrue(r.ok)
        assertEquals("lc", r.refId?.value)
        assertEquals(did, r.identity!!.discord)
        assertEquals(uuid, r.identity!!.minecraft)
        val g = (drain(pcRx).single() as Message.LinkResultMsg).body
        assertTrue(g.ok && g.refId == null)
    }

    @Test
    fun linkCodeFlowThroughTheHub() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        link(hub, bot, pc, botRx, pcRx)
        val alt = MinecraftUuid("169a79f4-44e9-4726-a5be-fca90e38aaf5")
        hub.h(pc, env(pc, "lr2", Message.LinkRequestMsg(LinkRequest(game("mc1"), Identity(minecraft = alt), line("Alt")))))
        val real = (drain(pcRx)[0] as Message.LinkCodeMsg).body
        val other = DiscordId("12345")
        fun confirm(code: String) = Message.LinkConfirmMsg(LinkConfirm(LinkCodeStr(code), other, line("x")))
        val wrong = if (real.code.value == "0000000000") "0000000001" else "0000000000"
        for (i in 0 until 5) {
            hub.h(bot, env(bot, "w$i", confirm(wrong)))
            assertTrue(!(drain(botRx).single() as Message.LinkResultMsg).body.ok)
        }
        hub.h(bot, env(bot, "w5", confirm(real.code.value)))
        val t = (drain(botRx).single() as Message.LinkResultMsg).body
        assertTrue(!t.ok && "too many" in t.message!!.value, "$t")
        hub.h(bot, env(bot, "w6", confirm(real.code.value)), NOW + 120)
        assertTrue(!(drain(botRx).single() as Message.LinkResultMsg).body.ok, "throttle lasts the window")
        hub.sweep(NOW + 700)
        hub.h(pc, env(pc, "lr3", Message.LinkRequestMsg(LinkRequest(game("mc1"), Identity(minecraft = alt), line("Alt")))), NOW + 700)
        val fresh = (drain(pcRx)[0] as Message.LinkCodeMsg).body
        hub.h(bot, env(bot, "w7", confirm(fresh.code.value)), NOW + 701)
        assertTrue((drain(botRx).single() as Message.LinkResultMsg).body.ok)
        assertTrue((drain(pcRx).single() as Message.LinkResultMsg).body.ok)
        hub.h(bot, env(bot, "u1", Message.UnlinkMsg(Unlink(Identity(minecraft = uuid)))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(botRx)))
        hub.h(pc, env(pc, "u2", Message.UnlinkMsg(Unlink(Identity(minecraft = uuid)))))
        assertTrue((drain(pcRx).single() as Message.LinkResultMsg).body.ok)
        assertEquals(Identity(discord = did), hub.store.expand(Account.Discord(did)))
    }

    @Test
    fun moderationIsStoredOnceAndFannedOutToLinkedAccounts() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        val swQ = hub.queueSession(info(hub, "sw"), NOW)
        link(hub, bot, pc, botRx, pcRx)
        hub.h(bot, env(bot, "b1", mod(ModAction.BAN, Identity(discord = did), Origin.DISCORD, issuer = Identity(discord = DiscordId("42")))))
        val r = (drain(botRx).single() as Message.ModerationResultMsg).body
        assertTrue(r.ok)
        val case = r.caseId!!
        val m = (drain(pcRx).single() as Message.ModerationMsg).body
        assertEquals(case, m.caseId)
        assertEquals(uuid, m.target.minecraft)
        assertEquals(did, m.target.discord)
        assertEquals(1, swQ.size)
        val mc = Account.Minecraft(uuid)
        assertEquals(1, hub.store.history(mc).size)
        hub.h(pc, env(pc, "j1", Message.PlayerJoin(Presence(game("mc1"), Identity(minecraft = uuid), line("Notch")))), NOW + 60)
        val enforce = drain(pcRx).filterIsInstance<Message.ModerationMsg>().single().body
        assertTrue(enforce.action == ModAction.BAN && enforce.caseId == case && enforce.origin == Origin.MANAGER)
        assertEquals(did, (drain(botRx).single() as Message.PlayerJoin).body.player.discord)
        hub.h(pc, env(pc, "b2", mod(ModAction.WARN, Identity(minecraft = uuid), Origin.MINECRAFT, case = 1)))
        assertEquals(ErrorCode.BAD_REQUEST, errorCode(drain(pcRx)))
        assertEquals(1, hub.store.history(mc).size)
    }

    @Test
    fun flaggedGameChatIsBlockedAndReported() {
        val (hub, _) = testHub()
        val (_, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        val scam = "FREE NITRO!!! claim your free discord nitro gift now at https://dlscord-gift.ru/claim before it expires"
        hub.h(pc, env(pc, "1", chat(Origin.MINECRAFT, null, Identity(minecraft = uuid), scam)))
        val r = (drain(botRx).single() as Message.ScanReportMsg).body
        assertTrue(r.score >= 70 && r.game == game("mc1"))
        assertTrue(drain(pcRx).isEmpty())
    }

    @Test
    fun consoleCommandsReachTheHostAndOutputReturns() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        val cmd = Message.ConsoleCommandMsg(ConsoleCommand(game("mc1"), Text.of(1024, "list"), Issuer(line("Owner"))))
        hub.h(bot, env(bot, "c1", cmd))
        val forwarded = pcRx.tryReceive().getOrThrow()
        assertIs<Message.ConsoleCommandMsg>(forwarded.message)
        assertEquals(1, hub.store.auditCount())
        val out = Message.ConsoleOutputMsg(ConsoleOutput(game("mc1"), forwarded.id, Text.of(8192, "There are 0 players")))
        hub.h(pc, env(pc, "o1", out))
        assertEquals("c1", (drain(botRx).single() as Message.ConsoleOutputMsg).body.refId.value)
        hub.h(pc, env(pc, "o2", out))
        assertTrue(drain(botRx).isEmpty())
        hub.h(bot, env(bot, "c2", Message.ConsoleCommandMsg(ConsoleCommand(game("stormworks"), Text.of(1024, "x"), Issuer(line("Owner"))))))
        assertEquals(ErrorCode.NOT_FOUND, errorCode(drain(botRx)))
    }

    @Test
    fun theBotsInternalStatusPollIsNotAudited() {
        val (hub, _) = testHub()
        val (bot, _) = connect(hub, "bot")
        val (_, pcRx) = connect(hub, "pc")
        fun send(id: String, issuer: String, cmd: String) =
            hub.h(bot, env(bot, id, Message.ConsoleCommandMsg(ConsoleCommand(game("mc1"), Text.of(1024, cmd), Issuer(line(issuer))))))
        send("p1", "polarbot-status", "tps")
        send("p2", "polarbot-status", "version")
        assertEquals(0, hub.store.auditCount(), "the polls are forwarded but not audited")
        assertEquals(2, drain(pcRx).size)
        send("p3", "polarbot-status", "stop")
        send("p4", "Owner", "tps")
        assertEquals(2, hub.store.auditCount(), "any other command or issuer is still audited")
    }

    @Test
    fun serverControlUsesTheUnitControl() {
        val (hub, fake) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        listOf(ControlAction.START, ControlAction.STATUS, ControlAction.STOP).forEachIndexed { i, a ->
            hub.h(bot, env(bot, "s$i", Message.ServerControlMsg(ServerControl(game("mc1"), a))))
        }
        val states = drain(botRx).map { (it as Message.ServerStatusMsg).body.let { s -> s.refId!!.value to s.state } }
        assertEquals(listOf("s0" to GameState.RUNNING, "s1" to GameState.RUNNING, "s2" to GameState.STOPPED), states)
        assertEquals(listOf("start polar-game@mc1.service", "stop polar-game@mc1.service"), fake.calls)
        assertEquals(2, hub.store.auditCount(), "status is not audited")
        hub.h(bot, env(bot, "s9", Message.ServerControlMsg(ServerControl(game("nope"), ControlAction.START))))
        assertEquals(ErrorCode.NOT_FOUND, errorCode(drain(botRx)))
    }

    @Test
    fun serverCreateNeedsItsCapabilityIsAuditedWithTheIssuerAndRefusesWhatExists() {
        val spool = Files.createTempDirectory("spool")
        val creator = net.polarsystems.manager.games.GameCreator(spool, spool.resolve("status")) { it == "mc1" }
        val (hub, _) = testHub(creator = creator)
        val (plain, plainRx) = connect(hub, "bot")
        fun create(game: String) = Message.ServerCreateMsg(ServerCreate(GameId(game), ServerType.PAPER, line("latest"), 4, Issuer(line("alice"), Identity(discord = did))))
        hub.h(plain, env(plain, "c0", create("mc2")))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(plainRx)), "server_create is its own capability")
        assertTrue(Files.list(spool).use { it.count() } == 0L)
        val bot = plain.copy(capabilities = plain.capabilities + Capability.SERVER_CREATE)
        hub.h(bot, env(bot, "c1", create("mc2")))
        val ok = (drain(plainRx).single() as Message.ServerStatusMsg).body
        assertEquals(GameState.STARTING to "c1", ok.state to ok.refId!!.value)
        val req = Files.readString(spool.resolve("mc2.req"))
        assertTrue("id=mc2\n" in req && "eula=accepted\n" in req && "memory_gb=4\n" in req && "port=auto\n" in req, req)
        val audit = hub.store.auditList(0, "bot", 10).single()
        assertEquals("server_create" to "mc2", audit.action to audit.game)
        assertTrue("by alice discord:$did" in audit.detail && "EULA accepted" in audit.detail, audit.detail)
        hub.h(bot, env(bot, "c2", create("mc2")))   // already being created
        hub.h(bot, env(bot, "c3", create("mc1")))   // already exists
        val refused = drain(plainRx).map { (it as Message.ServerStatusMsg).body }
        assertEquals(listOf(GameState.UNKNOWN, GameState.UNKNOWN), refused.map { it.state })
        assertEquals(1, hub.store.auditList(0, "bot", 10).size, "a refusal creates no request and no entry")
        val (noHelper, _) = testHub()
        val (b2, rx2) = connect(noHelper, "bot")
        noHelper.h(b2.copy(capabilities = b2.capabilities + Capability.SERVER_CREATE), env(b2, "c4", create("mc2")))
        assertTrue("not set up" in (drain(rx2).single() as Message.ServerStatusMsg).body.message!!.value)
    }

    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)
    private val pic = net.polarsystems.manager.games.normalizeIcon(testPicture(90, 120))

    @Test
    fun serverSetNeedsServerCreateIsAuditedAndAnswersStartingOrTheRefusal() {
        val spool = Files.createTempDirectory("spool")
        val info = Files.createTempDirectory("info"); Files.writeString(info.resolve("mc1.version"), "1.21.4\n")
        val creator = net.polarsystems.manager.games.GameCreator(spool, spool.resolve("status"), info) { it == "mc1" }
        val (hub, _) = testHub(creator = creator)
        val (noControl, rx) = connect(hub, "bot")
        val bot = noControl.copy(capabilities = noControl.capabilities + Capability.SERVER_CREATE)
        fun set(game: String, version: String? = null, channel: String? = null) = Message.ServerSetMsg(ServerSet(GameId(game), version?.let(::line), channel?.let(::line), Issuer(line("alice"), Identity(discord = did))))
        hub.h(noControl, env(noControl, "s0", set("mc1", "1.21.4")))
        val denied = drain(rx).single() as Message.Error
        assertEquals(ErrorCode.FORBIDDEN, denied.body.code)
        assertTrue("server_create" in denied.body.message.value, "the refusal names the missing capability: ${denied.body.message.value}")
        hub.h(bot, env(bot, "s1", set("mc1", version = "1.21.4")))
        val ok = (drain(rx).single() as Message.ServerStatusMsg).body
        assertEquals(listOf("mc1", GameState.STARTING, "starting", "s1", null), listOf(ok.game.value, ok.state, ok.message?.value, ok.refId?.value, ok.channel?.value?.takeIf { it != "stable" }))
        assertEquals("stable" to "1.21.4", ok.channel?.value to ok.version?.value, "the answer carries what the manager knows")
        assertEquals("id=mc1\nop=set\nversion=1.21.4\nactor=bot:alice discord:$did\n", Files.readString(spool.resolve("mc1.req")))
        val a = hub.store.auditList(0, "bot", 10).single()
        assertEquals("server_set" to "mc1", a.action to a.game)
        assertTrue("version 1.21.4 by alice discord:$did" in a.detail, a.detail)
        // a second one while the first is pending, an unknown game, nothing to change, junk
        for (m in listOf(set("mc1", version = "latest"), set("nope", version = "1.21.4"), set("mc1"), set("mc1", version = "1.21;x"), set("mc1", channel = "weekly"))) hub.h(bot, env(bot, "s2", m))
        val refused = drain(rx).map { (it as Message.ServerStatusMsg).body }
        assertEquals(5, refused.size)
        assertTrue(refused.all { it.state == GameState.UNKNOWN && it.message != null && it.channel?.value == "stable" }, refused.toString())
        assertEquals(1, hub.store.auditList(0, "bot", 10).size, "refusals write nothing and audit nothing")
        Files.delete(spool.resolve("mc1.req"))
        // a channel change: the answer's channel says the id is going to change (mc1 -> mc1-staging)
        hub.h(bot, env(bot, "s3", set("mc1", channel = "staging")))
        val ch = (drain(rx).single() as Message.ServerStatusMsg).body
        assertEquals(listOf("mc1", "staging", "starting"), listOf(ch.game.value, ch.channel?.value, ch.message?.value))
        assertTrue("channel=staging\n" in Files.readString(spool.resolve("mc1.req")))
        val (noHelper, _) = testHub()
        val (b2p, rx2) = connect(noHelper, "bot")
        val b2 = b2p.copy(capabilities = b2p.capabilities + Capability.SERVER_CREATE)
        noHelper.h(b2, env(b2, "s4", set("mc1", version = "1.21.4")))
        assertTrue("not set up" in (drain(rx2).single() as Message.ServerStatusMsg).body.message!!.value)
    }

    @Test
    fun serverIconIsCheckedRequeuedAndAnsweredWithTheHashOrTheReason() {
        val spool = Files.createTempDirectory("spool")
        val creator = net.polarsystems.manager.games.GameCreator(spool, spool.resolve("status")) { it == "mc1" }
        val (hub, _) = testHub(creator = creator)
        val (plain, rx) = connect(hub, "bot")
        val bot = plain.copy(capabilities = plain.capabilities + Capability.SERVER_CREATE)
        fun icon(game: String, b64: String) = Message.ServerIconMsg(ServerIcon(GameId(game), Text.of(MAX_ICON_CHARS, b64), Issuer(line("alice"), Identity(discord = did))))
        hub.h(bot, env(bot, "i1", icon("mc1", b64(pic))))
        val ok = (drain(rx).single() as Message.ServerStatusMsg).body
        assertEquals(listOf(null, "i1", net.polarsystems.manager.games.iconHash(pic)), listOf(ok.message, ok.refId?.value, ok.iconHash?.value), "success: the hash, no message")
        assertEquals("id=mc1\nop=set\nicon=yes\nactor=bot:alice discord:$did\n", Files.readString(spool.resolve("mc1.req")))
        assertTrue(Files.readAllBytes(spool.resolve("mc1.icon")).contentEquals(pic))
        assertEquals("server_icon", hub.store.auditList(0, "bot", 10).single().action)
        Files.delete(spool.resolve("mc1.req")); Files.delete(spool.resolve("mc1.icon"))
        // the manager never trusts the bot's resize: a big JPEG is brought to 64x64 again; junk is refused with a reason and no stale hash
        hub.h(bot, env(bot, "i2", icon("mc1", b64(testPicture(500, 300, "jpg")))))
        assertEquals(64, javax.imageio.ImageIO.read(Files.readAllBytes(spool.resolve("mc1.icon")).inputStream()).width)
        assertNull((drain(rx).single() as Message.ServerStatusMsg).body.message)
        Files.delete(spool.resolve("mc1.req")); Files.delete(spool.resolve("mc1.icon"))
        for ((game, b) in listOf("mc1" to b64("not a picture".toByteArray()), "mc1" to "!!!not base64!!!", "nope" to b64(pic), "mc1" to b64(ByteArray(0)))) hub.h(bot, env(bot, "i3", icon(game, b)))
        val refused = drain(rx).map { (it as Message.ServerStatusMsg).body }
        assertTrue(refused.size == 4 && refused.all { it.state == GameState.UNKNOWN && it.message != null && it.iconHash == null }, refused.toString())
        assertTrue(Files.list(spool).use { it.count() } == 0L && hub.store.auditList(0, "bot", 10).size == 2)
    }

    @Test
    fun serverAddressNeedsServerCreateIsAuditedAndShownInEveryStatus() {
        val spool = Files.createTempDirectory("spool")
        val creator = net.polarsystems.manager.games.GameCreator(spool, spool.resolve("status")) { it == "mc1" }
        val (hub, _) = testHub(creator = creator)
        val (plain, rx) = connect(hub, "bot")
        val bot = plain.copy(capabilities = plain.capabilities + Capability.SERVER_CREATE)
        fun addr(game: String, a: String?) = Message.ServerAddressMsg(ServerAddress(GameId(game), a?.let(::line), Issuer(line("alice"), Identity(discord = did))))
        hub.h(plain, env(plain, "a0", addr("mc1", "a.b")))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)))
        hub.h(bot, env(bot, "a1", addr("mc1", "play.example.com:25566")))
        val ok = (drain(rx).single() as Message.ServerStatusMsg).body
        assertEquals(listOf(null, "a1", "play.example.com:25566"), listOf(ok.message, ok.refId?.value, ok.address?.value))
        val a = hub.store.auditList(0, "bot", 10).single()
        assertEquals("server_address" to "mc1", a.action to a.game)
        hub.h(bot, env(bot, "a2", Message.ServerControlMsg(ServerControl(GameId("mc1"), ControlAction.STATUS))))
        assertEquals("play.example.com:25566", (drain(rx).single() as Message.ServerStatusMsg).body.address?.value)
        hub.h(bot, env(bot, "a3", addr("nope", "a.b")))
        assertTrue((drain(rx).single() as Message.ServerStatusMsg).body.message != null)
        hub.h(bot, env(bot, "a4", addr("mc1", null)))
        assertNull((drain(rx).single() as Message.ServerStatusMsg).body.address)
        assertEquals(2, hub.store.auditList(0, "bot", 10).size)
    }

    @Test
    fun serverCreateCarriesChannelAndIconAndAnswersWithTheNewId() {
        val spool = Files.createTempDirectory("spool")
        val creator = net.polarsystems.manager.games.GameCreator(spool, spool.resolve("status")) { it == "mc1" }
        val (hub, _) = testHub(creator = creator)
        val (plain, rx) = connect(hub, "bot")
        val bot = plain.copy(capabilities = plain.capabilities + Capability.SERVER_CREATE)
        fun create(game: String, channel: String?, icon: String?) = Message.ServerCreateMsg(ServerCreate(GameId(game), ServerType.PAPER, line("latest"), 4, Issuer(line("alice"), Identity(discord = did)), channel?.let(::line), icon?.let { Text.of(MAX_ICON_CHARS, it) }))
        hub.h(bot, env(bot, "c1", create("mc3", "staging", b64(pic))))
        val ok = (drain(rx).single() as Message.ServerStatusMsg).body
        assertEquals(listOf("mc3-staging", GameState.STARTING, "staging"), listOf(ok.game.value, ok.state, ok.channel?.value), "the answer names the id the server really gets")
        val req = Files.readString(spool.resolve("mc3-staging.req"))
        assertTrue("id=mc3-staging\n" in req && "channel=staging\nicon=yes\n" in req && Files.exists(spool.resolve("mc3-staging.icon")), req)
        assertEquals("mc3-staging", hub.store.auditList(0, "bot", 10).single().game)
        hub.h(bot, env(bot, "c2", create("mc4", "weekly", null)))
        hub.h(bot, env(bot, "c3", create("mc5", null, b64("junk".toByteArray()))))
        val refused = drain(rx).map { (it as Message.ServerStatusMsg).body }
        assertTrue(refused.size == 2 && refused.all { it.state == GameState.UNKNOWN && it.message != null }, refused.toString())
        assertTrue(!Files.exists(spool.resolve("mc4.req")) && !Files.exists(spool.resolve("mc5.req")))
    }

    @Test
    fun aRemovedLinksRanksGoAndTheGamesHearIt() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        link(hub, bot, pc, botRx, pcRx)
        val link = bot.copy(name = ClientName("link-x"))
        hub.h(link, env(link, "r1", Message.RanksUpdateMsg(RanksUpdate(Identity(discord = did), listOf(line("vip"))))))
        drain(pcRx)
        assertEquals(listOf("vip"), hub.store.ranks(Account.Minecraft(uuid)))
        runBlocking { hub.dropRanks("link-x") }
        assertTrue(hub.store.ranks(Account.Minecraft(uuid)).isEmpty())
        assertTrue(drain(pcRx).filterIsInstance<Message.RanksUpdateMsg>().single().body.ranks.isEmpty())
    }

    @Test
    fun anOldBotGetsOnlyTheOldServerStatusFields() {
        val (hub, _) = testHub()
        val old = info(hub, "bot").copy(modern = false)
        val rx = hub.register(old, NOW).second
        hub.sendTo(old.name, Message.ServerStatusMsg(ServerStatus(game("mc1"), GameState.RUNNING, 1, 2, null, null, version = line("1.21"), channel = line("stable"), address = line("a.b"))))
        assertEquals(ServerStatus(game("mc1"), GameState.RUNNING, 1, 2), (drain(rx).single() as Message.ServerStatusMsg).body)
    }

    @Test
    fun ranksAreStoredAndForwardedToGames() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        link(hub, bot, pc, botRx, pcRx)
        hub.h(bot, env(bot, "r1", Message.RanksUpdateMsg(RanksUpdate(Identity(discord = did), listOf(line("vip"))))))
        assertEquals(uuid, (drain(pcRx).single() as Message.RanksUpdateMsg).body.identity.minecraft)
        assertEquals(listOf("vip"), hub.store.ranks(Account.Minecraft(uuid)))
    }

    @Test
    fun joinDeliversDiscordAndLocalRanks() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (pc, pcRx) = connect(hub, "pc")
        link(hub, bot, pc, botRx, pcRx)
        hub.h(bot, env(bot, "r1", Message.RanksUpdateMsg(RanksUpdate(Identity(discord = did), listOf(line("vip"))))))
        drain(pcRx)
        hub.store.addServerRank("mc1", "notch", "admin") // the owner's CLI; a name in any case
        hub.h(pc, env(pc, "j1", Message.PlayerJoin(Presence(game("mc1"), Identity(minecraft = uuid), line("Notch")))))
        assertEquals(listOf("admin", "vip"), drain(pcRx).filterIsInstance<Message.RanksUpdateMsg>().single().body.ranks.map { it.value })
        // a stranger with no rank gets an empty update (it clears whatever the game still holds); another server's local rank does not apply
        hub.store.addServerRank("other", "Steve", "admin")
        val steve = MinecraftUuid("11111111-2222-3333-4444-555555555555")
        hub.h(pc, env(pc, "j2", Message.PlayerJoin(Presence(game("mc1"), Identity(minecraft = steve), line("Steve")))))
        assertTrue(drain(pcRx).filterIsInstance<Message.RanksUpdateMsg>().single().body.ranks.isEmpty())
        // a later Discord update keeps the owner's local rank in what the game receives, and unlinking Discord clears the Discord part at once
        hub.h(bot, env(bot, "r2", Message.RanksUpdateMsg(RanksUpdate(Identity(discord = did), listOf(line("vip"))))))
        assertEquals(listOf("admin", "vip"), drain(pcRx).filterIsInstance<Message.RanksUpdateMsg>().single().body.ranks.map { it.value })
        hub.h(bot, env(bot, "u1", Message.UnlinkMsg(Unlink(Identity(discord = did)))))
        assertEquals(listOf("admin"), drain(pcRx).filterIsInstance<Message.RanksUpdateMsg>().single().body.ranks.map { it.value })
        assertTrue(hub.store.removeServerRank("mc1", "NOTCH", null))
        assertEquals(emptyList(), hub.store.serverRanks("mc1", "notch"))
    }

    @Test
    fun aNewerConnectionReplacesTheOlderOne() {
        val (hub, _) = testHub()
        val i = info(hub, "pc")
        val (oldId, oldRx) = hub.register(i, NOW)
        val (newId, _) = hub.register(i, NOW)
        assertTrue(oldRx.isClosedForReceive)
        hub.unregister(i.name, oldId)
        assertTrue(hub.isConnected(i.name))
        hub.unregister(i.name, newId)
        assertTrue(!hub.isConnected(i.name))
    }

    @Test
    fun saveRequestsGoOutOnceAndRecordTheAnswer() {
        val (hub, _) = testHub()
        val sw = game("stormworks")
        val r1 = hub.requestSave(sw, 100)
        assertEquals(SaveStatus.PENDING, hub.saveStatus(sw, r1))
        assertTrue(hub.takeSaveRequests(game("mc1")).isEmpty())
        assertEquals(listOf(r1), hub.takeSaveRequests(sw))
        assertTrue(hub.takeSaveRequests(sw).isEmpty())
        hub.saveDone(sw, r1, true)
        assertEquals(SaveStatus.OK, hub.saveStatus(sw, r1))
        val r2 = hub.requestSave(sw, 100)
        hub.saveDone(sw, r2, false)
        assertEquals(SaveStatus.FAILED, hub.saveStatus(sw, r2))
        val r3 = hub.requestSave(sw, 100)
        hub.saveDone(game("mc1"), r3, true)
        assertEquals(SaveStatus.PENDING, hub.saveStatus(sw, r3))
        assertEquals(SaveStatus.UNKNOWN, hub.saveStatus(sw, MsgId("nope")))
        hub.sweep(100 + 601)
        assertEquals(SaveStatus.UNKNOWN, hub.saveStatus(sw, r1))
    }

    @Test
    fun aGameCannotSendPresenceWithADiscordAccount() {
        val (hub, _) = testHub()
        val (pc, pcRx) = connect(hub, "pc")
        val (_, botRx) = connect(hub, "bot")
        hub.h(pc, env(pc, "j1", Message.PlayerJoin(Presence(game("mc1"), Identity(discord = did, minecraft = uuid), line("Notch")))))
        assertEquals(ErrorCode.BAD_REQUEST, errorCode(drain(pcRx)))
        assertTrue(drain(botRx).isEmpty())
    }

    @Test
    fun unbanLiftsTheBanEverywhereAndIsAudited() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (_, pcRx) = connect(hub, "pc")
        val target = Identity(minecraft = uuid)
        hub.h(bot, env(bot, "b1", mod(ModAction.BAN, target, Origin.DISCORD)))
        drain(botRx); drain(pcRx)
        val account = Account.Minecraft(uuid)
        assertEquals(1, hub.store.activeSanctions(account, NOW).size)
        val audits = hub.store.auditCount()
        hub.h(bot, env(bot, "u1", mod(ModAction.UNBAN, target, Origin.DISCORD)), NOW + 1)
        assertTrue(hub.store.activeSanctions(account, NOW + 2).isEmpty())
        assertEquals(audits + 1, hub.store.auditCount())
        val r = (drain(botRx).single() as Message.ModerationResultMsg).body
        assertTrue(r.ok && r.caseId == null)
        assertEquals(ModAction.UNBAN, (drain(pcRx).single() as Message.ModerationMsg).body.action)
        hub.h(bot, env(bot, "u2", mod(ModAction.UNBAN, target, Origin.DISCORD)), NOW + 3)
        assertTrue(!(drain(botRx).single() as Message.ModerationResultMsg).body.ok)
    }

    @Test
    fun aGameMayOnlyNamePlayersOfItsOwnPlatform() {
        val (hub, _) = testHub()
        val (pc, pcRx) = connect(hub, "pc")
        val (_, botRx) = connect(hub, "bot")
        val steam = Identity(steam = SteamId("76561198000000001"))
        hub.h(pc, env(pc, "lr", Message.LinkRequestMsg(LinkRequest(game("mc1"), steam, line("Notch")))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(pcRx)))
        for (target in listOf(Identity(discord = did), steam)) {
            hub.h(pc, env(pc, "b", mod(ModAction.BAN, target, Origin.MINECRAFT, game("mc1"))))
            assertTrue(errorCode(drain(pcRx)) in setOf(ErrorCode.FORBIDDEN, ErrorCode.BAD_REQUEST))
        }
        assertTrue(drain(botRx).isEmpty())
    }

    @Test
    fun consoleOutputIsOnlyAcceptedFromTheHostItWasSentTo() {
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        val (_, pcRx) = connect(hub, "pc")
        val (sw, _) = connect(hub, "sw")
        hub.h(bot, env(bot, "c1", Message.ConsoleCommandMsg(ConsoleCommand(game("mc1"), Text.of(1024, "list"), Issuer(line("Owner"))))))
        val forwarded = pcRx.tryReceive().getOrThrow()
        hub.h(sw, env(sw, "o1", Message.ConsoleOutputMsg(ConsoleOutput(game("stormworks"), forwarded.id, Text.of(8192, "forged")))))
        assertTrue(drain(botRx).isEmpty())
    }

    @Test
    fun scannerPassesCleanChatAndLoadsThreatLists() {
        val s = PolarChatScanner(Config().scan)
        assertNull(s.check("mc1", "a", "anyone up for a build?", NOW))
        val dir = Files.createTempDirectory("tl")
        Files.writeString(dir.resolve("list.txt"), "evil-example-host.com\n")
        Files.writeString(dir.resolve("ignored.md"), "other-host.com\n")
        val withDir = PolarChatScanner(Config().scan.copy(threatlistDir = dir))
        assertEquals(1, withDir.reload())
        assertTrue(withDir.check("mc1", "a", "look https://evil-example-host.com/x", NOW)?.signals?.contains("threat-list") == true)
        assertNull(s.reload())
    }

    private fun event(kind: String, text: String, p: Identity? = Identity(minecraft = uuid)) =
        Message.GameEventMsg(GameEvent(game("mc1"), Line.of(32, kind), p, Line.of(64, "Steve"), Text.of(256, text)))

    @Test
    fun gameEventsAreLoggedAndShownToTheBotButCredentialCommandsAreDropped() {
        val (hub, _) = testHub(logRequests = true)
        val (bot, botRx) = connect(hub, "bot")
        val (pc, _) = connect(hub, "pc")
        hub.h(pc, env(pc, "1", event("death", "Steve was slain by Zombie")))
        val got = drain(botRx).single() as Message.GameEventMsg
        assertEquals("death", got.body.kind.value)
        hub.h(pc, env(pc, "2", event("command", "/login hunter2")))
        hub.h(pc, env(pc, "3", event("command", "/home base")))
        hub.h(pc, env(pc, "4", event("command", "/Essentials:msg Alex secret")))
        assertEquals(listOf("/home base"), drain(botRx).map { (it as Message.GameEventMsg).body.text.value })
        val rows = hub.store.auditList(0, "pc", 20).map { it.action to it.detail }
        assertTrue(("game_death" to "Steve: Steve was slain by Zombie") in rows && ("game_command" to "Steve: /home base") in rows, "$rows")
        assertTrue(rows.none { "hunter2" in it.second || "secret" in it.second }, "never logged")
        assertTrue(rows.count { it.first == "request" } == 0 && rows.none { it.first == "game_event" }, "game_event has its own entries: $rows")
        hub.h(pc, env(pc, "5", Message.GamesListMsg(GamesList)))
        assertTrue(hub.store.auditList(0, "pc", 20).any { it.action == "request_refused" && "games_list" in it.detail }, "refused requests are logged")
        hub.h(bot, env(bot, "6", Message.ServerControlMsg(ServerControl(game("mc1"), ControlAction.STATUS))))
        assertTrue(hub.store.auditList(0, "bot", 20).any { it.action == "request" && it.detail == "server_control ok" })
    }

    @Test
    fun secretCommandsAreRecognisedInEveryDisguiseAndOnlyGameServersSendEvents() {
        for (c in listOf("/login x", "login x", "//LOGIN x", "/authme:login x", "/login\tx", "  /Essentials:msg a b", "/a:b:register x", "/email add x")) assertTrue(net.polarsystems.manager.games.isSecretCommand(c), c)
        for (c in listOf("/home base", "/loginfo", "", "/")) assertTrue(!net.polarsystems.manager.games.isSecretCommand(c), c)
        val (hub, _) = testHub()
        val (bot, botRx) = connect(hub, "bot")
        hub.h(bot, env(bot, "1", event("death", "x", null)))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(botRx)), "a bot cannot invent game events")
        val (pc, _) = connect(hub, "pc")
        hub.h(pc, env(pc, "2", event("Command", "/login pw")))
        assertTrue(hub.store.auditList(0, "pc", 20).none { "pw" in it.detail }, "the kind's case does not bypass the check")
    }

    @Test
    fun debugModeLogsFramesWithoutSecretsAndIsOffByDefault() {
        val (off, _) = testHub()
        val (pc0, _) = connect(off, "pc")
        runBlocking { off.debugFrame(pc0, "in", event("death", "x"), "{\"frame\":1}") }
        assertEquals(0, off.store.auditCount())
        val (hub, _) = testHub(debug = true)
        val (pc, _) = connect(hub, "pc")
        runBlocking {
            hub.debugFrame(pc, "in", event("death", "x"), "{\"frame\":1,\"token\":\"abc123secret\"}")
            hub.debugFrame(pc, "in", event("command", "/login hunter2"), "{\"text\":\"/login hunter2\"}")
            hub.debugFrame(pc, "in", chat(Origin.MINECRAFT, null, Identity(minecraft = uuid), "private words"), "{\"text\":\"private words\"}")
            hub.debugFrame(pc, "in", Message.HelloMsg(Hello(ClientKind.POLARCRAFT, Token("x".repeat(32)), emptyList(), line("t"))), "{\"token\":\"${"x".repeat(32)}\"}")
        }
        val rows = hub.store.auditList(0, "pc", 20)
        assertEquals(4, rows.size)
        assertTrue(rows.all { it.action == "debug_frame_in" })
        val all = rows.joinToString("\n") { it.detail }
        assertTrue("abc123secret" !in all && "hunter2" !in all && "private words" !in all && "xxxxxxxx" !in all, all)
        assertTrue("\"frame\":1" in all)
    }
}
