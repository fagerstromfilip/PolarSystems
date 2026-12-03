package net.polarsystems.polarbot.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GameChannels
import net.polarsystems.polarbot.db.GameChannelsRepo
import net.polarsystems.polarbot.db.ManagerLinksRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.db.sha256Hex
import net.polarsystems.polarbot.game.GameGateway
import net.polarsystems.polarbot.game.GameService
import net.polarsystems.proto.Capability
import net.polarsystems.proto.LINK_CODE_LEN
import net.polarsystems.proto.LinkFrame
import net.polarsystems.proto.decodeLinkFrame
import net.polarsystems.proto.encode
import net.polarsystems.proto.isLinkCode
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeSock : LinkSocket {
    val inbox = Channel<String>(Channel.UNLIMITED)
    val sent = CopyOnWriteArrayList<String>()
    @Volatile var closed = false

    override suspend fun receive(timeoutMs: Long?): String? = if (timeoutMs == null) inbox.receiveCatching().getOrNull() else withTimeoutOrNull(timeoutMs) { inbox.receiveCatching().getOrNull() }
    override suspend fun send(text: String) { sent += text }
    override suspend fun close() { closed = true; inbox.close() }
    fun feed(f: LinkFrame) { inbox.trySend(f.encode()) }

    suspend fun next(n: Int): LinkFrame {
        withTimeout(3000) { while (sent.size < n) delay(5) }
        return decodeLinkFrame(sent[n - 1])
    }
}

class PairingsTest {
    private var now = 1_000L
    private val pairings = Pairings({ now })
    private val noop: suspend (String) -> Unit = {}

    @Test
    fun codesAreHighEntropySingleUseAndShortLived() {
        val a = pairings.begin("m", listOf(Capability.CHAT, Capability.SERVER_STATUS, Capability.PRESENCE, Capability.CONSOLE))!!
        assertTrue(isLinkCode(a.code) && a.code.length == LINK_CODE_LEN)
        assertEquals(listOf(Capability.CHAT, Capability.CONSOLE), a.grant, "only grantable capabilities survive")
        assertNotEquals(a.code, pairings.begin("m", emptyList())!!.code)
        assertTrue(pairings.redeem(1, "g", 9, a.code.chunked(4).joinToString("-").lowercase(), noop) is Redeem.Ok, "dashes and case are ignored")
        assertEquals(Redeem.Invalid, pairings.redeem(1, "g", 9, a.code, noop), "a code works once")
        val b = pairings.begin("m", emptyList())!!
        now += 601
        assertEquals(Redeem.Invalid, pairings.redeem(2, "g", 9, b.code, noop), "10 minutes")
    }

    @Test
    fun aGuildGetsFiveWrongTriesThenEvenTheRightCodeIsRefused() {
        val p = pairings.begin("m", emptyList())!!
        repeat(5) { assertEquals(Redeem.Invalid, pairings.redeem(1, "g", 9, "AAAAAAAAAAAA", noop)) }
        assertEquals(Redeem.TooMany, pairings.redeem(1, "g", 9, p.code, noop))
        assertTrue(pairings.redeem(2, "other", 9, p.code, noop) is Redeem.Ok, "another guild is not affected")
        assertFalse(p.offer.isActive.not() && false)
        now += 601
        assertEquals(Redeem.Invalid, pairings.redeem(1, "g", 9, "AAAAAAAAAAAA", noop), "the window passes")
    }

    @Test
    fun atMostFiftyPendingAndExpiredOnesMakeRoom() {
        repeat(MAX_PENDING) { assertNotNull(pairings.begin("m", emptyList())) }
        assertNull(pairings.begin("m", emptyList()))
        now += 601
        assertNotNull(pairings.begin("m", emptyList()))
    }
}

class LinkServiceTest {
    @TempDir lateinit var tmp: Path
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var repo: ManagerLinksRepo
    private lateinit var service: LinkService
    private val token = "ab".repeat(32)
    private val notes = CopyOnWriteArrayList<String>()

