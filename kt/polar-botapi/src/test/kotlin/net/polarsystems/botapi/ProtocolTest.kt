package net.polarsystems.botapi

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProtocolTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test
    fun canonicalFormSortsKeysAtEveryDepthAndIsCompact() {
        val e = BotProtocol.json.parseToJsonElement("""{ "b": 1, "a": {"z": [2, {"y": 1, "x": "q\"r"}], "c": null} }""")
        assertEquals("""{"a":{"c":null,"z":[2,{"x":"q\"r","y":1}]},"b":1}""", BotProtocol.canonical(e))
    }

    @Test
    fun theSameObjectInAnyKeyOrderHasTheSameMac() {
        val a = BotProtocol.json.parseToJsonElement("""{"x":1,"y":{"p":1,"q":2}}""") as JsonObject
        val b = BotProtocol.json.parseToJsonElement("""{"y":{"q":2,"p":1},"x":1}""") as JsonObject
        assertEquals(BotProtocol.mac(key, a), BotProtocol.mac(key, b))
    }

    @Test
    fun aSignedRequestVerifiesAndATamperedOneDoesNot() {
        val r = BotProtocol.request(key, "GET", "/v1/level", mapOf("guild" to "1"), null)
        assertTrue(BotProtocol.verify(key, r))
        assertFalse(BotProtocol.verify(key, JsonObject(r + ("path" to JsonPrimitive("/v1/x")))))
        assertFalse(BotProtocol.verify(ByteArray(32), r))
        assertFalse(BotProtocol.verify(key, JsonObject(r - "mac")))
    }

    @Test
    fun framesRoundTripAndTheLimitIsEnforcedOnRead() {
        val out = ByteArrayOutputStream()
        BotProtocol.writeFrame(out, "hello".toByteArray())
        assertContentEquals("hello".toByteArray(), BotProtocol.readFrame(ByteArrayInputStream(out.toByteArray())))
        val big = ByteArrayOutputStream().also { BotProtocol.writeFrame(it, ByteArray(BotProtocol.MAX_FRAME + 1)) }
        assertFailsWith<BotProtocol.FrameTooLarge> { BotProtocol.readFrame(ByteArrayInputStream(big.toByteArray())) }
    }

    @Test
    fun noncesAreSixteenRandomBytes() {
        assertEquals(22, BotProtocol.nonce().length)
        assertTrue(BotProtocol.nonce() != BotProtocol.nonce())
    }

    @Test
    fun aSignedResponseIsBoundToItsNonceAndKey() {
        val body = JsonObject(mapOf("a" to JsonPrimitive(1)))
        val r = BotProtocol.response(key, "nonce-one", 200, body)
        assertTrue(BotProtocol.verifyResponse(key, "nonce-one", r))
        assertFalse(BotProtocol.verifyResponse(key, "nonce-two", r)) // replayed for another request
        assertFalse(BotProtocol.verifyResponse(ByteArray(32), "nonce-one", r))
        assertFalse(BotProtocol.verifyResponse(key, "nonce-one", JsonObject(r + ("status" to JsonPrimitive(500)))))
        assertFalse(BotProtocol.verifyResponse(key, "nonce-one", JsonObject(r - "mac")))
    }

    @Test
    fun deeplyNestedJsonIsRefusedBeforeParsing() {
        assertTrue(BotProtocol.parseBounded("[".repeat(16) + "]".repeat(16)) is kotlinx.serialization.json.JsonArray)
        assertFailsWith<IllegalArgumentException> { BotProtocol.parseBounded("[".repeat(17) + "]".repeat(17)) }
        assertFailsWith<IllegalArgumentException> { BotProtocol.parseBounded("[".repeat(100_000)) }
        // brackets inside strings do not count
        assertTrue(BotProtocol.parseBounded("""["${"[".repeat(100)}\"[", 1]""") is kotlinx.serialization.json.JsonArray)
    }
}
