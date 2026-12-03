package net.polarsystems.polarbot.game

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GameChannels
import net.polarsystems.polarbot.db.GameChannelsRepo
import net.polarsystems.polarbot.db.GameLogType
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.proto.Chat
import net.polarsystems.proto.ConsoleOutput
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.DiscordId
import net.polarsystems.proto.GameId
import net.polarsystems.proto.GameInfo
import net.polarsystems.proto.GameKind
import net.polarsystems.proto.GameState
import net.polarsystems.proto.Games
import net.polarsystems.proto.Identity
import net.polarsystems.proto.Line
import net.polarsystems.proto.Message
import net.polarsystems.proto.MsgId
import net.polarsystems.proto.Origin
import net.polarsystems.proto.Presence
import net.polarsystems.proto.ServerStatus
import net.polarsystems.proto.Text
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class FakeManager : Manager {
    val sent = java.util.concurrent.CopyOnWriteArrayList<Message>()
    val requests = java.util.concurrent.CopyOnWriteArrayList<Message>()
    var answer: (Message) -> Message = { error("unexpected request $it") }

    override suspend fun request(message: Message, timeoutMs: Long): Message {
        requests += message
        return answer(message)
    }

    @Volatile var up = true
    override fun send(message: Message): Boolean = up && sent.add(message)
}

private class FakeGateway : GameGateway {
    var nextId = 100L
    var creates = 0
    val posts = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, String>>()
    val edits = java.util.concurrent.CopyOnWriteArrayList<Triple<Long, Long, Embed>>()
    val deleted = java.util.concurrent.CopyOnWriteArrayList<Long>()
    var editWorks = true
    var lastMods: List<Long> = emptyList()
    var lastAdmins: List<Long> = emptyList()

    var titles = java.util.concurrent.CopyOnWriteArrayList<String>()
    override suspend fun ensure(guild: Long, title: String, existing: GameChannels, siblings: List<GameChannels>, mods: List<Long>, admins: List<Long>): GameChannels {
        lastMods = mods
        lastAdmins = admins
        titles += title
        fun id(v: Long?) = v ?: (nextId++).also { creates++ }
        // the category and status are shared by the servers of a kind: a sibling's are reused
        val cat = existing.category ?: siblings.firstNotNullOfOrNull { it.category }
        val status = existing.status ?: siblings.firstNotNullOfOrNull { it.status }
        return existing.copy(category = id(cat), console = id(existing.console), logs = id(existing.logs), chat = id(existing.chat), status = id(status))
    }

    val embeds = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Embed>>()
    val files = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, String>>()
    override suspend fun embed(channel: Long, e: Embed): Long? = nextId++.also { embeds += channel to e }
    fun logEmbeds() = embeds.filter { it.second.footer != null }
    override suspend fun file(channel: Long, name: String, bytes: ByteArray, text: String): Boolean = files.add(channel to name)

    val chats = java.util.concurrent.CopyOnWriteArrayList<List<String?>>()
    var chatWorks = true
    override suspend fun chat(channel: Long, webhook: Long?, name: String, avatarUrl: String?, text: String): Boolean =
        chatWorks.also { if (it) chats += listOf(channel.toString(), name, avatarUrl, text) }

    override suspend fun post(channel: Long, text: String): Long? = nextId++.also { posts += channel to text }
    override suspend fun editEmbed(channel: Long, message: Long, e: Embed): Boolean = editWorks.also { if (it) edits += Triple(channel, message, e) }
    override suspend fun delete(guild: Long, ids: List<Long>) { deleted += ids }
    var staff: Map<Long, List<String>> = emptyMap()
    override suspend fun ranks(guild: Long, user: Long): List<String> = staff[user].orEmpty()
    val cleaned = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Set<Long>>>()
    override suspend fun cleanStatus(channel: Long, keep: Set<Long>) { cleaned += channel to keep }
}

class GameServiceTest {
    @TempDir
    lateinit var tmp: Path

    private val manager = FakeManager()
    private val gateway = FakeGateway()
    private lateinit var repo: GameChannelsRepo
    private lateinit var service: GameService
    private var now = 1_000_000L

    private fun game(id: String = "mc1", kind: GameKind = GameKind.MINECRAFT, state: GameState = GameState.RUNNING) = GameInfo(GameId(id), kind, state)

    private fun init(vararg games: GameInfo) {
        repo = GameChannelsRepo(openTempDb(tmp))
        service = GameService(repo, gateway, Translator(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) { now }
        service.manager = manager
        manager.answer = { if (it is Message.GamesListMsg) Message.GamesMsg(Games(games.toList())) else error("unexpected $it") }
    }

    private fun setup(only: String? = null, public: Boolean? = null) = runBlocking { service.setup(7, only, public, listOf(1L, 2L), listOf(2L)) }

    private fun eventually(check: () -> Boolean) = runBlocking {
        repeat(100) { if (check()) return@runBlocking; delay(20) }
        assertTrue(check(), "condition not reached")
    }

    private fun msg(channel: Long, text: String, author: Long = 5, bot: Boolean = false, admin: Boolean = true) =
        Incoming(7, channel, author, "Alice", bot, text) { admin }

    @Test
    fun setupCreatesAndStoresEverythingAndRunsAgainWithoutDuplicates() {
        init(game(), game("sw", GameKind.STORMWORKS))
        setup()
        assertEquals(10, gateway.creates, "category + 4 channels per game")
        val row = repo.get(7, "mc1")!!
        assertTrue(listOf(row.category, row.console, row.logs, row.chat, row.status, row.statusMessage).all { it != null })
        assertEquals(listOf(1L, 2L), gateway.lastMods)
        val statusPosts = gateway.embeds.size
        setup()
        assertEquals(10, gateway.creates, "a second run creates nothing")
        assertEquals(row, repo.get(7, "mc1"))
        assertEquals(statusPosts, gateway.embeds.size, "the status message is edited, not posted again")
        assertTrue(gateway.edits.isNotEmpty())
    }

    @Test
    fun setupRepostsTheStatusMessageWhenItIsGone() {
        init(game())
        setup()
        val old = repo.get(7, "mc1")!!.statusMessage
        gateway.editWorks = false
        setup()
        assertTrue(repo.get(7, "mc1")!!.statusMessage != old)
    }

    @Test
    fun setupOnlyOneGameAndUnknownGame() {
        init(game(), game("sw", GameKind.STORMWORKS))
        setup("sw")
        assertEquals(null, repo.get(7, "mc1"))
        assertNotNull(repo.get(7, "sw"))
        val e = assertFailsWith<ModException> { setup("nope") }
        assertEquals("err-game-unknown", e.key)
    }

    @Test
    fun setupStoresTheVisibilityChoice() {
        init(game())
        setup(public = false)
        assertFalse(repo.get(7, "mc1")!!.public)
    }

    @Test
    fun runningSetupAgainKeepsTheVisibilityUnlessAsked() {
        init(game())
        setup(public = false)
        setup()
        assertFalse(repo.get(7, "mc1")!!.public)
        setup(public = true)
        assertTrue(repo.get(7, "mc1")!!.public)
    }

    @Test
    fun gameTextCannotMakeLinks() {
        assertEquals("\\[Free\\]\\(https://x\\)", esc("[Free](https://x)", 100).replace("\\", "\\"))
    }

    @Test
    fun removeKeepsChannelsUnlessAskedAndOnlyThoseItStored() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        runBlocking { service.remove(7, null, false) }
        assertEquals(null, repo.get(7, "mc1"))
        assertTrue(gateway.deleted.isEmpty())
        assertEquals("err-game-not-set-up", assertFailsWith<ModException> { runBlocking { service.remove(7, null, false) } }.key)
        repo.put(row)
        runBlocking { service.remove(7, "mc1", true) }
        assertEquals(setOf(row.console, row.logs, row.chat, row.status, row.category), gateway.deleted.toSet())
    }

