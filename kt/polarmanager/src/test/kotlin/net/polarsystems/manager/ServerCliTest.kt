package net.polarsystems.manager

import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.CHANNELS
import net.polarsystems.manager.games.CreateRefused
import net.polarsystems.manager.games.GameFacts
import net.polarsystems.manager.games.SetRequest
import net.polarsystems.manager.games.baseId
import net.polarsystems.manager.games.channelOf
import net.polarsystems.manager.games.idFor
import net.polarsystems.manager.games.normalizeIcon
import net.polarsystems.manager.games.CreateRequest
import net.polarsystems.manager.games.GameCreator
import net.polarsystems.manager.games.parseMemoryGb
import net.polarsystems.manager.games.runServerCommand
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerCliTest {
    private val dir: Path = Files.createTempDirectory("cli")
    private val config = Config.fromToml(TEST_CONFIG.replace("[[games]]\nid = \"mc1\"", "[database]\npath = \"${dir.resolve("m.db")}\"\n\n[[games]]\nid = \"mc1\""))
    private val spool = dir.resolve("create")
    private val statusDir = Files.createDirectories(dir.resolve("status"))
    private val creator = GameCreator(spool, statusDir, isGame = { n -> config.games.any { it.id.value == n && it.kind == net.polarsystems.manager.config.GameKind.MINECRAFT } }) { n -> config.games.any { it.id.value == n } || config.clients.any { it.name.value == n } }
    private val out = mutableListOf<String>()
    private val err = mutableListOf<String>()

    private fun run(vararg rest: String, eula: Boolean = false, interactive: Boolean = false, answer: String? = null, fake: FakeControl = FakeControl("inactive"), memory: String? = null, port: String? = null, version: String? = null, channel: String? = null, icon: String? = null, address: String? = null) =
        runServerCommand(rest.toList(), config, null, version, memory, port, eula, out::add, err::add, { answer }, fake, "cli:alice", interactive, creator, pollMs = 1, timeoutSecs = 2, channel = channel, icon = icon, address = address)

    @Test
    fun serverAdminAddsListsAndRemovesLocalRanks() {
        assertEquals(0, run("admin", "add", "mc1", "Notch"))
        assertEquals(0, run("admin", "add", "mc1", "Alex", "moderator"))
        out.clear(); assertEquals(0, run("admin", "list", "mc1"))
        assertEquals(listOf("Alex\tmoderator", "Notch\tadmin"), out)
        assertEquals(listOf("admin"), net.polarsystems.manager.db.Store.open(config.database.path).serverRanks("mc1", "notch"))
        assertEquals(0, run("admin", "remove", "mc1", "notch"))
        assertEquals(1, run("admin", "remove", "mc1", "notch")) // nothing left
        assertEquals(1, run("admin", "add", "nope", "Notch")) // unknown server
        assertEquals(2, run("admin", "add", "mc1", "bad name!"))
        assertEquals(2, run("admin", "add", "mc1", "Steve", "owner")) // only admin or moderator
        assertEquals(2, run("admin", "list", "mc1", "Steve"))
    }

    @Test
    fun memoryParsing() {
        assertEquals(listOf(4, 4, 16, null, null, null), listOf("4G", "4g", "16", "0G", "65G", "4 --x").map(::parseMemoryGb))
    }

    @Test
    fun creatorWritesTheRequestAndRefusesBadOrExistingNames() {
        creator.submit(CreateRequest("mc2", "1.21.4", 8, 25570), "bot:alice", true)
        assertEquals("id=mc2\ntype=paper\nversion=1.21.4\nmemory_gb=8\nport=25570\neula=accepted\nactor=bot:alice\n", Files.readString(spool.resolve("mc2.req")))
        for ((r, eula) in listOf(
            CreateRequest("mc3") to false, CreateRequest("../x") to true, CreateRequest("MC3") to true, CreateRequest("-a") to true, CreateRequest("a_b") to true,
            CreateRequest("mc3", version = "1.21;x") to true, CreateRequest("mc3", memoryGb = 0) to true, CreateRequest("mc3", port = 80) to true,
            CreateRequest("mc1") to true, CreateRequest("bot") to true, CreateRequest("mc2") to true,
        )) assertFailsWith<CreateRefused>(r.toString()) { creator.submit(r, "x", eula) }
        assertTrue(Files.list(spool).use { it.map { p -> p.fileName.toString() }.toList() } == listOf("mc2.req"), "refusals leave nothing behind")
        val actor = "a\nb=c"
        creator.submit(CreateRequest("mc4"), actor, true)
        assertTrue("actor=abc\n" in Files.readString(spool.resolve("mc4.req")) && "\nb=c" !in Files.readString(spool.resolve("mc4.req")))
        assertNull(creator.status("mc4"))
        Files.writeString(statusDir.resolve("mc4.status"), "running\n")
        assertEquals("running", creator.status("mc4"))
        assertNull(creator.status("../etc/passwd"))
    }

    private fun png() = normalizeIcon(testPicture(100, 100))

    @Test
    fun channelsRenameTheIdAndOnlyNonStableOnesCarryASuffix() {
        assertEquals(listOf("stable", "staging", "nightly", "rawhide", "stable"), listOf("mc3", "mc3-staging", "mc4-nightly", "mc5-rawhide", "my-staging-x").map(::channelOf))
        assertEquals(listOf("mc3", "mc3", "mc4", "mc5", "my-staging-x"), listOf("mc3", "mc3-staging", "mc4-nightly", "mc5-rawhide", "my-staging-x").map(::baseId))
        assertEquals(listOf("mc3", "mc3-staging", "mc3-nightly", "mc3-rawhide"), CHANNELS.map { idFor("mc3-rawhide", it) })
    }

    @Test
    fun createWithAChannelAndAnIconQueuesTheSuffixedNameAndTheIconFirst() {
        assertEquals("mc3-staging", creator.submit(CreateRequest("mc3", channel = "staging", icon = png()), "cli:alice", true))
        val req = Files.readString(spool.resolve("mc3-staging.req"))
        assertTrue("id=mc3-staging\n" in req && "channel=staging\nicon=yes\nactor=cli:alice\n" in req, req)
        assertTrue(Files.readAllBytes(spool.resolve("mc3-staging.icon")).size in 33..65536)
        assertEquals("mc4", creator.submit(CreateRequest("mc4"), "x", true), "stable: no suffix and no channel line")
        assertTrue("channel=" !in Files.readString(spool.resolve("mc4.req")))
        for (r in listOf(
            CreateRequest("mc5", channel = "beta"), CreateRequest("mc5", channel = "staging;x"), CreateRequest("mc5-staging"), // a staging name needs --channel staging
            CreateRequest("a".repeat(30), channel = "nightly"), // 30 + "-nightly" is longer than 32
            CreateRequest("mc6", icon = ByteArray(10)), CreateRequest("mc6", icon = ByteArray(70_000) { 1 }),
            CreateRequest("mc6", icon = testPicture(64, 64, "jpg")), // not normalised: not even a PNG
            CreateRequest("mc1", channel = "stable"),
        )) assertFailsWith<CreateRefused>(r.toString()) { creator.submit(r, "x", true) }
        assertTrue(!Files.exists(spool.resolve("mc5.req")) && !Files.exists(spool.resolve("mc6.req")) && !Files.exists(spool.resolve("mc6.icon")))
    }

    @Test
    fun setValidatesEverythingBeforeWritingAndReportsTheNewId() {
        assertEquals("mc1", creator.submitSet(SetRequest("mc1", version = "1.21.4"), "cli:alice"))
        assertEquals("id=mc1\nop=set\nversion=1.21.4\nactor=cli:alice\n", Files.readString(spool.resolve("mc1.req")))
        Files.delete(spool.resolve("mc1.req"))
        creator.submitSet(SetRequest("mc1", version = "1.21.4", noBackup = true), "x")
        assertEquals("id=mc1\nop=set\nversion=1.21.4\nnobackup=yes\nactor=x\n", Files.readString(spool.resolve("mc1.req")))
        Files.delete(spool.resolve("mc1.req"))
        assertEquals("mc1-staging", creator.submitSet(SetRequest("mc1", channel = "staging", icon = png()), "x"))
        assertEquals("id=mc1\nop=set\nchannel=staging\nicon=yes\nactor=x\n", Files.readString(spool.resolve("mc1.req")))
        assertTrue(Files.exists(spool.resolve("mc1.icon")))
        assertFailsWith<CreateRefused>("already being changed") { creator.submitSet(SetRequest("mc1", version = "latest"), "x") }
        Files.delete(spool.resolve("mc1.req")); Files.delete(spool.resolve("mc1.icon"))
        Files.createDirectories(spool.resolve("addresses")); Files.writeString(spool.resolve("addresses/mc1"), "play.example.org")
        Files.writeString(spool.resolve("mc1.req"), "busy") // a refused switch must not take the address
        assertFailsWith<CreateRefused> { creator.submitSet(SetRequest("mc1", channel = "nightly"), "x") }
        assertTrue(Files.exists(spool.resolve("addresses/mc1")) && !Files.exists(spool.resolve("addresses/mc1-nightly")))
        Files.delete(spool.resolve("mc1.req")); Files.delete(spool.resolve("addresses/mc1")); Files.delete(spool.resolve("addresses"))
        for (r in listOf(
            SetRequest("nope", version = "1.21.4"), SetRequest("../x", version = "1.21.4"), SetRequest("mc1"), SetRequest("mc1", version = "1.21;x"), SetRequest("mc1", version = "1.2.3.4"),
            SetRequest("mc1", channel = "weekly"), SetRequest("mc1", channel = "staging\nid=x"), SetRequest("mc1", icon = ByteArray(20)), SetRequest("mc1", icon = ByteArray(70_000) { 1 }),
        )) assertFailsWith<CreateRefused>(r.toString()) { creator.submitSet(r, "x") }
        assertTrue(Files.list(spool).use { it.count() } == 0L, "refusals leave nothing behind")
        // a rename onto a name that exists is refused: mc1-staging is a configured game here
        val c2 = GameCreator(spool, statusDir) { it == "mc1" || it == "mc1-staging" }
        assertFailsWith<CreateRefused> { c2.submitSet(SetRequest("mc1", channel = "staging"), "x") }
        assertEquals("mc1", c2.submitSet(SetRequest("mc1", channel = "stable"), "x"), "stable on a stable server: same id (refreshes PolarBridge)")
    }

    @Test
    fun statusIgnoresAnAnswerThatBelongsToAnEarlierRequestAndFactsComeFromTheHelpersFiles() {
        Files.writeString(statusDir.resolve("mc1.status"), "done\n")
        assertEquals("done", creator.status("mc1"))
        assertNull(creator.status("mc1", System.currentTimeMillis() + 60_000))
        val info = Files.createTempDirectory("info")
        val c = GameCreator(spool, statusDir, info) { true }
        assertEquals(GameFacts("stable", null, null), c.facts("mc1"))
        Files.writeString(info.resolve("mc1-staging.version"), "1.21.4\n"); Files.writeString(info.resolve("mc1-staging.icon.sha256"), "0123456789abcdef0123456789abcdef\n")
        assertEquals(GameFacts("staging", "1.21.4", "0123456789abcdef"), c.facts("mc1-staging"))
        Files.writeString(info.resolve("mc2.version"), "../../etc/passwd\n")
        assertNull(c.facts("mc2").version, "only plain version text is trusted")
    }

    @Test
    fun addressIsValidatedStoredClearedAndFollowsTheRename() {
        assertEquals(0, run("set", "mc1", address = "play.example.com:25566"))
        assertEquals("play.example.com:25566", creator.facts("mc1").address)
        assertEquals("server_address", Store.open(config.database.path).auditList(0, "cli:alice", 10).single().action)
        for (bad in listOf("bad host", "x:99999", "a..b")) assertEquals(1, run("set", "mc1", address = bad), bad)
        assertEquals(1, run("set", "nope", address = "a.b"))
        assertEquals("play.example.com:25566", creator.facts("mc1").address)
        assertEquals(0, run("set", "mc1", address = "none"))
        assertNull(creator.facts("mc1").address)
        creator.setAddress("mc1", "1.2.3.4")
        creator.submitSet(SetRequest("mc1", channel = "staging"), "x")
        assertEquals("1.2.3.4", creator.facts("mc1-staging").address)
        assertNull(creator.facts("mc1").address)
        Files.delete(spool.resolve("mc1.req"))
    }

    @Test
    fun setFromTheCliChecksTheServerTheFlagsAndTheIconFile() {
        val file = dir.resolve("icon.png"); Files.write(file, testPicture(120, 90))
        assertEquals(2, run("set", "mc1"), "nothing to change")
        assertEquals(1, run("set", "nope", version = "1.21.4"))
        assertEquals(1, run("set", "stormworks", version = "1.21.4"), "only Minecraft servers")
        assertEquals(1, run("set", "mc1", version = "1.21.4;x"))
        assertEquals(1, run("set", "mc1", icon = dir.resolve("missing.png").toString()))
        Files.writeString(dir.resolve("bad.png"), "not a picture")
        assertEquals(1, run("set", "mc1", icon = dir.resolve("bad.png").toString()))
        assertTrue(err.last().contains("PNG or JPEG"), err.last())
        assertTrue(!Files.exists(spool.resolve("mc1.req")), "nothing queued by any refusal")
        Files.writeString(statusDir.resolve("mc1.status"), "done\n")   // the helper is quick in tests
        out.clear()
        assertEquals(0, run("set", "mc1", icon = file.toString()))
        assertTrue("does not need a restart" in out.first(), out.toString())
        assertEquals("id=mc1\nop=set\nicon=yes\nactor=cli:alice\n", Files.readString(spool.resolve("mc1.req")))
        Files.delete(spool.resolve("mc1.req")); Files.delete(spool.resolve("mc1.icon"))
        out.clear()
        assertEquals(0, run("set", "mc1", channel = "nightly"))
        assertTrue("as mc1-nightly" in out.first(), out.toString())
        Files.delete(spool.resolve("mc1.req"))
        Files.writeString(statusDir.resolve("mc1.status"), "failed: the backup failed\n")
        assertEquals(1, run("set", "mc1", version = "latest"))
        val rows = Store.open(config.database.path).auditList(0, "cli:alice", 10)
        assertTrue(rows.any { "icon" in it.detail } && rows.any { "channel nightly" in it.detail && "now mc1-nightly" in it.detail })
        Files.delete(spool.resolve("mc1.req"))
        Files.writeString(statusDir.resolve("mc1.status"), "done\n")
        Files.setLastModifiedTime(statusDir.resolve("mc1.status"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 3_600_000))
        assertEquals(1, run("set", "mc1", version = "latest"), "an answer from an earlier request is not taken for this one: the helper never answers, so it gives up")
    }

    @Test
    fun createCliTakesChannelAndIcon() {
        val file = dir.resolve("i.jpg"); Files.write(file, testPicture(80, 80, "jpg"))
        Files.writeString(statusDir.resolve("mc3-staging.status"), "done\n")
        assertEquals(0, run("create", "mc3", eula = true, channel = "staging", icon = file.toString()))
        assertTrue("channel=staging\nicon=yes" in Files.readString(spool.resolve("mc3-staging.req")))
        assertEquals("server_create" to "mc3-staging", Store.open(config.database.path).auditList(0, "cli:alice", 10).single().let { it.action to it.game })
        assertEquals(1, run("create", "mc7", eula = true, channel = "weekly"))
    }

    @Test
    fun startStopRestartAndListUseTheUnitsAndAuditWithTheActor() {
        val fake = FakeControl("inactive")
        assertEquals(0, run("server".let { "start" }, "mc1", fake = fake))
        assertEquals(0, run("stop", "mc1", fake = fake))
        assertEquals(listOf("start polar-game@mc1.service", "stop polar-game@mc1.service"), fake.calls)
        val store = Store.open(config.database.path)
        val rows = store.auditList(0, "cli:alice", 10)
        assertEquals(listOf("start", "stop"), rows.map { it.detail }.reversed())
        assertTrue(rows.all { it.action == "server_control" && it.game == "mc1" })
        assertEquals(false, store.lastServerControl(net.polarsystems.proto.GameId("mc1")), "an admin stop survives a manager restart")
        out.clear()
        assertEquals(0, run("list"))
        assertEquals(listOf("mc1\tminecraft\tstopped", "stormworks\tstormworks\tstopped"), out)
        assertEquals(1, run("start", "nope"))
        assertEquals(2, run("start"))
    }

    @Test
    fun createNeedsTheEulaThenWaitsForTheHelper() {
        assertEquals(2, run("create", "mc2"), "not a terminal: --accept-eula is required")
        assertTrue(err.last().contains("--accept-eula"))
        assertTrue(!Files.exists(spool.resolve("mc2.req")))
        assertEquals(1, run("create", "mc2", interactive = true, answer = "no"))
        assertTrue(!Files.exists(spool.resolve("mc2.req")))
        assertEquals(2, run("create", "mc2", eula = true, memory = "lots"))
        assertEquals(1, run("create", "mc1", eula = true), "an existing name is refused")
        Files.writeString(statusDir.resolve("mc2.status"), "done\n")   // the helper is quick in tests
        assertEquals(0, run("create", "mc2", interactive = true, answer = "yes", memory = "6G", port = "25570", version = "1.21.4"))
        assertTrue("memory_gb=6\nport=25570\n" in Files.readString(spool.resolve("mc2.req")) && "version=1.21.4" in Files.readString(spool.resolve("mc2.req")))
        val e = Store.open(config.database.path).auditList(0, "cli:alice", 10).single()
        assertEquals("server_create" to "mc2", e.action to e.game)
        assertTrue("EULA accepted" in e.detail)
        Files.delete(spool.resolve("mc2.req"))
        Files.writeString(statusDir.resolve("mc2.status"), "failed: bad port\n")
        assertEquals(1, run("create", "mc2", eula = true))
        Files.delete(spool.resolve("mc2.req"))
        Files.delete(statusDir.resolve("mc2.status"))
        assertEquals(1, run("create", "mc2", eula = true), "the helper never answers: gives up")
        out.clear()
        assertEquals(0, run("status", "mc5".also { Files.writeString(statusDir.resolve("mc5.status"), "running\n") }))
        assertEquals("mc5\tcreating: running", out.single())
    }
}
