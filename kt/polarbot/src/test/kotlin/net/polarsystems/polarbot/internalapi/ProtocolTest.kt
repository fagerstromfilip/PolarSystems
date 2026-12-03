package net.polarsystems.polarbot.internalapi

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.polarsystems.botapi.BotApiClient
import net.polarsystems.botapi.BotProtocol
import net.polarsystems.botapi.BotUnavailable
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProtocolTest {
    private val f = Fixture()
    private val key = ByteArray(32) { (it * 7 + 1).toByte() }
    private val dir = Files.createTempDirectory("sock")
    private val sock = dir.resolve("web.sock")
    private val server = InternalApiServer(sock, key, f.handlers, ioTimeoutMs = 1_000).also { it.start() }

    @AfterTest
    fun close() {
        server.close()
        f.close()
    }

    /** Sends [payload] as one frame and returns the answer's status (null: the server closed without an answer). */
    private fun send(payload: ByteArray, announced: Int = payload.size): JsonObject? =
        SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
            ch.connect(UnixDomainSocketAddress.of(sock))
            val out = Channels.newOutputStream(ch)
            out.write(byteArrayOf((announced ushr 24).toByte(), (announced ushr 16).toByte(), (announced ushr 8).toByte(), announced.toByte()))
            out.write(payload)
            try {
                BotProtocol.json.parseToJsonElement(BotProtocol.readFrame(Channels.newInputStream(ch)).toString(Charsets.UTF_8)).jsonObject
            } catch (_: java.io.IOException) {
                null
            }
        }

    private fun signed(ts: Long = System.currentTimeMillis(), nonce: String = BotProtocol.nonce(), path: String = "/v1/level") =
        BotProtocol.request(key, "GET", path, mapOf("guild" to "100", "user" to "3"), null, ts, nonce)

    private fun status(r: JsonObject?) = r?.get("status")?.jsonPrimitive?.int

    @Test
    fun aValidSignedRequestIs200() {
        assertEquals(200, status(send(signed().toString().toByteArray())))
        val client = BotApiClient(sock, key)
        assertEquals(3, runBlocking { client.level(100, 3) }.level)
        assertEquals(false, runBlocking { client.level(100, 9) }.member)
    }

    @Test
    fun clientRoundTripsTheOtherEndpoints() = runBlocking {
        val client = BotApiClient(sock, key)
        assertEquals(1, client.guilds(1).size)
        assertEquals(listOf(10L, 11L), client.directory(100, 3).channels.map { it.id })
        assertEquals(listOf(20L), client.directory(100, 3).roles.map { it.id })
        assertTrue(client.settings(100, 3).any { it.key == "config.weekly-report" })
        assertEquals(setOf("punishments", "notes", "tickets"), client.myData(1).keys)
        val denied = client.applySettings(100, 2, listOf(net.polarsystems.botapi.Change("config.weekly-report", JsonPrimitive(false))))
        assertEquals(false, denied.applied)
        val done = client.applySettings(100, 3, listOf(net.polarsystems.botapi.Change("config.weekly-report", JsonPrimitive(false))))
        assertTrue(done.applied)
        assertTrue(done.logPosted)
        assertEquals(1, f.posts.size)
    }

    @Test
    fun aFlippedMacIsRefused() {
        val req = signed()
        val mac = req["mac"]!!.jsonPrimitive.content
        val flipped = (if (mac[0] == 'A') 'B' else 'A') + mac.drop(1)
        val bad = JsonObject(req + ("mac" to JsonPrimitive(flipped)))
        assertEquals(400, status(send(bad.toString().toByteArray())))
    }

    @Test
    fun aChangedFieldInvalidatesTheMac() {
        val req = signed()
        val bad = JsonObject(req + ("path" to JsonPrimitive("/v1/guilds")))
        assertEquals(400, status(send(bad.toString().toByteArray())))
    }

    @Test
    fun aStaleOrFutureTimestampIsRefused() {
        assertEquals(400, status(send(signed(ts = System.currentTimeMillis() - 31_000).toString().toByteArray())))
        assertEquals(400, status(send(signed(ts = System.currentTimeMillis() + 31_000).toString().toByteArray())))
        assertEquals(200, status(send(signed(ts = System.currentTimeMillis() - 25_000).toString().toByteArray())))
    }

    @Test
    fun aRepeatedNonceIsRefused() {
        val req = signed().toString().toByteArray()
        assertEquals(200, status(send(req)))
        assertEquals(400, status(send(req)))
    }

    @Test
    fun aFrameOver64KiBIsRefused() {
        val big = ByteArray(65 * 1024) { ' '.code.toByte() }
        // The server answers from the length alone; it need not read (or accept) the body.
        val r = SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
            ch.connect(UnixDomainSocketAddress.of(sock))
            val n = big.size
            Channels.newOutputStream(ch).write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
            BotProtocol.json.parseToJsonElement(BotProtocol.readFrame(Channels.newInputStream(ch)).toString(Charsets.UTF_8)).jsonObject
        }
        assertEquals(400, status(r))
    }

    @Test
    fun garbageIsRefusedWithTheSameBody() {
        val a = send("not json".toByteArray())
        val b = send(signed(ts = 1).toString().toByteArray())
        assertEquals(400, status(a))
        assertEquals(a, b)
    }

    @Test
    fun anUnknownSignedPathIs404() {
        assertEquals(404, status(send(signed(path = "/v1/admin").toString().toByteArray())))
        assertEquals(404, status(send(signed(path = "/v2/level").toString().toByteArray())))
    }

    @Test
    fun aWrongKeyIsRefused() {
        val other = BotProtocol.request(ByteArray(32) { 9 }, "GET", "/v1/level", mapOf("guild" to "100", "user" to "3"), null)
        assertEquals(400, status(send(other.toString().toByteArray())))
    }

    @Test
    fun aStalledConnectionIsDropped() {
        SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
            ch.connect(UnixDomainSocketAddress.of(sock))
            Channels.newOutputStream(ch).write(byteArrayOf(0, 0, 0, 100, 1)) // promises 100 bytes, sends 1
            val t = System.nanoTime()
            val r = try { ch.read(java.nio.ByteBuffer.allocate(1)) } catch (_: java.io.IOException) { -1 }
            assertEquals(-1, r)
            assertTrue((System.nanoTime() - t) / 1_000_000 < 3_000)
        }
    }

    @Test
    fun theSocketIsMode0660() {
        assertEquals("rw-rw----", PosixFilePermissions.toString(Files.getPosixFilePermissions(sock)))
    }

    @Test
    fun aStaleSocketFileIsReplaced() {
        server.close()
        Files.createFile(sock)
        val second = InternalApiServer(sock, key, f.handlers).also { it.start() }
        try {
            assertEquals(3, runBlocking { BotApiClient(sock, key).level(100, 3) }.level)
        } finally {
            second.close()
        }
    }

    @Test
    fun theClientThrowsBotUnavailableWithinThreeAndAHalfSecondsOnASilentSocket() {
        val silent = dir.resolve("silent.sock")
        val srv = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(silent))
        val held = mutableListOf<SocketChannel>()
        val t = Thread { while (srv.isOpen) try { held += srv.accept() } catch (_: java.io.IOException) {} }.apply { isDaemon = true; start() }
        try {
            val start = System.nanoTime()
            assertFailsWith<BotUnavailable> { runBlocking { BotApiClient(silent, key).level(100, 3) } }
            assertTrue((System.nanoTime() - start) / 1_000_000 < 3_500)
        } finally {
            srv.close()
            held.forEach { it.close() }
            t.join(1000)
        }
    }

    @Test
    fun theClientThrowsBotUnavailableWhenNothingListens() {
        assertFailsWith<BotUnavailable> { runBlocking { BotApiClient(dir.resolve("none.sock"), key).level(100, 3) } }
    }

    @Test
    fun theClientTreatsARefusalAsUnavailable() {
        val wrong = BotApiClient(sock, ByteArray(32) { 5 })
        assertFailsWith<BotUnavailable> { runBlocking { wrong.level(100, 3) } }
    }

    // ---- R4: nesting and errors ----

    @Test
    fun deeplyNestedJsonIsRefusedAndTheServerKeepsServing() {
        assertEquals(400, status(send("[".repeat(30_000).toByteArray())))
        val nested = JsonObject(signed() + ("body" to BotProtocol.json.parseToJsonElement("[".repeat(17) + "]".repeat(17))))
        assertEquals(400, status(send(nested.toString().toByteArray())))
        assertEquals(200, status(send(signed().toString().toByteArray())))
    }

    @Test
    fun anErrorInAHandlerGivesARefusalNotADeadConnectionAndTheServerLives() {
        f.postFails = StackOverflowError()
        val client = BotApiClient(sock, key)
        assertFailsWith<BotUnavailable> {
            runBlocking { client.applySettings(100, 3, listOf(net.polarsystems.botapi.Change("config.weekly-report", JsonPrimitive(false)))) }
        }
        f.postFails = null
        assertEquals(3, runBlocking { client.level(100, 3) }.level)
    }

    @Test
    fun slowLogPostsDoNotTurnACommittedChangeIntoAFailure() {
        val slow = InternalApiServer(dir.resolve("slow.sock"), key, f.handlers, handlerTimeoutMs = 4_000).also { it.start() }
        try {
            f.postDelayMs = 3_000
            val t = System.nanoTime()
            val answer = runBlocking {
                BotApiClient(dir.resolve("slow.sock"), key, 4_000).applySettings(100, 3, listOf(net.polarsystems.botapi.Change("config.weekly-report", JsonPrimitive(false))))
            }
            assertTrue(answer.applied)
            assertEquals(false, answer.logPosted)
            assertTrue((System.nanoTime() - t) / 1_000_000 < 2_500, "the slow log post was cut off, not waited for")
            assertEquals(JsonPrimitive(false), f.value("config.weekly-report"))
        } finally {
            slow.close()
        }
    }

    // ---- R6: the clock check cannot overflow ----

    @Test
    fun aTimestampThatWouldOverflowTheSubtractionIsRefused() {
        val now = 1_000_000L
        val v = RequestVerifier(key, { now })
        for (ts in listOf(Long.MIN_VALUE + now, Long.MIN_VALUE, Long.MAX_VALUE, now - 31_000)) {
            val r = v.check(signed(ts = ts).toString().toByteArray())
            assertEquals(Checked.Refused(Refusal.TIMESTAMP), r, "ts=$ts")
        }
        assertTrue(v.check(signed(ts = now).toString().toByteArray()) is Checked.Ok)
    }

    // ---- R5: the socket's group ----

    private fun ownGroup() = Files.readAttributes(dir, java.nio.file.attribute.PosixFileAttributes::class.java).group().name

    @Test
    fun theSocketIsGivenToTheConfiguredGroupWithMode0660() {
        val g = dir.resolve("group.sock")
        val srv = InternalApiServer(g, key, f.handlers, group = ownGroup()).also { it.start() }
        try {
            val attrs = Files.readAttributes(g, java.nio.file.attribute.PosixFileAttributes::class.java)
            assertEquals(ownGroup(), attrs.group().name)
            assertEquals("rw-rw----", PosixFilePermissions.toString(attrs.permissions()))
        } finally {
            srv.close()
        }
    }

    @Test
    fun anUnknownGroupMeansTheServerDoesNotStart() {
        val g = dir.resolve("nogroup.sock")
        val srv = InternalApiServer(g, key, f.handlers, group = "no-such-group-xyz")
        assertFailsWith<java.io.IOException> { srv.start() }
        assertTrue(!Files.exists(g), "no socket left behind")
    }

    // ---- R10: the answer is signed ----

    /** A fake bot: answers every connection with [answer] built from the request's own nonce. */
    private fun <T> withFakeBot(answer: (nonce: String) -> ByteArray, test: (java.nio.file.Path) -> T): T {
        val path = dir.resolve("fake-${System.nanoTime()}.sock")
        val srv = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(path))
        val t = Thread {
            while (srv.isOpen) try {
                srv.accept().use { ch ->
                    val req = BotProtocol.json.parseToJsonElement(BotProtocol.readFrame(Channels.newInputStream(ch)).toString(Charsets.UTF_8)).jsonObject
                    BotProtocol.writeFrame(Channels.newOutputStream(ch), answer(req["nonce"]!!.jsonPrimitive.content))
                }
            } catch (_: java.io.IOException) {
            }
        }.apply { isDaemon = true; start() }
        try {
            return test(path)
        } finally {
            srv.close()
            t.join(1000)
        }
    }

    private val body = JsonObject(mapOf("level" to JsonPrimitive(3), "member" to JsonPrimitive(true)))

    @Test
    fun aCorrectlySignedAnswerIsAccepted() = withFakeBot({ n -> BotProtocol.response(key, n, 200, body).toString().toByteArray() }) { p ->
        assertEquals(3, runBlocking { BotApiClient(p, key).level(100, 3) }.level)
    }

    @Test
    fun aFlippedResponseMacIsRejected() = withFakeBot({ n ->
        val r = BotProtocol.response(key, n, 200, body)
        val mac = r["mac"]!!.jsonPrimitive.content
        JsonObject(r + ("mac" to JsonPrimitive((if (mac[0] == 'A') 'B' else 'A') + mac.drop(1)))).toString().toByteArray()
    }) { p ->
        assertFailsWith<BotUnavailable> { runBlocking { BotApiClient(p, key).level(100, 3) } }
    }

    @Test
    fun anAnswerSignedForAnotherNonceIsRejected() = withFakeBot({ _ -> BotProtocol.response(key, "an-older-request-nonce", 200, body).toString().toByteArray() }) { p ->
        assertFailsWith<BotUnavailable> { runBlocking { BotApiClient(p, key).level(100, 3) } }
    }

    @Test
    fun anUnsignedOrTamperedAnswerIsRejected() {
        withFakeBot({ _ -> JsonObject(mapOf("status" to JsonPrimitive(200), "body" to body)).toString().toByteArray() }) { p ->
            assertFailsWith<BotUnavailable> { runBlocking { BotApiClient(p, key).level(100, 3) } }
        }
        withFakeBot({ n -> JsonObject(BotProtocol.response(key, n, 200, body) + ("body" to JsonObject(mapOf("level" to JsonPrimitive(4))))).toString().toByteArray() }) { p ->
            assertFailsWith<BotUnavailable> { runBlocking { BotApiClient(p, key).level(100, 3) } }
        }
    }
}