    @Test
    fun gameChatLandsInTheChatChannelEscapedAndOtherEventsInLogs() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        gateway.posts.clear()
        gateway.embeds.clear()
        service.onEvent(Message.ChatMsg(Chat(Origin.MINECRAFT, GameId("mc1"), Identity(discord = DiscordId("1"), minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Steve"), Text.of(2000, "hi @everyone **bold**\nline2"))))
        service.onEvent(Message.PlayerJoin(Presence(GameId("mc1"), Identity(minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Alex"))))
        eventually { gateway.embeds.size == 2 && gateway.chats.size == 1 }
        val (channel, name, avatar, chat) = gateway.chats.single { it[1] == "Steve" }
        val card = gateway.embeds.single { it.first == row.chat }.second
        assertTrue(card.title.contains("Alex joined the game") && card.thumbnail == "https://mc-heads.net/avatar/069a79f4-44e9-4726-a5be-fca90e38aaf5/64", "the join is a small card in #chat, not a webhook line")
        assertEquals(row.chat.toString(), channel)
        assertEquals("Steve", name, "the webhook username is the player's name")
        assertEquals("https://mc-heads.net/avatar/069a79f4-44e9-4726-a5be-fca90e38aaf5/128", avatar)
        assertTrue("**bold**" !in chat!! && "\\*\\*bold\\*\\*" in chat && '\n' !in chat, chat)
        val (logChannel, join) = gateway.embeds.single { it.first == row.logs }
        assertEquals(row.logs, logChannel)
        assertTrue("Alex" in join.title && join.thumbnail!!.contains("069a79f4-44e9-4726-a5be-fca90e38aaf5"), join.title)
        // chat that came from Discord is never echoed back
        service.onEvent(Message.ChatMsg(Chat(Origin.DISCORD, GameId("mc1"), Identity(discord = DiscordId("1")), Line.of(64, "x"), Text.of(2000, "loop"))))
        runBlocking { delay(100) }
        assertEquals(0, gateway.posts.size)
        assertEquals(1, gateway.chats.size)
    }

    @Test
    fun gameChatFallsBackToTheBotWhenTheWebhookCannotBeUsed() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        gateway.posts.clear()
        gateway.chatWorks = false
        service.onEvent(Message.ChatMsg(Chat(Origin.STORMWORKS, GameId("mc1"), Identity(discord = DiscordId("1")), Line.of(64, "Pilot"), Text.of(2000, "ahoy"))))
        eventually { gateway.posts.isNotEmpty() }
        assertEquals(row.chat to "**Pilot**: ahoy", gateway.posts.single())
    }

    @Test
    fun webhookNamesFollowDiscordsRules() {
        assertEquals("Steve", webhookName("Steve"))
        assertEquals("Player", webhookName("@#:"), "nothing left")
        assertEquals("Player", webhookName("\u0000\n"))
        assertTrue("discord" !in webhookName("MyDiscordBot").lowercase() && "clyde" !in webhookName("Clyde").lowercase())
        assertEquals(80, webhookName("x".repeat(200)).codePointCount(0, webhookName("x".repeat(200)).length).coerceAtMost(80))
        assertTrue("@" !in webhookName("@everyone") && "`" !in webhookName("a```b"))
    }

    @Test
    fun stateChangesAreLoggedAndTheStatusEmbedIsEditedAtMostEvery20Seconds() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        gateway.embeds.clear()
        gateway.edits.clear()
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.FAILED, null, null, null, Text.of(256, "exit code 1"))))
        eventually { gateway.embeds.any { it.first == row.logs && "Crashed" in it.second.title && it.second.fields.any { f -> f.first == "Details" && "exit code 1" in f.second } } }
        runBlocking { service.flushStatus() }
        assertTrue(gateway.edits.single().let { it.first == row.status && it.second == row.statusMessage && "Crashed" in it.third.description!! })
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, 3, 20, null, null, tps1 = 19.5, tps5 = 20.0, tps15 = 20.0, uptimeSecs = 90, version = Line.of(32, "1.21.4"), playerNames = listOf(Line.of(64, "Alex"), Line.of(64, "Steve")))))
        runBlocking { delay(200); service.flushStatus() }
        assertEquals(1, gateway.edits.size, "a second change within 20 s waits")
        now += 21_000
        runBlocking { service.flushStatus() }
        assertEquals(2, gateway.edits.size)
        assertEquals(0, gateway.embeds.count { it.first == row.status }, "edited, never posted again")
        val e = gateway.edits.last().third
        val f = e.fields.toMap()
        assertEquals("3/20\nAlex, Steve", f["Players"])
        assertEquals("19.5 / 20.0 / 20.0\n1m / 5m / 15m", f["TPS"])
        assertEquals("1.21.4", f["Version"])
        assertTrue(f["Uptime"]!!.endsWith("m") || f["Uptime"]!!.endsWith("s"))
        assertTrue(e.chart!!.size > 1000, "the chart is attached")
    }

    @Test
    fun theStatusEmbedHasNoTpsForAGameThatReportsNone() {
        init(game("sw", GameKind.STORMWORKS))
        setup()
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("sw"), GameState.RUNNING, 1, 8, null, null)))
        eventually { gateway.edits.isNotEmpty() || run { runBlocking { service.flushStatus() }; gateway.edits.isNotEmpty() } }
        assertTrue("TPS" !in gateway.edits.last().third.fields.map { it.first })
    }

    @Test
    fun serversOfAKindShareCategoryAndStatusAndHaveTheirOwnMessage() {
        init(game(), game("mc2"), game("sw", GameKind.STORMWORKS))
        setup()
        val a = repo.get(7, "mc1")!!; val b = repo.get(7, "mc2")!!; val c = repo.get(7, "sw")!!
        assertEquals(a.category, b.category); assertEquals(a.status, b.status)
        assertTrue(a.category != c.category && a.status != c.status)
        assertTrue(a.statusMessage != b.statusMessage)
        assertEquals(listOf("Minecraft", "Minecraft", "Stormworks"), gateway.titles)
        val before = listOf(a, b, c)
        val creates = gateway.creates
        setup()
        assertEquals(creates, gateway.creates)
        assertEquals(before, listOf("mc1", "mc2", "sw").map { repo.get(7, it)!! }, "a second setup changes nothing")
        // removing one keeps the shared category and status; the last one takes them along
        runBlocking { service.remove(7, "mc1", true) }
        assertEquals(setOf(a.console, a.logs, a.chat), gateway.deleted.toSet())
        runBlocking { service.remove(7, "mc2", true) }
        assertTrue(b.category in gateway.deleted && b.status in gateway.deleted)
    }

    @Test
    fun anOldPerServerStatusChannelGetsANewMessageInTheSharedOne() {
        init(game())
        // an old row: its own category and status channel with a text message
        repo.put(GameChannels(7, "mc1", category = 1, console = 2, logs = 3, chat = 4, status = 5, statusMessage = 6))
        setup()
        // the fake keeps ids it knows (like the real one, which moves the channel in), so the message stays and is edited
        assertEquals(6L, repo.get(7, "mc1")!!.statusMessage)
        assertTrue(gateway.edits.any { it.second == 6L })
    }

    @Test
    fun joinsAndLeavesShowInChatUnlessSwitchedOff() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        gateway.embeds.clear()
        service.onEvent(Message.PlayerLeave(Presence(GameId("mc1"), Identity(minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Alex"))))
        eventually { gateway.embeds.count { it.first == row.chat } == 1 }
        assertTrue(gateway.embeds.single { it.first == row.chat }.second.title.endsWith("Alex left the game"))
        service.logEvents = { GameLogType.ALL and GameLogType.CHAT_JOINS.bit.inv() }
        gateway.embeds.clear()
        service.onEvent(Message.PlayerJoin(Presence(GameId("mc1"), Identity(minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Alex"))))
        eventually { gateway.embeds.isNotEmpty() }
        assertTrue(gateway.embeds.none { it.first == row.chat }, "off: only #logs shows the join")
    }

    @Test
    fun chatJoinsToggleIsStoredPerGuildAndOnByDefault() {
        val db = openTempDb(tmp)
        val logs = net.polarsystems.polarbot.db.GameLogRepo(db)
        assertTrue(logs.events(1) and GameLogType.CHAT_JOINS.bit != 0)
        logs.set(1, GameLogType.CHAT_JOINS, false)
        assertEquals(0, logs.events(1) and GameLogType.CHAT_JOINS.bit)
        assertTrue(logs.events(2) and GameLogType.CHAT_JOINS.bit != 0)
        logs.set(1, GameLogType.CHAT_JOINS, true)
        assertEquals(GameLogType.ALL, logs.events(1))
    }

    @Test
    fun gameEventsBecomeEmbedsGatedByToggles() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        fun ev(kind: String, text: String = "x") = Message.GameEventMsg(net.polarsystems.proto.GameEvent(GameId("mc1"), Line.of(32, kind), null, Line.of(64, "Alex"), net.polarsystems.proto.Text.lossy(300, text)))
        gateway.embeds.clear()
        service.onEvent(ev("death", "*fell* <@1>"))
        eventually { gateway.embeds.count { it.first == row.chat } == 1 && gateway.embeds.count { it.first == row.logs } == 1 }
        val log = gateway.embeds.single { it.first == row.logs }.second
        assertTrue(log.title.contains("Death") && "\\<@1\\>" in log.description!!)
        gateway.embeds.clear()
        service.onEvent(ev("command", "/gamemode"))
        service.onEvent(ev("flying_pig"))
        eventually { gateway.embeds.size == 1 } // default: commands off; the unknown kind still renders
        assertEquals("ℹ flying_pig", gateway.embeds.single().second.title)
        service.logEvents = { GameLogType.ALL and (GameLogType.DEATHS.bit or GameLogType.CHAT_DEATHS.bit).inv() or GameLogType.COMMANDS.bit }
        gateway.embeds.clear()
        service.onEvent(ev("death"))
        service.onEvent(ev("command"))
        eventually { gateway.embeds.size == 1 }
        assertTrue(gateway.embeds.single().second.title.contains("Command"))
    }

    @Test
    fun gameEventTogglesDefaultOnExceptCommands() {
        val logs = net.polarsystems.polarbot.db.GameLogRepo(openTempDb(tmp))
        assertEquals(0, logs.events(1) and GameLogType.COMMANDS.bit)
        for (t in GameLogType.entries - GameLogType.COMMANDS) assertTrue(logs.events(1) and t.bit != 0, t.id)
        logs.set(1, GameLogType.COMMANDS, true)
        assertTrue(logs.events(1) and GameLogType.COMMANDS.bit != 0)
    }

    @Test
    fun versionChannelAndIconSendServerSetAndServerIcon() {
        init(game())
        val seen = mutableListOf<Message>()
        manager.answer = { seen += it; Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.STARTING, null, null, null, null)) }
        val icons = net.polarsystems.polarbot.db.GameIconRepo(openTempDb(tmp.resolve("i").also { it.toFile().mkdirs() }))
        service = GameService(repo, gateway, Translator(), CoroutineScope(SupervisorJob() + Dispatchers.Default), icons) { now }.also { it.manager = manager }
        assertTrue("starting" in runBlocking { service.setVersion(7, 5, "Alice", "mc1", "1.21.4") }.lowercase())
        runBlocking { service.setChannel(7, 5, "Alice", "mc1", "nightly") }
        val png = IconImage.process(testImage(200, 100, "png"))
        runBlocking { service.setIcon(7, 5, "Alice", "mc1", png) }
        val (v, c, i) = seen.map { it as Any }
        assertEquals("1.21.4", (v as Message.ServerSetMsg).body.version!!.value)
        assertEquals("nightly", (c as Message.ServerSetMsg).body.channel!!.value)
        assertEquals(java.util.Base64.getEncoder().encodeToString(png), (i as Message.ServerIconMsg).body.png.value)
        assertTrue(icons.get(7, "mc1")!!.contentEquals(png), "kept for the status thumbnail")
        manager.answer = { Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, null, null, null, Text.of(256, "refused: too big"))) }
        runBlocking { service.setIcon(7, 5, "Alice", "mc1", byteArrayOf(9, 9)) }
        assertTrue(icons.get(7, "mc1")!!.contentEquals(png), "a refused icon is not kept")
    }

    private fun withIcons(): net.polarsystems.polarbot.db.GameIconRepo {
        val icons = net.polarsystems.polarbot.db.GameIconRepo(openTempDb(tmp.resolve("i").also { it.toFile().mkdirs() }))
        service = GameService(repo, gateway, Translator(), CoroutineScope(SupervisorJob() + Dispatchers.Default), icons) { now }.also { it.manager = manager }
        return icons
    }

    @Test
    fun channelSwitchMovesRowAndIconToTheNewIdFromTheAnswer() {
        init(game())
        val icons = withIcons()
        setup()
        icons.put(7, "mc1", byteArrayOf(1))
        val before = repo.get(7, "mc1")!!
        manager.answer = { Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.STARTING, null, null, null, Text.of(8, "starting"), channel = Line.of(32, "staging"))) }
        runBlocking { service.setChannel(7, 5, "Alice", "mc1", "staging") }
        assertEquals(null, repo.get(7, "mc1"))
        assertEquals(before.copy(game = "mc1-staging"), repo.get(7, "mc1-staging"))
        assertEquals(1, repo.forGuild(7).size, "no second set of channels")
        assertTrue(icons.get(7, "mc1-staging")!!.contentEquals(byteArrayOf(1)) && icons.get(7, "mc1") == null)
        runBlocking { service.rekey(7, "mc1", "mc1-staging") } // idempotent
        assertEquals(1, repo.forGuild(7).size)
        // a refusal (UNKNOWN) moves nothing
        manager.answer = { Message.ServerStatusMsg(ServerStatus(GameId("mc1-staging"), GameState.UNKNOWN, null, null, null, Text.of(8, "no"), channel = Line.of(32, "rawhide"))) }
        runBlocking { service.setChannel(7, 5, "Alice", "mc1-staging", "rawhide") }
        assertNotNull(repo.get(7, "mc1-staging"))
    }

    @Test
    fun channelSwitchIsFollowedWhenTheGamesListLaterShowsOnlyTheNewId() {
        init(game())
        val icons = withIcons()
        setup()
        icons.put(7, "mc1", byteArrayOf(2))
        manager.answer = { Message.GamesMsg(Games(listOf(game("mc1-nightly")))) }
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1-nightly"), GameState.RUNNING, null, null, null, null)))
        eventually { repo.get(7, "mc1-nightly") != null }
        assertEquals(null, repo.get(7, "mc1"))
        assertEquals(1, repo.forGuild(7).size)
        assertNotNull(icons.get(7, "mc1-nightly"))
    }

    private fun fullLive() = Live(GameState.RUNNING, 3, 20).apply {
        tps1 = 19.5; tps5 = 20.0; tps15 = 20.0; uptime = 3700; uptimeAt = now; version = "1.21.8"; channel = "staging"; address = "play.example.com"
        names = listOf("Alex", "Steve"); kind = GameKind.MINECRAFT
        samples.addLast(Sample(now - 60_000, 2, 19.0)); samples.addLast(Sample(now, 3, 19.5))
    }

    @Test
    fun theCardShowsEverythingTheBridgeReportsAndSaysSoWhenTpsIsMissing() {
        init(game())
        val f = service.statusEmbed("mc1", fullLive(), null)
        val m = f.fields.toMap()
        assertEquals("3/20\nAlex, Steve", m["Players"])
        assertTrue("19.5 / 20.0 / 20.0" in m["TPS"]!!)
        assertEquals("1h 1m", m["Uptime"])
        assertEquals("1.21.8 (staging)", m["Version"])
        assertNotNull(f.chart)
        // an old bridge: players only, but Minecraft still lists TPS as n/a
        val old = service.statusEmbed("mc1", Live(GameState.RUNNING, 1, 20).apply { kind = GameKind.MINECRAFT }, null)
        assertEquals("n/a", old.fields.toMap()["TPS"])
        assertEquals("n/a", old.fields.toMap()["Version"])
        assertFalse(old.fields.any { "PolarBridge" in it.second })
        // a server that reports nothing and a non-Minecraft one hide TPS
        assertTrue(service.statusEmbed("sw", Live(GameState.RUNNING, 1, 8).apply { kind = GameKind.STORMWORKS }, null).fields.none { it.first == "TPS" })
        assertTrue(service.statusEmbed("mc1", null, null).fields.isEmpty())
    }

    private fun consoleAnswer(tps: String? = "TPS from last 1m, 5m, 15m: §a20.0§r, §a*20.0§r, §e18.5", version: String? = "This server is running Paper version 1.21.4-232-main@abc (2025-01-01) (MC: 1.21.4) (Implementing API version 1.21.4-R0.1-SNAPSHOT)") {
        manager.answer = {
            when {
                it is Message.GamesListMsg -> Message.GamesMsg(Games(listOf(game())))
                it is Message.ConsoleCommandMsg && it.body.command.value == "tps" -> tps?.let { t -> Message.ConsoleOutputMsg(net.polarsystems.proto.ConsoleOutput(it.body.game, net.polarsystems.proto.MsgId("r1"), Text.of(2000, t))) } ?: throw ManagerUnavailable("x", code = net.polarsystems.proto.ErrorCode.NOT_FOUND)
                it is Message.ConsoleCommandMsg -> version?.let { v -> Message.ConsoleOutputMsg(net.polarsystems.proto.ConsoleOutput(it.body.game, net.polarsystems.proto.MsgId("r2"), Text.of(2000, v))) } ?: throw ManagerUnavailable("x", code = net.polarsystems.proto.ErrorCode.NOT_FOUND)
                else -> error("unexpected $it")
            }
        }
    }

    private fun consoleRequests() = manager.requests.filterIsInstance<Message.ConsoleCommandMsg>().map { it.body.command.value }

    @Test
    fun anOldBridgeGetsTpsAndVersionFromTheConsoleQuietly() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, 2, 20, null, null)))
        eventually { service.liveFor("mc1")?.state == GameState.RUNNING }
        consoleAnswer()
        gateway.embeds.clear(); gateway.posts.clear(); gateway.edits.clear()
        runBlocking { now += 25_000; service.flushStatus() }
        assertEquals(listOf("tps", "version"), consoleRequests())
        assertEquals(setOf("polarbot-status"), manager.requests.filterIsInstance<Message.ConsoleCommandMsg>().map { it.body.issuer.name.value }.toSet())
        val f = gateway.edits.last().third.fields.toMap()
        assertEquals("20.0 / 20.0 / 18.5\n1m / 5m / 15m", f["TPS"])
        assertEquals("1.21.4", f["Version"])
        assertTrue(gateway.posts.isEmpty() && gateway.embeds.isEmpty(), "nothing goes to #console or #logs")
        assertTrue(gateway.edits.all { it.first == row.status })
        // rate limit: not again before the next refresh; the version only after 30 min
        runBlocking { now += 5_000; service.flushStatus() }
        assertEquals(2, consoleRequests().size)
        runBlocking { now += 25_000; service.flushStatus() }
        assertEquals(listOf("tps", "version", "tps"), consoleRequests())
        runBlocking { now += 31 * 60_000; service.flushStatus() }
        assertEquals("version", consoleRequests().last())
    }

    @Test
    fun aConsoleThatNeverAnswersDoesNotStallTheStatusLoop() {
        init(game())
        setup()
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, 2, 20, null, null)))
        eventually { service.liveFor("mc1")?.state == GameState.RUNNING }
        service.pollBudgetMs = 50
        manager.answer = { Thread.sleep(1500); error("too late") }
        gateway.edits.clear()
        val t0 = System.nanoTime()
        runBlocking { now += 25_000; service.flushStatus() }
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1000, "flushStatus waits only the poll budget")
        assertTrue(gateway.edits.isNotEmpty(), "the card is still refreshed")
    }

    @Test
    fun theStatusFieldWinsAndNoFallbackRunsWhenItIsThere() {
        init(game())
        setup()
        consoleAnswer()
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, 2, 20, null, null, tps1 = 19.0, tps5 = 19.0, tps15 = 19.0, version = Line.of(32, "1.21.8"))))
        eventually { service.liveFor("mc1")?.tps1 == 19.0 }
        runBlocking { now += 25_000; service.flushStatus() }
        assertTrue(consoleRequests().isEmpty(), "no TPS or version poll for a bridge that reports them")
        service.liveFor("mc1")!!.polledTps = Triple(1.0, 1.0, 1.0)
        assertTrue("19.0" in service.statusEmbed("mc1", service.liveFor("mc1"), null).fields.toMap()["TPS"]!!)
    }

    @Test
    fun failedPollsBackOffAndARefusedCapabilityWaitsLongest() {
        init(game())
        setup()
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, 2, 20, null, null)))
        eventually { service.liveFor("mc1")?.state == GameState.RUNNING }
        consoleAnswer(tps = null, version = null)
        runBlocking { service.flushStatus() }
        assertEquals(2, consoleRequests().size)
        runBlocking { now += 25_000; service.flushStatus() } // inside the first back-off (2 refreshes)
        assertEquals(2, consoleRequests().size)
        runBlocking { now += 60_000; service.flushStatus() }
        assertEquals(4, consoleRequests().size)
        assertEquals("n/a", service.statusEmbed("mc1", service.liveFor("mc1"), null).fields.toMap()["TPS"], "n/a only when the field and the fallback both fail")
        manager.answer = { throw ManagerUnavailable("no", code = net.polarsystems.proto.ErrorCode.FORBIDDEN) }
        service.liveFor("mc1")!!.apply { tpsNextAt = 0 }
        runBlocking { now += 10 * 60_000; service.flushStatus() }
        assertTrue(service.liveFor("mc1")!!.tpsNextAt - now >= 29 * 60_000, "no console capability: asked again only rarely")
    }

    @Test
    fun parsersTakeColoursAsterisksAndRefuseGarbage() {
        assertEquals(Triple(20.0, 20.0, 20.0), parseTps("TPS from last 1m, 5m, 15m: 20.0, 20.0, 20.0"))
        assertEquals(Triple(20.0, 19.5, 18.0), parseTps("§6TPS from last 1m, 5m, 15m: §a*20.0§r, §a19.5§r,§e 18"))
        assertEquals(Triple(20.0, 20.0, 20.0), parseTps("\u001B[33mTPS from last 1m, 5m, 15m: \u001B[32m*21.3\u001B[0m, 20.0, 20.0"), "above 20 is capped")
        assertEquals(null, parseTps("Unknown command. Type \"/help\" for help."))
        assertEquals(null, parseTps("TPS from last 1m, 5m, 15m: 20.0, 20.0"))
        assertEquals(null, parseTps("TPS from last 1m, 5m, 15m:"))
        assertEquals(null, parseTps(""))
        assertEquals("1.21.4", parseMcVersion("This server is running Paper version 1.21.4-232-main@abc (2025-01-01) (MC: 1.21.4) (Implementing API version 1.21.4-R0.1-SNAPSHOT)"))
        assertEquals("1.21.8", parseMcVersion("§fThis server is running Paper version 1.21.8-1-main@x (MC: 1.21.8)"))
        assertEquals(null, parseMcVersion("Unknown command"))
        assertEquals(null, parseMcVersion("(MC: \n1.2)"))
    }

    @Test
    fun versionParserHandlesRealPaperOutputs() {
        val paper = "Checking version, please wait...\n§fThis server is running Paper version 1.21.4-123-main@abc1234 (2025-02-01T10:00:00Z) (Implementing API version 1.21.4-R0.1-SNAPSHOT)\nYou are running the latest version"
        assertEquals("1.21.4", parseMcVersion(paper))
        assertEquals("1.21.4", parseMcVersion("§6This server is running Paper version git-Paper-123 (MC: 1.21.4) (Implementing API version 1.21.4-R0.1-SNAPSHOT)"))
        assertEquals("1.21", parseMcVersion("This server is running Paper version 1.21-130-main@x (2024)"))
        assertEquals(null, parseMcVersion("Checking version, please wait..."))
        assertEquals(null, parseMcVersion("Unknown command"))
        assertTrue(stillChecking("Checking version, please wait...") && !stillChecking(paper))
    }

    @Test
    fun versionIsAskedAgainWhenTheFirstAnswerIsOnlyChecking() {
        init(game())
        setup()
        service.pollRetryMs = 1
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, 2, 20, null, null, tps1 = 20.0, tps5 = 20.0, tps15 = 20.0)))
        eventually { service.liveFor("mc1")?.tps1 == 20.0 }
        var versionAsks = 0
        manager.answer = {
            versionAsks++
            Message.ConsoleOutputMsg(net.polarsystems.proto.ConsoleOutput(GameId("mc1"), net.polarsystems.proto.MsgId("r"), Text.of(2000, if (versionAsks == 1) "Checking version, please wait..." else "§fThis server is running Paper version 1.21.8-5-main@a (2025) (Implementing API version 1.21.8-R0.1-SNAPSHOT)")))
        }
        runBlocking { now += 25_000; service.flushStatus() }
        assertEquals(2, versionAsks)
        assertEquals("1.21.8", service.liveFor("mc1")!!.polledVersion)
    }

    @Test
    fun identicalJoinsAndLeavesWithinFiveSecondsAreDroppedButAReconnectIsNot() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        val id = Identity(minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5"))
        fun cards() = gateway.embeds.count { it.first == row.chat }
        fun join() = service.onEvent(Message.PlayerJoin(Presence(GameId("mc1"), id, Line.of(64, "Alex"))))
        fun leave() = service.onEvent(Message.PlayerLeave(Presence(GameId("mc1"), id, Line.of(64, "Alex"))))
        gateway.embeds.clear()
        join(); join()
        eventually { cards() >= 1 }
        runBlocking { delay(150) }
        assertEquals(1, cards(), "the duplicate join is dropped")
        leave(); join()
        eventually { cards() == 3 }
        now += 6_000
        join()
        eventually { cards() == 4 }
    }

    @Test
    fun theCardAlwaysHasTwoChartPanels() {
        init(game())
        val none = service.statusEmbed("mc1", Live(GameState.RUNNING).apply { kind = GameKind.MINECRAFT }, null).chart
        assertNotNull(none, "a chart even before any sample")
        val img = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(none))
        assertEquals(StatusChart.height(2) * StatusChart.SCALE, img.height, "Players and TPS panels")
        val sw = service.statusEmbed("sw", Live(GameState.RUNNING).apply { kind = GameKind.STORMWORKS }, null).chart!!
        assertEquals(StatusChart.height(1) * StatusChart.SCALE, javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(sw)).height)
    }

    @Test
    fun theCardIsPlainEnglishWithoutDiscordTimestampStyles() {
        init(game())
        val e = service.statusEmbed("mc1", fullLive(), null)
        assertTrue(Regex("Updated \\d\\d:\\d\\d:\\d\\d UTC").containsMatchIn(e.description!!), e.description)
        assertFalse(listOf(e.title, e.description, e.footer).plus(e.fields.flatMap { listOf(it.first, it.second) }).any { it?.contains("<t:") == true })
    }

    @Test
    fun aLiveGameWithoutReportedUptimeCountsFromTheFirstSighting() {
        init(game())
        setup()
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, 1, 20, null, null)))
        eventually { service.statusEmbed("mc1", service.liveFor("mc1"), null).fields.any { it.first == "Uptime" } }
    }

    @Test
    fun aDeletedCardIsPostedAgainAtStartupAndTheNewIdIsStored() {
        init(game())
        setup()
        val old = repo.get(7, "mc1")!!
        gateway.editWorks = false // Discord says the message is gone
        gateway.embeds.clear()
        service.onConnected()
        eventually { repo.get(7, "mc1")!!.statusMessage != old.statusMessage }
        assertEquals(1, gateway.embeds.count { it.first == old.status })
        gateway.editWorks = true
        gateway.edits.clear()
        runBlocking { now += 60_000; service.liveFor("mc1")!!.dirty = true; service.flushStatus() }
        assertEquals(repo.get(7, "mc1")!!.statusMessage, gateway.edits.single().second, "the new message is the one edited from now on")
    }

    @Test
    fun setupAndStartupRemoveOnlyTheBotsStrayMessagesFromStatus() {
        init(game(), game("mc2"))
        setup()
        val rows = repo.forGuild(7)
        val (channel, keep) = gateway.cleaned.last()
        assertEquals(rows.first().status, channel)
        assertEquals(rows.mapNotNull { it.statusMessage }.toSet(), keep, "one card per server is kept, everything else of the bot goes")
        gateway.cleaned.clear()
        service.onConnected()
        eventually { gateway.cleaned.isNotEmpty() }
        assertEquals(keep, gateway.cleaned.last().second)
    }

    @Test
    fun avatarIsTheHeadByUuidThenByNameThenTheLogo() {
        assertEquals("https://mc-heads.net/avatar/u-u-i-d/128", headUrl("u-u-i-d", "Steve", 128))
        assertEquals("https://mc-heads.net/avatar/Steve/128", headUrl(null, "Steve", 128))
        assertEquals(LOGO_URL, headUrl(null, "not a name!", 128))
        assertEquals(LOGO_URL, headUrl(null, null, 128))
    }

    @Test
    fun addressIsValidatedSentAndShownOnTheStatusCardOnlyWhenSet() {
        init(game())
        val seen = mutableListOf<Message>()
        manager.answer = { seen += it; Message.ServerStatusMsg(ServerStatus(GameId("mc1"), GameState.RUNNING, null, null, null, null, address = Line.of(64, "play.example.com:25566"))) }
        runBlocking { service.setAddress(7, 5, "Alice", "mc1", " Play.Example.com:25566 ") }
        assertEquals("play.example.com:25566", (seen.single() as Message.ServerAddressMsg).body.address!!.value)
        runBlocking { service.setAddress(7, 5, "Alice", "mc1", "none") }
        assertEquals(null, (seen.last() as Message.ServerAddressMsg).body.address)
        for (bad in listOf("bad host", "a_b.example", "x:0", "x:99999", "-a.example", "a".repeat(65), "http://x")) {
            assertEquals("err-game-address-bad", assertFailsWith<ModException> { runBlocking { service.setAddress(7, 5, "Alice", "mc1", bad) } }.key, bad)
        }
        assertEquals(2, seen.size, "invalid ones are never sent")
        assertTrue(service.statusEmbed("mc1", Live(GameState.RUNNING).apply { address = "play.example.com" }, null).fields.any { it.first == "Address" && "play.example.com" in it.second })
        assertTrue(service.statusEmbed("mc1", Live(GameState.RUNNING), null).fields.none { it.first == "Address" })
    }

    @Test
    fun aRefusedPermissionIsExplained() {
        init(game())
        manager.answer = { throw ManagerUnavailable("forbidden", code = net.polarsystems.proto.ErrorCode.FORBIDDEN) }
        assertEquals("err-game-forbidden", assertFailsWith<ModException> { runBlocking { service.setAddress(7, 5, "Alice", "mc1", "x.example") } }.key)
    }

    @Test
    fun createKeepsTheIconUnderTheIdTheManagerAnswered() {
        init(game())
        val icons = withIcons()
        manager.answer = { Message.ServerStatusMsg(ServerStatus(GameId("new-staging"), GameState.STARTING, null, null, null, null)) }
        runBlocking { service.create(7, 5, "Alice", "new", "latest", 4, "staging", byteArrayOf(1, 2, 3)) }
        assertNotNull(icons.get(7, "new-staging"))
        assertEquals(null, icons.get(7, "new"))
    }

    @Test
    fun createCarriesChannelAndIcon() {
        init(game())
        var sent: Message.ServerCreateMsg? = null
        manager.answer = { sent = it as Message.ServerCreateMsg; Message.ServerStatusMsg(ServerStatus(GameId("new"), GameState.STARTING, null, null, null, null)) }
        runBlocking { service.create(7, 5, "Alice", "new", "latest", 4, "staging", byteArrayOf(1, 2, 3)) }
        assertEquals("staging", sent!!.body.channel!!.value)
        assertEquals("AQID", sent!!.body.icon!!.value)
    }

    @Test
    fun discordChatGoesToTheGameWithTheDiscordIdentityAndIsRateLimited() {
        init(game())
        setup()
        val chat = repo.get(7, "mc1")!!.chat!!
        runBlocking {
            service.onMessage(msg(chat, "hello\nthere  world"))
            service.onMessage(msg(chat, "from a bot", bot = true))
            service.onMessage(msg(999, "not a game channel"))
            service.onMessage(msg(chat, "   "))
        }
        val c = (manager.sent.single() as Message.ChatMsg).body
        assertEquals("hello there world", c.text.value)
        assertEquals(Origin.DISCORD, c.origin)
        assertEquals(DiscordId("5"), c.author.discord)
        assertEquals(GameId("mc1"), c.game)
        runBlocking { repeat(10) { service.onMessage(msg(chat, "spam $it")) } }
        assertEquals(5, manager.sent.size, "5 messages per 10 s per user")
        now += 11_000
        runBlocking { service.onMessage(msg(chat, "again")) }
        assertEquals(6, manager.sent.size)
    }

    private fun consoleSetup(): Long {
        init(game())
        setup()
        manager.answer = { m ->
            if (m is Message.ConsoleCommandMsg) Message.ConsoleOutputMsg(ConsoleOutput(m.body.game, MsgId("r"), Text.of(8192, "ok token=hunter2 ``` end"))) else error("unexpected $m")
        }
        gateway.posts.clear()
        return repo.get(7, "mc1")!!.console!!
    }

    @Test
    fun consoleRunsAnAdminsMessageAndPostsTheMaskedAnswer() {
        val console = consoleSetup()
        runBlocking { service.onMessage(msg(console, "say hi")) }
        val cmd = (manager.requests.last() as Message.ConsoleCommandMsg).body
        assertEquals("say hi", cmd.command.value)
        assertEquals(DiscordId("5"), cmd.issuer.identity!!.discord)
        val (echoChannel, echo) = gateway.posts.first()
        assertEquals(repo.get(7, "mc1")!!.console, echoChannel)
        assertTrue("Alice" in echo && "say hi" in echo, "the echo says who ran what: $echo")
        val out = gateway.posts.last().second
        assertTrue(out.startsWith("```\n") && out.endsWith("\n```"), out)
        assertTrue("hunter2" !in out && "[hidden]" in out && out.removeSurrounding("```\n", "\n```").contains("```").not(), out)
    }

    @Test
    fun consoleIgnoresNonAdminsBotsAndRefusesMultiLineOrOversizedCommands() {
        val console = consoleSetup()
        runBlocking {
            service.onMessage(msg(console, "stop", admin = false))
            service.onMessage(msg(console, "stop", bot = true))
        }
        assertTrue(manager.requests.none { it is Message.ConsoleCommandMsg })
        runBlocking {
            service.onMessage(msg(console, "say a\nstop"))
            service.onMessage(msg(console, "x".repeat(1025)))
            service.onMessage(msg(console, "say a\u0000b"))
            service.onMessage(msg(console, "say a\u2028stop"))
        }
        assertTrue(manager.requests.none { it is Message.ConsoleCommandMsg })
        assertEquals(4, gateway.posts.size, "every refusal is answered (and nothing is echoed)")
    }

    @Test
    fun consoleIsRateLimitedPerUserAndCapsTheAnswer() {
        val console = consoleSetup()
        manager.answer = { m -> Message.ConsoleOutputMsg(ConsoleOutput((m as Message.ConsoleCommandMsg).body.game, MsgId("r"), Text.of(8192, "y".repeat(8000)))) }
        runBlocking { repeat(5) { service.onMessage(msg(console, "list")) } }
        assertEquals(3, manager.requests.count { it is Message.ConsoleCommandMsg })
        assertTrue(gateway.posts.all { it.second.length <= 2000 })
        assertEquals(3, gateway.files.size, "long output is attached as a file, not pasted")
    }

    @Test
    fun consoleReportsAnUnreachableManager() {
        val console = consoleSetup()
        manager.answer = { throw ManagerUnavailable("no console host connected for this game", net.polarsystems.proto.ErrorCode.NOT_FOUND) }
        runBlocking { service.onMessage(msg(console, "list")) }
        assertTrue("offline" in gateway.posts.last().second)
        manager.answer = { throw ManagerUnavailable("no answer in time", timeout = true) }
        runBlocking { now += 11_000; service.onMessage(msg(console, "list")) }
        assertTrue("in time" in gateway.posts.last().second)
        manager.answer = { throw ManagerUnavailable("nope", net.polarsystems.proto.ErrorCode.FORBIDDEN) }
        runBlocking { now += 11_000; service.onMessage(msg(console, "list")) }
        assertTrue("Not permitted" in gateway.posts.last().second)
    }

    @Test
    fun controlAndStatusUseTheManager() {
        init(game())
        manager.answer = { m ->
            val c = (m as Message.ServerControlMsg).body
            Message.ServerStatusMsg(ServerStatus(c.game, GameState.STARTING, null, null, MsgId("x"), null))
        }
        val text = runBlocking { service.control(7, "mc1", ControlAction.START) }
        assertTrue("Starting" in text, text)
        assertEquals("err-game-unknown", assertFailsWith<ModException> { runBlocking { service.control(7, "Bad Id!", ControlAction.STOP) } }.key)
        manager.answer = { throw ManagerUnavailable("down") }
        assertEquals("err-game-manager", assertFailsWith<ModException> { runBlocking { service.status(7, null) } }.key)
    }

    @Test
    fun createSendsTheRequestWithTheIssuerAndShowsTheAnswer() {
        init(game())
        var sent: Message.ServerCreateMsg? = null
        manager.answer = { m ->
            sent = m as Message.ServerCreateMsg
            Message.ServerStatusMsg(ServerStatus(m.body.game, GameState.STARTING, null, null, MsgId("x"), null))
        }
        val text = runBlocking { service.create(7, 42, "Alice", "mc2", "1.21.4", 6) }
        assertTrue("Starting" in text, text)
        val b = sent!!.body
        assertEquals(listOf("mc2", "paper", "1.21.4", "6", "Alice", "42"), listOf(b.game.value, b.type.wire, b.version.value, b.memoryGb.toString(), b.issuer.name.value, b.issuer.identity!!.discord!!.value))
        assertEquals("err-game-create-bad", assertFailsWith<ModException> { runBlocking { service.create(7, 42, "Alice", "Bad Id!", "latest", 4) } }.key)
        assertEquals("srvmk:99999999999999999999:${"a".repeat(32)}:1.21.4:16".length < 100, true)
        assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.commands.serverRequiredLevel("create"))
    }

    @Test
    fun aLinkedManagerServesOnlyItsOwnGuild() {
        init(game())
        val own = FakeManager().also { m -> m.answer = { if (it is Message.GamesListMsg) Message.GamesMsg(Games(listOf(game("own")))) else error("unexpected $it") } }
        service.attach(8, own)
        runBlocking { service.setup(8, null, null, emptyList(), emptyList()) }
        assertEquals(listOf("own"), repo.forGuild(8).map { it.game }, "guild 8 sees its own manager's games")
        assertTrue(manager.requests.isEmpty(), "the legacy manager is not asked for a guild with a link")
        setup() // guild 7 has no link: the legacy manager
        assertEquals(listOf("mc1"), repo.forGuild(7).map { it.game })
        val chat8 = repo.get(8, "own")!!.chat!!
        runBlocking { service.onMessage(Incoming(8, chat8, 5, "Alice", false, "hi") { true }) }
        assertEquals(1, own.sent.size)
        assertTrue(manager.sent.isEmpty())
        // an event of the link reaches guild 8 only
        gateway.embeds.clear()
        service.onEvent(Message.PlayerJoin(Presence(GameId("own"), Identity(minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Zed"))), 8)
        eventually { gateway.embeds.isNotEmpty() }
        assertTrue(gateway.embeds.toList().all { it.first in repo.get(8, "own")!!.let { r -> setOf(r.logs, r.chat) } })
        service.onEvent(Message.ServerStatusMsg(ServerStatus(GameId("own"), GameState.RUNNING, 3, 20, null, null)), 8)
        eventually { service.liveFor("own", 8)?.state == GameState.RUNNING }
        service.detach(8, own)
        assertEquals(GameState.UNKNOWN, service.liveFor("own", 8)?.state, "the card of a dropped link is cleared, not frozen")
        assertTrue("mc1" in runBlocking { service.status(8, null) }, "without its link a guild falls back to the [manager url] one")
    }

    @Test
    fun logEventTypesFollowTheGuildsSettingsAndModerationAndScanHitsAreEmbeds() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        val logRepo = net.polarsystems.polarbot.db.GameLogRepo(net.polarsystems.polarbot.db.openTempDb(tmp))
        gateway.embeds.clear()
        val ban = Message.ModerationMsg(net.polarsystems.proto.Moderation(net.polarsystems.proto.ModAction.BAN, Identity(minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Text.of(512, "griefing"), null, net.polarsystems.proto.Issuer(Line.of(64, "Mod")), Origin.DISCORD, GameId("mc1")))
        service.onEvent(ban)
        service.onEvent(Message.ScanReportMsg(net.polarsystems.proto.ScanReport(Origin.MINECRAFT, GameId("mc1"), Identity(minecraft = net.polarsystems.proto.MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Griefer"), Text.of(100, "free nitro"), 90, listOf(Line.of(64, "scam phrase")))))
        eventually { gateway.embeds.size == 2 }
        assertTrue(gateway.embeds.any { "ban" in it.second.title && it.second.fields.any { f -> f.second == "griefing" } })
        assertTrue(gateway.embeds.any { "Chat filter" in it.second.title && it.second.fields.any { f -> f.second == "90/100" } })
        service.logEvents = { guild -> logRepo.events(guild) }
        assertTrue("✅ join" in runBlocking { service.logSettings(7, null, null, logRepo) })
        assertTrue("⬜ moderation" in runBlocking { service.logSettings(7, net.polarsystems.polarbot.db.GameLogType.MODERATION, false, logRepo) })
        gateway.embeds.clear()
        service.onEvent(ban)
        runBlocking { delay(200) }
        assertTrue(gateway.embeds.isEmpty(), "moderation is switched off for this guild")
        assertEquals("err-game-log-enabled", assertFailsWith<ModException> { runBlocking { service.logSettings(7, net.polarsystems.polarbot.db.GameLogType.JOIN, null, logRepo) } }.key)
        assertEquals("1h 1m", duration(3_660)); assertEquals("2d 3h", duration(2 * 86_400L + 3 * 3_600)); assertEquals("5s", duration(5))
    }

    @Test
    fun serverEmbedsShowUptimeInRealUnitsAndDiscordScanHitsStayInTheirGuild() {
        init(game())
        setup()
        val row = repo.get(7, "mc1")!!
        fun status(state: GameState, players: Long? = null) = Message.ServerStatusMsg(ServerStatus(GameId("mc1"), state, players, null, null, null))
        service.onEvent(status(GameState.STOPPED))
        eventually { true }
        runBlocking { delay(100) }
        service.onEvent(status(GameState.RUNNING, 3))
        runBlocking { delay(100) }
        gateway.embeds.clear()
        now += 2 * 3_600_000L + 60_000
        service.onEvent(status(GameState.STOPPED))
        eventually { gateway.embeds.isNotEmpty() }
        val fields = gateway.embeds.single().second.fields.toMap()
        assertEquals("2h 1m", fields["Uptime"])
        assertEquals("3", fields["Players at the end"])
        gateway.embeds.clear()
        service.onEvent(Message.ScanReportMsg(net.polarsystems.proto.ScanReport(Origin.DISCORD, GameId("mc1"), Identity(discord = DiscordId("1")), Line.of(64, "Someone"), Text.of(100, "free nitro"), 95, emptyList())))
        runBlocking { delay(200) }
        assertTrue(gateway.embeds.isEmpty(), "a blocked Discord message belongs to its own guild")
        assertEquals(row.logs, row.logs)
    }

    @Test
    fun consoleOutputHidesIpv6ButKeepsClockTimes() {
        assertEquals("[hidden] and [hidden] at 12:30:45", maskMore("2001:db8:0:0:0:0:0:1 and fe80::1ff:fe23:4567:890a at 12:30:45"))
        assertEquals("from [hidden]", maskMore("from ::1"))
    }

    @Test
    fun aGuildWithALinkNeverFallsBackToTheLegacyManager() {
        init(game())
        service.hasLink = { it == 8L }
        assertEquals("err-game-manager", assertFailsWith<ModException> { runBlocking { service.status(8, null) } }.key, "its manager is offline")
        assertTrue(manager.requests.isEmpty(), "the legacy manager is not asked")
        assertTrue("mc1" in runBlocking { service.status(7, null) }, "a guild without a link uses it")
        service.legacyGuilds = setOf(9L)
        assertEquals("err-game-manager", assertFailsWith<ModException> { runBlocking { service.status(7, null) } }.key, "the allowlist excludes guild 7")
    }

    @Test
    fun webhookNamesCannotPassForStaffOrTheBot() {
        for (n in listOf("Admin", "polarbot", "Moderator", "OWNER")) assertTrue(webhookName(n).endsWith("(game)"), n)
        assertEquals("Administrator Steve", webhookName("Administrator Steve"))
    }

    @Test
    fun aSuccessfulLinkSendsTheMembersStaffRanksAndRoleChangesDoToo() {
        init(game())
        gateway.staff = mapOf(5L to listOf("admin"))
        manager.answer = { net.polarsystems.proto.Message.LinkResultMsg(net.polarsystems.proto.LinkResult(MsgId("x"), true, Identity(discord = DiscordId("5")), null)) }
        runBlocking { service.link(7, 5, "Alice", "1234567890") }
        fun ranks() = manager.sent.filterIsInstance<Message.RanksUpdateMsg>().map { it.body.identity.discord!!.value to it.body.ranks.map { r -> r.value } }
        assertEquals(listOf("5" to listOf("admin")), ranks())
        gateway.staff = emptyMap() // demoted: an empty list clears them in the game
        runBlocking { service.syncRanks(7, 5) }
        assertEquals(listOf("5" to listOf("admin"), "5" to emptyList()), ranks())
        // a refused link sends nothing
        manager.answer = { net.polarsystems.proto.Message.LinkResultMsg(net.polarsystems.proto.LinkResult(MsgId("x"), false, null, Text.of(512, "bad"))) }
        runBlocking { service.link(7, 6, "Bob", "1234567890") }
        assertEquals(2, ranks().size)
    }

    @Test
    fun aRankRevocationMissedWhileTheManagerWasOfflineIsSentOnReconnect() {
        init(game())
        gateway.staff = mapOf(5L to listOf("admin"))
        runBlocking { service.syncRanks(7, 5) }
        manager.up = false
        gateway.staff = emptyMap()
        runBlocking { service.syncRanks(7, 5) }
        manager.up = true
        manager.answer = { Message.GamesMsg(Games(emptyList())) }
        service.onConnected()
        eventually { manager.sent.filterIsInstance<Message.RanksUpdateMsg>().any { it.body.ranks.isEmpty() } }
    }

    @Test
    fun linkRefusesAMalformedCodeBeforeAskingTheManager() {
        init(game())
        assertEquals("err-link-code", assertFailsWith<ModException> { runBlocking { service.link(7, 5, "Alice", "12ab") } }.key)
        assertTrue(manager.requests.isEmpty())
    }
}

class OverwritesTest {
    private fun ow(kind: ChannelKind, public: Boolean = true) = overwrites(kind, public, everyone = 1, bot = 9, mods = listOf(2, 3), admins = listOf(3))

    @Test
    fun consoleIsAdminsAndTheBotOnly() {
        val o = ow(ChannelKind.CONSOLE)
        assertEquals(setOf(1L, 3L, 9L), o.map { it.id }.toSet())
        assertTrue(Permission.VIEW_CHANNEL in o.single { it.id == 1L }.deny)
        assertTrue(Permission.MESSAGE_SEND in o.single { it.id == 3L }.allow)
        assertTrue(o.none { it.id == 2L }, "a plain Mod role has no access to the console")
        for (public in listOf(true, false)) assertTrue(Permission.VIEW_CHANNEL in ow(ChannelKind.CONSOLE, public).single { it.id == 1L }.deny)
    }

    @Test
    fun logsAreReadOnlyForMods() {
        val o = ow(ChannelKind.LOGS)
        assertTrue(Permission.VIEW_CHANNEL in o.single { it.id == 1L }.deny)
        assertTrue(Permission.VIEW_CHANNEL in o.single { it.id == 2L }.allow && Permission.MESSAGE_SEND in o.single { it.id == 2L }.deny)
    }

    @Test
    fun chatAndStatusFollowThePublicChoice() {
        assertTrue(Permission.MESSAGE_SEND in ow(ChannelKind.CHAT).single { it.id == 1L }.allow)
        assertTrue(Permission.VIEW_CHANNEL in ow(ChannelKind.CHAT, false).single { it.id == 1L }.deny)
        assertTrue(Permission.VIEW_CHANNEL in ow(ChannelKind.CHAT, false).single { it.id == 2L }.allow)
        val status = ow(ChannelKind.STATUS)
        assertTrue(Permission.VIEW_CHANNEL in status.single { it.id == 1L }.allow && Permission.MESSAGE_SEND in status.single { it.id == 1L }.deny)
        assertTrue(Permission.VIEW_CHANNEL in ow(ChannelKind.STATUS, false).single { it.id == 1L }.deny)
        for (k in ChannelKind.entries) assertFalse(ow(k).single { it.id == 9L }.role, "the bot is a member overwrite")
    }
}
