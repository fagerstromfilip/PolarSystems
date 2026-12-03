package net.polarsystems.manager

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import net.polarsystems.manager.auth.ClientInfo
import net.polarsystems.manager.auth.Clients
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.config.ConfigException
import net.polarsystems.manager.db.Account
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.ControlException
import net.polarsystems.manager.games.GameManager
import net.polarsystems.manager.games.JournalReader
import net.polarsystems.manager.hub.Hub
import net.polarsystems.manager.scan.PolarChatScanner
import net.polarsystems.proto.*
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val WEB_CONFIG = TEST_CONFIG + """
[[clients]]
name = "web"
kind = "web"
capabilities = ["server_read", "server_control", "link_confirm", "link_remove"]
token_credential = "web_token"

[[clients]]
name = "webtest"
kind = "web"
capabilities = ["server_read", "link_confirm", "link_remove"]
token_credential = "webtest_token"
"""

private class FakeJournal(var lines: List<String> = emptyList(), var fail: Boolean = false) : JournalReader {
    val calls = mutableListOf<Pair<String, Int>>()
    override suspend fun tail(unit: String, lines: Int): List<String> {
        calls += unit to lines
        if (fail) throw ControlException("journalctl error: boom")
        return this.lines
    }
}

class WebClientTest {
    private val did = DiscordId("80351110224678912")
    private val uuid1 = MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")
    private val steam = SteamId("76561198000000000")

    private fun hub(journal: FakeJournal = FakeJournal(), state: String = "active"): Pair<Hub, FakeControl> {
        val c = Config.fromToml(WEB_CONFIG)
        val fake = FakeControl(state)
        val dir = Files.createTempDirectory("webhub")
        return Hub(Store.open(dir.resolve("m.db")), PolarChatScanner(c.scan), GameManager(c.games, fake, NOW), Clients.load(c.clients, ::fakeSecret), 30, journal) to fake
    }

    private fun connect(hub: Hub, name: String): Pair<ClientInfo, Channel<Envelope>> =
        hub.clients.get(ClientName(name))!!.let { it to hub.register(it, NOW).second }

    private fun drain(ch: Channel<Envelope>): List<Message> = buildList { while (true) add((ch.tryReceive().getOrNull() ?: break).message) }
    private fun Hub.h(c: ClientInfo, m: Message, id: String = "1", now: Long = NOW) = runBlocking { handle(c, Envelope(MsgId(id), c.name, m), now) }
    private fun errorCode(ms: List<Message>) = ms.filterIsInstance<Message.Error>().single().body.code

    private fun linkBoth(hub: Hub) {
        // A person holds one account per platform: link a Minecraft and a Steam account, through the real flow.
        for ((account, game) in listOf(Account.Minecraft(uuid1) to "mc1", Account.Steam(steam) to "stormworks")) {
            val code = hub.store.createLinkCode(account, "p", GameId(game), "pc", NOW)
            assertTrue(hub.store.confirmLink(code, did, "polar", NOW + 1).isSuccess)
        }
    }

    @Test
    fun webConfigRulesAndOrigin() {
        assertEquals(Origin.WEB, Origin.forKind(ClientKind.WEB))
        val ok = Config.fromToml(WEB_CONFIG)
        assertEquals(setOf("web", "webtest"), ok.clients.filter { it.kind == ClientKind.WEB }.map { it.name.value }.toSet())
        for (cap in listOf("console", "chat", "moderate", "ranks", "console_host", "server_status", "link_request", "presence")) {
            val e = assertFailsWith<ConfigException>(cap) {
                Config.fromToml("[[clients]]\nname = \"web\"\nkind = \"web\"\ncapabilities = [\"$cap\"]\ntoken_credential = \"web_token\"\n")
            }
            assertTrue("not allowed for kind Web" in e.message!!, e.message)
        }
        // A game on a web client is a mistake, and the new capabilities are web-only.
        assertFailsWith<ConfigException> {
            Config.fromToml(TEST_CONFIG + "[[clients]]\nname = \"web\"\nkind = \"web\"\ngame = \"mc1\"\ncapabilities = [\"server_read\"]\ntoken_credential = \"w_token\"\n")
        }
        for (kind in listOf("admin")) {
            assertFailsWith<ConfigException>(kind) {
                Config.fromToml("[[clients]]\nname = \"x\"\nkind = \"$kind\"\ncapabilities = [\"server_read\"]\ntoken_credential = \"x_token\"\n")
            }
        }
    }

