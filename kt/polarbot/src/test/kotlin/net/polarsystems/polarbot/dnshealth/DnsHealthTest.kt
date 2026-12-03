package net.polarsystems.polarbot.dnshealth

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.config.DnsHealthConfig
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DnsHealthTest {
    private class Mock(val answers: Map<String, Any>, var current: Any? = "127.0.0.1:5335") : Probe {
        override suspend fun query(name: String): Answer = when (val a = answers[name] ?: QueryError.Timeout) {
            is Answer -> a
            is QueryError -> throw a
            else -> error("bad")
        }

        override suspend fun currentServer(): String? = when (val c = current) {
            is ProbeException -> throw c
            else -> c as String?
        }
    }

    private val ok = Answer(0, false, 1)
    private val okAd = Answer(0, true, 1)
    private val servfail = Answer(2, false, 0)

    private fun cfg() = DnsHealthConfig(canaryNames = listOf("a.test", "b.test"), dnssecGoodName = "good.test", dnssecBadName = "bad.test")

    private fun healthy() = mutableMapOf<String, Any>("a.test" to ok, "b.test" to ok, "good.test" to okAd, "bad.test" to servfail)

    @Test
    fun healthyResolverHasNoProblems() = runBlocking { assertTrue(checkOnce(Mock(healthy()), cfg()).isEmpty()) }

    @Test
    fun oneCanaryDownIsFine() = runBlocking {
        val e = healthy().apply { put("a.test", servfail) }
        assertTrue(checkOnce(Mock(e), cfg()).isEmpty())
    }

    @Test
    fun deadResolverIsNoAnswerOnly() = runBlocking { assertEquals(listOf<Problem>(Problem.NoAnswer), checkOnce(Mock(emptyMap()), cfg())) }

    @Test
    fun servfailEverywhereIsResolveFailed() = runBlocking {
        val p = checkOnce(Mock(mapOf("a.test" to servfail, "b.test" to QueryError.Timeout)), cfg())
        assertEquals(listOf<Problem>(Problem.ResolveFailed("SERVFAIL")), p)
    }

    @Test
    fun validationOffIsReported() = runBlocking {
        val e = healthy().apply { put("good.test", ok); put("bad.test", ok) }
        assertEquals(listOf(Problem.NoAuthenticData, Problem.BogusAccepted), checkOnce(Mock(e), cfg()))
    }

    @Test
    fun dnssecNamesCanBeSkipped() = runBlocking {
        val c = cfg().copy(dnssecGoodName = "", dnssecBadName = "")
        assertTrue(checkOnce(Mock(mapOf("a.test" to ok)), c).isEmpty())
    }

    @Test
    fun badNameTimeoutIsAProblem() = runBlocking {
        val e = healthy().apply { put("bad.test", QueryError.Timeout) }
        val p = checkOnce(Mock(e), cfg())
        assertEquals(listOf<Problem>(Problem.BogusUnexpected("no answer within the timeout")), p)
    }

    @Test
    fun resolvedFallbackIsReportedEvenWhenAnswersAreFine() = runBlocking {
        val m = Mock(healthy(), "9.9.9.9#dns.quad9.net")
        assertEquals(listOf<Problem>(Problem.ResolvedFallback("9.9.9.9#dns.quad9.net")), checkOnce(m, cfg()))
        // The local resolver with an SNI suffix is still the local resolver.
        m.current = "127.0.0.1:5335#unbound"
        assertTrue(checkOnce(m, cfg()).isEmpty())
        // Unreadable / no server, and the check can be turned off.
        m.current = ProbeException("cannot run resolvectl: not found")
        assertTrue(checkOnce(m, cfg()).single() is Problem.ResolvedUnknown)
        m.current = null
        assertEquals(listOf<Problem>(Problem.ResolvedUnknown("no current server")), checkOnce(m, cfg()))
        assertTrue(checkOnce(m, cfg().copy(checkResolved = false)).isEmpty())
    }

    @Test
    fun deadResolverAndFallbackAreBothReported() = runBlocking {
        assertEquals(2, checkOnce(Mock(emptyMap(), "9.9.9.9"), cfg()).size)
    }

    @Test
    fun parsesResolvectlStatus() {
        val global = "Global\n         Protocols: -LLMNR\nCurrent DNS Server: 127.0.0.1:5335\n       DNS Servers: 127.0.0.1:5335 9.9.9.9#dns.quad9.net\n\nLink 2 (eth0)\nCurrent DNS Server: 10.0.0.1\n"
        assertEquals("127.0.0.1:5335", parseCurrentServer(global))
        // Only the Global section counts.
        assertNull(parseCurrentServer("Global\n  Protocols: x\n\nLink 2 (eth0)\nCurrent DNS Server: 10.0.0.1\n"))
        assertNull(parseCurrentServer(""))
    }

    @Test
    fun debounceAlertsOnceAfterNFailures() {
        val m = Monitor(3, 2)
        assertNull(m.observe(false, 0))
        assertNull(m.observe(false, 0))
        assertEquals(Transition.Alert, m.observe(false, 0))
        repeat(20) { assertNull(m.observe(false, 0), "no repeated alert") }
        assertTrue(m.isAlerting)
    }

    @Test
    fun aBlipNeverAlerts() {
        val m = Monitor(3, 2)
        repeat(10) {
            assertNull(m.observe(false, 0))
            assertNull(m.observe(false, 0))
            assertNull(m.observe(true, 0))
        }
        assertFalse(m.isAlerting)
    }

    @Test
    fun recoveryNeedsMGoodChecksInARow() {
        val m = Monitor(2, 3)
        m.observe(false, 0)
        assertEquals(Transition.Alert, m.observe(false, 0))
        val t1 = 300_000L
        assertNull(m.observe(true, t1))
        assertNull(m.observe(true, t1))
        // Flapping: a failure resets the streak and sends nothing.
        assertNull(m.observe(false, t1))
        assertNull(m.observe(true, t1))
        assertNull(m.observe(true, t1))
        assertEquals(Transition.Recovered(300_000), m.observe(true, t1))
        assertFalse(m.isAlerting)
        // And it can alert again afterwards.
        m.observe(false, t1)
        assertEquals(Transition.Alert, m.observe(false, t1))
    }

    @Test
    fun queryRoundtripAndHeaderParsing() {
        val q = buildQuery(0xBEEF, "Example.com.")!!
        assertEquals(listOf(0xBE.toByte(), 0xEF.toByte()), q.take(2))
        assertEquals(listOf<Byte>(0x01, 0x20), q.slice(2..3))
        assertTrue(String(q, Charsets.ISO_8859_1).contains("\u0007Example"))
        val resp = byteArrayOf(0xBE.toByte(), 0xEF.toByte(), 0x81.toByte(), 0xA0.toByte(), 0, 1, 0, 2, 0, 0, 0, 1)
        assertEquals(Answer(0, true, 2), parseResponse(0xBEEF, resp))
        resp[3] = 0x82.toByte() // SERVFAIL, no AD
        val a = parseResponse(0xBEEF, resp)
        assertEquals(2 to false, a.rcode to a.ad)
        assertFailsWith<QueryError.Malformed> { parseResponse(0x1111, resp) }
        assertFailsWith<QueryError.Malformed> { parseResponse(0xBEEF, resp.copyOf(5)) }
        resp[2] = 0x01 // not a response
        assertFailsWith<QueryError.Malformed> { parseResponse(0xBEEF, resp) }
    }

    @Test
    fun namesAreValidated() {
        assertTrue(isValidName("sigok.verteiltesysteme.net"))
        assertTrue(isValidName("example.com."))
        assertFalse(isValidName(""))
        assertFalse(isValidName("a..b"))
        assertFalse(isValidName("exa mple.com"))
        assertFalse(isValidName("a".repeat(64)))
        assertNull(buildQuery(1, "bad name"))
    }

    @Test
    fun udpProbeTimesOutAndReadsAReply() = runBlocking {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { silent ->
            val probe = UdpProbe(InetSocketAddress(InetAddress.getLoopbackAddress(), silent.localPort), 200)
            assertFailsWith<QueryError.Timeout> { probe.query("example.com") }
        }
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { server ->
            // Answering server: first a stray packet with another id (ignored), then the id with AD + 1 answer.
            val t = thread {
                val buf = ByteArray(512)
                val p = DatagramPacket(buf, buf.size)
                server.receive(p)
                val stray = byteArrayOf((buf[0] + 1).toByte(), buf[1], 0x81.toByte(), 0xA0.toByte(), 0, 1, 0, 7, 0, 0, 0, 0)
                server.send(DatagramPacket(stray, stray.size, p.socketAddress))
                val reply = byteArrayOf(buf[0], buf[1], 0x81.toByte(), 0xA0.toByte(), 0, 1, 0, 1, 0, 0, 0, 0)
                server.send(DatagramPacket(reply, reply.size, p.socketAddress))
            }
            val probe = UdpProbe(InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort), 2_000)
            assertEquals(Answer(0, true, 1), probe.query("example.com"))
            t.join()
        }
    }

    /** Review Focus 5: one alert after N failures, one recovery after M successes, no repeats; failed sends retry. */
    @Test
    fun loopAlertsOnceRecoversOnceAndRetriesDelivery() = runBlocking {
        val tr = Translator()
        val sent = CopyOnWriteArrayList<String>()
        var failNext = true
        val notifier = DnsNotifier {
            if (failNext) { failNext = false; error("discord down") }
            sent += it
        }
        val probe = Mock(emptyMap())
        val c = cfg().copy(failuresBeforeAlert = 2, successesBeforeRecovery = 2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            startDnsHealth(scope, c, tr, notifier, probe, intervalMs = 10)
            withTimeout(3_000) { while (sent.isEmpty()) delay(5) }
            assertTrue(sent[0].startsWith("**DNS problem on the server**"), sent[0])
            assertTrue("- the resolver does not answer" in sent[0], sent[0])
            delay(100)
            assertEquals(1, sent.size, "no repeats while still down (the failed first send was retried)")
        } finally {
            scope.cancel()
        }
        val sent2 = CopyOnWriteArrayList<String>()
        val flaky = object : Probe {
            @Volatile var good = false
            override suspend fun query(name: String) = if (good) Mock(healthy()).query(name) else throw QueryError.Timeout
            override suspend fun currentServer() = "127.0.0.1:5335"
        }
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            startDnsHealth(scope2, c, tr, { sent2 += it }, flaky, intervalMs = 10)
            withTimeout(3_000) { while (sent2.isEmpty()) delay(5) }
            flaky.good = true
            withTimeout(3_000) { while (sent2.size < 2) delay(5) }
            delay(100)
            assertEquals(2, sent2.size)
            assertTrue(sent2[1].startsWith("**DNS is working again**"), sent2[1])
        } finally {
            scope2.cancel()
        }
    }

    // --- goldens exported by Rust ---

    private val golden: JsonObject by lazy {
        Json.parseToJsonElement(Files.readString(Path.of(System.getProperty("polar.testdata"), "dns.json"))).jsonObject
    }

    private fun list(k: String) = golden.getValue(k).jsonArray.map { it.jsonObject }
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    @Test
    fun dnsGoldensMatchRust() {
        assertEquals(UDP_SIZE, golden.getValue("constants").jsonObject.getValue("udp_size").jsonPrimitive.int)
        val hex = HexFormat.of()
        for (c in list("build_query")) {
            val name = c.str("name")
            val q = buildQuery(c.getValue("id").jsonPrimitive.int, name)
            assertEquals(c.getValue("valid").jsonPrimitive.boolean, q != null, name)
            assertEquals(c.getValue("valid").jsonPrimitive.boolean, isValidName(name), name)
            if (q != null) assertEquals(c.str("query_hex"), hex.formatHex(q), name)
        }
        for (c in list("parse_response")) {
            val name = c.str("name")
            val bytes = hex.parseHex(c.str("hex"))
            val result = c.getValue("result").jsonObject
            val ok = result["ok"]?.jsonObject
            if (ok != null) {
                val want = Answer(ok.getValue("rcode").jsonPrimitive.int, ok.getValue("ad").jsonPrimitive.boolean, ok.getValue("answers").jsonPrimitive.int)
                assertEquals(want, parseResponse(c.getValue("id").jsonPrimitive.int, bytes), name)
            } else {
                assertFailsWith<QueryError.Malformed>(name) { parseResponse(c.getValue("id").jsonPrimitive.int, bytes) }
            }
        }
        for (c in list("parse_current_server")) {
            val want = c["result"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
            assertEquals(want, parseCurrentServer(c.str("input")), c.str("name"))
        }
        val problems = mapOf(
            "NoAnswer" to Problem.NoAnswer,
            "ResolveFailed(\"SERVFAIL\")" to Problem.ResolveFailed("SERVFAIL"),
            "SignedFailed(\"rcode 3\")" to Problem.SignedFailed("rcode 3"),
            "NoAuthenticData" to Problem.NoAuthenticData,
            "BogusAccepted" to Problem.BogusAccepted,
            "ResolvedFallback(\"9.9.9.9#dns.quad9.net\")" to Problem.ResolvedFallback("9.9.9.9#dns.quad9.net"),
            "ResolvedUnknown(\"no current server\")" to Problem.ResolvedUnknown("no current server"),
            "BogusUnexpected(\"no answer within the timeout\")" to Problem.BogusUnexpected("no answer within the timeout"),
        )
        for (c in list("problem_display")) {
            val p = problems[c.str("problem")] ?: error("unmapped golden problem ${c.str("problem")}")
            assertEquals(c.str("text"), p.text)
        }
        val errors = mapOf("Timeout" to QueryError.Timeout, "Io(\"connection refused\")" to QueryError.Io("connection refused"), "Malformed" to QueryError.Malformed)
        for (c in list("query_error_display")) assertEquals(c.str("text"), errors.getValue(c.str("error")).text)
    }
}
