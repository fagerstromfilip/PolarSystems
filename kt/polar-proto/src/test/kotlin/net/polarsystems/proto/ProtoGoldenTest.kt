package net.polarsystems.proto

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** `protoGoldensMatchRust`: the Kotlin codec against `kt/testdata/proto.json` (exported by Rust). */
class ProtoGoldenTest {
    private val golden: JValue.Obj by lazy {
        parseJson(Files.readString(Path.of(System.getProperty("polar.testdata"), "proto.json"))) as JValue.Obj
    }

    private fun JValue.o() = (this as JValue.Obj).fields
    private fun JValue.s() = (this as JValue.Str).value
    private fun list(k: String) = (golden.fields.getValue(k) as JValue.Arr).items

    @Test
    fun decodeMatchesRust() {
        val problems = mutableListOf<String>()
        for (c in list("decode")) {
            val name = c.o().getValue("name").s()
            if (name == "body/server_status-extra") continue   // deliberate: server_status ignores unknown fields since 0.8.0 (Rust still refuses)
            val frame = c.o().getValue("frame").s()
            val want = c.o().getValue("result").o()
            val got = try {
                val env = Envelope.decode(frame)
                "ok " + env.encode()
            } catch (e: DecodeException) {
                val kind = e::class.simpleName
                val inv = (e as? DecodeException.Invalid)?.kind
                "error $kind ${e.code.wire} $inv"
            }
            val expected = want["ok"]?.let { "ok " + it.s() }
                ?: "error ${want.getValue("error").s()} ${want.getValue("code").s()} ${(want["invalid_type"] as? JValue.Str)?.value}"
            if (got != expected) problems += "$name:\n  got  $got\n  want $expected"
        }
        assertTrue(problems.isEmpty(), "${problems.size} of ${list("decode").size} differ:\n" + problems.take(30).joinToString("\n"))
    }

    @Test
    fun encodingsRoundTripAsRust() {
        for (c in list("encodings")) {
            val frame = c.o()["frame"] as? JValue.Str ?: continue
            val env = try { Envelope.decode(frame.value) } catch (e: DecodeException) { fail("${c.o().getValue("name").s()}: ${e.message}") }
            assertEquals(frame.value, env.encode(), c.o().getValue("name").s())
        }
    }
}