    @Test
    fun gamesListShowsConfiguredGamesAndStates() {
        val (hub, _) = hub()
        val (web, rx) = connect(hub, "web")
        hub.h(web, Message.GamesListMsg(GamesList))
        val games = (drain(rx).single() as Message.GamesMsg).body.games
        assertEquals(
            listOf(GameInfo(GameId("mc1"), GameKind.MINECRAFT, GameState.RUNNING), GameInfo(GameId("stormworks"), GameKind.STORMWORKS, GameState.RUNNING)),
            games,
        )
    }

    @Test
    fun readOnlyWebClientCanSeeStatusButNotControl() {
        val (hub, fake) = hub()
        val (t, rx) = connect(hub, "webtest")
        hub.h(t, Message.ServerControlMsg(ServerControl(GameId("mc1"), ControlAction.STATUS)), "s")
        val status = (drain(rx).single() as Message.ServerStatusMsg).body
        assertEquals("s", status.refId?.value)
        assertEquals(GameState.RUNNING, status.state)
        for (a in listOf(ControlAction.START, ControlAction.STOP, ControlAction.RESTART)) {
            hub.h(t, Message.ServerControlMsg(ServerControl(GameId("mc1"), a)))
            assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)), a.wire)
        }
        assertTrue(fake.calls.isEmpty())
        // The full web client may control, and it is audit-logged with origin web.
        val (web, wrx) = connect(hub, "web")
        hub.h(web, Message.ServerControlMsg(ServerControl(GameId("mc1"), ControlAction.RESTART)))
        assertEquals(listOf("restart polar-game@mc1.service"), fake.calls)
        assertIs<Message.ServerStatusMsg>(drain(wrx).single())
        assertEquals(1, hub.store.auditCount())
    }

    @Test
    fun otherKindsCannotUseTheNewMessages() {
        val (hub, _) = hub()
        for (name in listOf("bot", "pc", "sw", "slow")) {
            val (c, rx) = connect(hub, name)
            if (name != "bot") { // the bot holds `server_read`
                hub.h(c, Message.GamesListMsg(GamesList))
                assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)), name)
            }
            hub.h(c, Message.MyDataMsg(MyData(did)))
            assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)), name)
            hub.h(c, Message.LinkRemoveMsg(LinkRemove(did, LinkPlatform.MINECRAFT, Line.of(64, uuid1.value))))
            assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)), name)
            hub.h(c, Message.LogTailMsg(LogTail(GameId("mc1"), 5))) // also the bot: it holds server_read for games_list only
            assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)), name)
        }
        // A web client has no console and no chat.
        val (web, rx) = connect(hub, "web")
        hub.h(web, Message.ConsoleCommandMsg(ConsoleCommand(GameId("mc1"), Text.of(1024, "stop"), Issuer(Line.of(64, "x")))))
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)))
    }

    @Test
    fun logTailUnknownGameIsNotFound() {
        val j = FakeJournal(listOf("x"))
        val (hub, _) = hub(j)
        val (web, rx) = connect(hub, "web")
        hub.h(web, Message.LogTailMsg(LogTail(GameId("nope"), 5)))
        assertEquals(ErrorCode.NOT_FOUND, errorCode(drain(rx)))
        assertTrue(j.calls.isEmpty())
    }

    @Test
    fun logTailMasksSecretsAndLimitsLines() {
        val j = FakeJournal(listOf("[12:00] ok", "login password=hunter2", "x".repeat(3000), "a\u0007b"))
        val (hub, _) = hub(j)
        val (web, rx) = connect(hub, "webtest")
        hub.h(web, Message.LogTailMsg(LogTail(GameId("mc1"), 3)))
        val out = (drain(rx).single() as Message.LogLinesMsg).body
        assertEquals(listOf("polar-game@mc1.service" to 3), j.calls)
        assertEquals(listOf("login password=[hidden]", "x".repeat(2000), "a b"), out.lines.map { it.value })
    }

    @Test
    fun logTailAnswersWithinOneFrameAndReportsReaderFailure() {
        val big = List(500) { "é".repeat(2000) }
        val j = FakeJournal(big)
        val (hub, _) = hub(j)
        val (web, rx) = connect(hub, "web")
        hub.h(web, Message.LogTailMsg(LogTail(GameId("mc1"), 500)))
        val lines = (drain(rx).single() as Message.LogLinesMsg).body.lines
        assertTrue(lines.isNotEmpty() && lines.size < 500)
        j.fail = true
        hub.h(web, Message.LogTailMsg(LogTail(GameId("mc1"), 5)))
        assertEquals(ErrorCode.INTERNAL, errorCode(drain(rx)))
    }

    @Test
    fun linkConfirmFromWebWorksLikeFromTheBot() {
        val (hub, _) = hub()
        val (web, rx) = connect(hub, "webtest")
        val code = hub.store.createLinkCode(Account.Minecraft(uuid1), "Notch", GameId("mc1"), "pc", NOW)
        hub.h(web, Message.LinkConfirmMsg(LinkConfirm(code, did, Line.of(64, "polar"))), "lc", NOW + 5)
        val r = (drain(rx).single() as Message.LinkResultMsg).body
        assertTrue(r.ok)
        assertEquals("lc", r.refId?.value)
        assertEquals(Identity(discord = did, minecraft = uuid1), r.identity)
    }

    @Test
    fun linkRemoveRemovesExactlyOneOfTwoLinksAndAudits() {
        val (hub, _) = hub()
        linkBoth(hub)
        val (web, rx) = connect(hub, "webtest")
        val before = hub.store.linksOf(Account.Discord(did))
        assertEquals(2, before.size)
        hub.h(web, Message.LinkRemoveMsg(LinkRemove(did, LinkPlatform.MINECRAFT, Line.of(64, uuid1.value))), "r1")
        val r = (drain(rx).single() as Message.LinkResultMsg).body
        assertTrue(r.ok)
        assertEquals("r1", r.refId?.value)
        assertEquals(listOf(Account.Steam(steam)), hub.store.linksOf(Account.Discord(did)).map { it.account })
        assertEquals(did, hub.store.expand(Account.Discord(did)).discord)
        assertEquals(1, hub.store.auditCount())
        // The same link again, and a link of nobody: not found, nothing else changes.
        hub.h(web, Message.LinkRemoveMsg(LinkRemove(did, LinkPlatform.MINECRAFT, Line.of(64, uuid1.value))))
        assertEquals(ErrorCode.NOT_FOUND, errorCode(drain(rx)))
        hub.h(web, Message.LinkRemoveMsg(LinkRemove(DiscordId("999"), LinkPlatform.STORMWORKS, Line.of(64, steam.value))))
        assertEquals(ErrorCode.NOT_FOUND, errorCode(drain(rx)))
        assertEquals(1, hub.store.linksOf(Account.Discord(did)).size)
        assertEquals(1, hub.store.auditCount())
    }

    @Test
    fun linkRemoveCannotTouchAnotherPersonsLink() {
        val (hub, _) = hub()
        linkBoth(hub)
        val other = DiscordId("42")
        hub.store.ensureAccount(Account.Discord(other), "o", NOW)
        val (web, rx) = connect(hub, "webtest")
        hub.h(web, Message.LinkRemoveMsg(LinkRemove(other, LinkPlatform.MINECRAFT, Line.of(64, uuid1.value))))
        assertEquals(ErrorCode.NOT_FOUND, errorCode(drain(rx)))
        assertEquals(2, hub.store.linksOf(Account.Discord(did)).size)
        assertEquals(0, hub.store.auditCount())
    }

    @Test
    fun myDataReturnsLinksAndModerationAndEmptyForUnknown() {
        val (hub, _) = hub()
        linkBoth(hub)
        hub.store.recordModeration(
            net.polarsystems.manager.db.NewModeration(
                Identity(minecraft = uuid1), ModAction.MUTE, "spam", 3600uL, "Mod", null, Origin.MINECRAFT, "pc", GameId("mc1"),
            ),
            NOW + 10,
        )
        val (web, rx) = connect(hub, "webtest")
        hub.h(web, Message.MyDataMsg(MyData(did)))
        val d = (drain(rx).single() as Message.MyDataResultMsg).body
        assertEquals(setOf(LinkPlatform.MINECRAFT to uuid1.value, LinkPlatform.STORMWORKS to steam.value), d.links.map { it.platform to it.account.value }.toSet())
        assertTrue(d.links.all { it.linkedAt >= NOW })
        val m = d.moderation.single()
        assertEquals(MyModeration(ModAction.MUTE, Text.of(512, "spam"), NOW + 10, NOW + 10 + 3600), m)
        hub.h(web, Message.MyDataMsg(MyData(DiscordId("12345"))))
        assertEquals(MyDataResult(emptyList(), emptyList()), (drain(rx).single() as Message.MyDataResultMsg).body)
    }

    @Test
    fun webClientDoesNotReceiveModerationBroadcasts() {
        val (hub, _) = hub()
        val (bot, botRx) = connect(hub, "bot")
        val (_, webRx) = connect(hub, "web")
        hub.h(bot, Message.ModerationMsg(Moderation(ModAction.WARN, Identity(discord = did), Text.of(512, "r"), null, Issuer(Line.of(64, "M")), Origin.DISCORD)))
        assertIs<Message.ModerationResultMsg>(drain(botRx).single())
        assertTrue(drain(webRx).isEmpty())
    }

    @Test
    fun linkRemoveIsRefusedWhileASanctionIsInForce() {
        val (hub, _) = hub()
        linkBoth(hub)
        val (web, rx) = connect(hub, "webtest")
        hub.store.recordModeration(
            net.polarsystems.manager.db.NewModeration(Identity(minecraft = uuid1), ModAction.BAN, "x", null, "Mod", null, Origin.MINECRAFT, "pc", null),
            NOW + 2,
        )
        val rm = Message.LinkRemoveMsg(LinkRemove(did, LinkPlatform.MINECRAFT, Line.of(64, uuid1.value)))
        hub.h(web, rm, "r1", NOW + 3)
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)))
        // The ban covers the person, so the other link is refused too.
        hub.h(web, Message.LinkRemoveMsg(LinkRemove(did, LinkPlatform.STORMWORKS, Line.of(64, steam.value))), "r2", NOW + 3)
        assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)))
        assertEquals(2, hub.store.linksOf(Account.Discord(did)).size)
        assertEquals(0, hub.store.auditCount())
        hub.store.revoke(Identity(minecraft = uuid1), listOf(ModAction.BAN, ModAction.TEMPBAN), NOW + 4)
        hub.h(web, rm, "r3", NOW + 5)
        assertTrue((drain(rx).single() as Message.LinkResultMsg).body.ok)
        assertEquals(1, hub.store.auditCount())
    }

    private fun limited(hub: Hub) = hub.clients.get(ClientName("webtest"))!!.copy(allowedDiscordIds = setOf(did))

    @Test
    fun clientLimitedToDiscordIdsIsRefusedForOthersAndAudited() {
        val (hub, _) = hub()
        linkBoth(hub)
        val c = limited(hub)
        val rx = hub.register(c, NOW).second
        val other = DiscordId("42")
        val code = hub.store.createLinkCode(Account.Minecraft(MinecraftUuid("269a79f4-44e9-4726-a5be-fca90e38aaf5")), "x", GameId("mc1"), "pc", NOW)
        val denied = listOf(
            Message.LinkConfirmMsg(LinkConfirm(code, other, Line.of(64, "o"))),
            Message.LinkRemoveMsg(LinkRemove(other, LinkPlatform.MINECRAFT, Line.of(64, uuid1.value))),
            Message.MyDataMsg(MyData(other)),
        )
        for (m in denied) {
            hub.h(c, m, "d", NOW + 5)
            assertEquals(ErrorCode.FORBIDDEN, errorCode(drain(rx)), m.typeName)
        }
        assertEquals(3, hub.store.auditCount())
        assertEquals(2, hub.store.linksOf(Account.Discord(did)).size)
        hub.h(c, Message.MyDataMsg(MyData(did)))
        assertIs<Message.MyDataResultMsg>(drain(rx).single())
        hub.h(c, Message.LinkRemoveMsg(LinkRemove(did, LinkPlatform.MINECRAFT, Line.of(64, uuid1.value))))
        assertTrue((drain(rx).single() as Message.LinkResultMsg).body.ok)
        val own = hub.store.createLinkCode(Account.Minecraft(uuid1), "n", GameId("mc1"), "pc", NOW)
        hub.h(c, Message.LinkConfirmMsg(LinkConfirm(own, did, Line.of(64, "p"))), "c", NOW + 6)
        assertTrue((drain(rx).single() as Message.LinkResultMsg).body.ok)
    }

    @Test
    fun allowedDiscordIdsConfigRules() {
        fun client(name: String, extra: String, kind: String = "web") =
            "[[clients]]\nname = \"$name\"\nkind = \"$kind\"\ncapabilities = [\"server_read\"]\ntoken_credential = \"${name.replace('-', '_')}_token\"\n$extra\n"
        val prod = Config.fromToml(client("web", "")).clients.single()
        assertEquals(null, prod.allowedDiscordIds)
        assertEquals(setOf(did), Config.fromToml(client("web-testing", "allowed_discord_ids = [80351110224678912]")).clients.single().allowedDiscordIds)
        assertEquals(setOf(did), Config.fromToml(client("web", "allowed_discord_ids = [\"80351110224678912\"]")).clients.single().allowedDiscordIds)
        for (bad in listOf(client("web-testing", ""), client("web-testing", "allowed_discord_ids = []"), client("web", "allowed_discord_ids = [0]"),
            client("web", "allowed_discord_ids = [1.5]"), client("polarbot", "allowed_discord_ids = [1]", "admin").replace("server_read", "chat"))) {
            assertFailsWith<ConfigException>(bad) { Config.fromToml(bad) }
        }
    }
}