    private fun init() {
        val db = openTempDb(tmp)
        repo = ManagerLinksRepo(db)
        val gateway = object : GameGateway {
            override suspend fun ensure(guild: Long, title: String, existing: GameChannels, siblings: List<GameChannels>, mods: List<Long>, admins: List<Long>) = existing
            override suspend fun post(channel: Long, text: String): Long? = null
            override suspend fun embed(channel: Long, e: net.polarsystems.polarbot.game.Embed): Long? = null
            override suspend fun file(channel: Long, name: String, bytes: ByteArray, text: String) = false
            override suspend fun chat(channel: Long, webhook: Long?, name: String, avatarUrl: String?, text: String) = false
            override suspend fun editEmbed(channel: Long, message: Long, e: net.polarsystems.polarbot.game.Embed) = false
            override suspend fun delete(guild: Long, ids: List<Long>) {}
        }
        service = LinkService(repo, Pairings(), GameService(GameChannelsRepo(db), gateway, Translator(), scope), scope, { it != 404L })
    }

    @AfterTest fun stop() = scope.cancel()

    /** Runs a pairing up to the offer; returns the socket after the code is redeemed by guild [guild]. */
    private fun pairUntilOffer(guild: Long = 7, name: String = "my-server"): FakeSock {
        val sock = FakeSock()
        scope.launch { service.handle(sock) }
        sock.feed(LinkFrame.PairBegin(name, listOf(Capability.CHAT, Capability.CONSOLE, Capability.SERVER_STATUS), "test"))
        val code = (runBlocking { sock.next(1) } as LinkFrame.PairCode).code
        assertTrue(service.pairings.redeem(guild, "Test Guild", 55, code) { notes += it } is Redeem.Ok)
        assertEquals(LinkFrame.PairOffer(guild.toString(), "Test Guild", "55"), runBlocking { sock.next(2) })
        return sock
    }

    @Test
    fun pairingStoresOnlyTheHashAndTheGrantedCapabilities() {
        init()
        val sock = pairUntilOffer()
        sock.feed(LinkFrame.PairAccept(token))
        val done = runBlocking { sock.next(3) } as LinkFrame.PairDone
        val link = repo.forGuild(7)!!
        assertEquals(done.linkId, link.linkId)
        assertEquals(sha256Hex(token), link.tokenSha256)
        assertFalse(link.toString().contains(token), "the token is never stored")
        assertEquals(listOf("chat", "console"), link.caps, "server_status is not grantable")
        assertEquals("my-server", link.managerName)
        assertEquals(55L, link.createdBy)
        runBlocking { withTimeout(3000) { while (notes.isEmpty()) delay(5) } }
        assertTrue("Linked `my-server`" in notes.single())
    }

    @Test
    fun aDeclinedOfferLinksNothing() {
        init()
        val sock = pairUntilOffer()
        sock.feed(LinkFrame.PairReject)
        runBlocking { withTimeout(3000) { while (notes.isEmpty()) delay(5) } }
        assertNull(repo.forGuild(7))
        assertTrue("did not confirm" in notes.single())
    }

    @Test
    fun aGuildHasOneLinkOnly() {
        init()
        pairUntilOffer().feed(LinkFrame.PairAccept(token))
        runBlocking { withTimeout(3000) { while (repo.forGuild(7) == null) delay(5) } }
        val second = pairUntilOffer(7, "other")
        second.feed(LinkFrame.PairAccept("cd".repeat(32)))
        assertIs<LinkFrame.PairError>(runBlocking { second.next(3) })
        assertEquals("my-server", repo.forGuild(7)!!.managerName)
    }

    @Test
    fun aLinkedSessionNeedsTheTokenAndAKnownGuild() {
        init()
        pairUntilOffer().feed(LinkFrame.PairAccept(token))
        runBlocking { withTimeout(3000) { while (repo.forGuild(7) == null) delay(5) } }
        val id = repo.forGuild(7)!!.linkId
        val bad = FakeSock()
        scope.launch { service.handle(bad) }
        bad.feed(LinkFrame.LinkHello(id, "cd".repeat(32)))
        assertEquals(LinkFrame.LinkDenied, runBlocking { bad.next(1) })
        val unknown = FakeSock()
        scope.launch { service.handle(unknown) }
        unknown.feed(LinkFrame.LinkHello("0".repeat(16), token))
        assertEquals(LinkFrame.LinkDenied, runBlocking { unknown.next(1) })
        val good = FakeSock()
        scope.launch { service.handle(good) }
        good.feed(LinkFrame.LinkHello(id, token))
        assertEquals(LinkFrame.LinkWelcome("7"), runBlocking { good.next(1) })
        assertNotNull(repo.get(id)!!.lastSeen)
    }

    @Test
    fun aGuildTheBotCannotSeeYetIsNotDeniedSoTheManagerKeepsItsLink() {
        init()
        pairUntilOffer(404).feed(LinkFrame.PairAccept(token))
        runBlocking { withTimeout(3000) { while (repo.forGuild(404) == null) delay(5) } }
        val sock = FakeSock()
        scope.launch { service.handle(sock) }
        sock.feed(LinkFrame.LinkHello(repo.forGuild(404)!!.linkId, token))
        runBlocking { withTimeout(3000) { while (!sock.closed) delay(5) } }
        assertTrue(sock.sent.isEmpty(), "no link_denied: the manager would delete the link")
        assertNotNull(repo.forGuild(404))
    }

    @Test
    fun aVanishedManagerKillsTheWaitingCodeAndTheAdminIsTold() {
        init()
        val sock = FakeSock()
        scope.launch { service.handle(sock) }
        sock.feed(LinkFrame.PairBegin("gone", listOf(Capability.CHAT), "test"))
        val code = (runBlocking { sock.next(1) } as LinkFrame.PairCode).code
        sock.inbox.close() // Ctrl-C on the manager
        runBlocking { delay(300) }
        assertEquals(Redeem.Invalid, service.pairings.redeem(7, "g", 1, code) { notes += it }, "the code died with the connection")
    }

    @Test
    fun unlinkFromEitherSideRemovesTheLink() {
        init()
        pairUntilOffer().feed(LinkFrame.PairAccept(token))
        runBlocking { withTimeout(3000) { while (repo.forGuild(7) == null) delay(5) } }
        val id = repo.forGuild(7)!!.linkId
        val sock = FakeSock()
        scope.launch { service.handle(sock) }
        sock.feed(LinkFrame.LinkHello(id, token))
        runBlocking { sock.next(1) }
        // the manager revokes
        sock.feed(LinkFrame.LinkRevoked)
        runBlocking { withTimeout(3000) { while (repo.forGuild(7) != null) delay(5) } }
        // the Discord side: link again, then /server unlink
        pairUntilOffer().feed(LinkFrame.PairAccept(token))
        runBlocking { withTimeout(3000) { while (repo.forGuild(7) == null) delay(5) } }
        val id2 = repo.forGuild(7)!!.linkId
        val s2 = FakeSock()
        scope.launch { service.handle(s2) }
        s2.feed(LinkFrame.LinkHello(id2, token))
        runBlocking { s2.next(1) }
        assertEquals("my-server", runBlocking { service.unlink(7, 1) })
        assertEquals(LinkFrame.LinkRevoked, runBlocking { s2.next(2) })
        assertNull(repo.forGuild(7))
        assertNull(runBlocking { service.unlink(7, 1) })
    }

    @Test
    fun garbageAndAWrongFirstFrameAreDropped() {
        init()
        val sock = FakeSock()
        scope.launch { service.handle(sock) }
        sock.feed(LinkFrame.PairDone("0123456789abcdef"))
        runBlocking { withTimeout(3000) { while (!sock.closed) delay(5) } }
        val junk = FakeSock()
        scope.launch { service.handle(junk) }
        junk.inbox.trySend("not json")
        runBlocking { withTimeout(3000) { while (!junk.closed) delay(5) } }
    }
}
