package net.polarsystems.scan

import java.io.File
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GoldenCodecTest {
    private fun read(name: String): String =
        File(System.getProperty("polar.testdata"), "scan/$name").readText()

    @Test
    fun corpusParsesFully() {
        val corpus = VerdictJson.decodeCorpus(read("corpus.json"))
        assertEquals(594, corpus.size)
        assertEquals(196, corpus.count { it.source == "scam" })
        assertTrue(corpus.all { it.verdict.score in 0..100 })
        assertTrue(corpus.any { it.verdict.signals.isNotEmpty() })
    }

    @Test
    fun casesParseFully() {
        val cases = VerdictJson.decodeCases(read("cases.json"))
        assertEquals(657, cases.size)
        assertTrue(cases.any { it.urls.isNotEmpty() })
        assertTrue(cases.any { it.urls.any { u -> u.maskedText != null } })
        assertEquals(45, cases.count { it.analysis != null })
        val negative = cases.flatMap { it.verdict.signals }.filter { it.weight < 0 }
        assertTrue(negative.isNotEmpty())
        // weight_bits is read as Long: a negative f32 has the sign bit set, which exceeds Int.
        assertTrue(negative.all { it.weightBits > Int.MAX_VALUE })
    }

    @Test
    fun sequencesParseFully() {
        val seqs = VerdictJson.decodeSequences(read("sequences.json"))
        assertEquals(24, seqs.size)
        val steps = seqs.flatMap { it.steps }
        assertTrue(steps.any { it.op == "sweep" })
        assertTrue(steps.any { it.op == "evaluate" })
        assertTrue(steps.any { it.op == "scan" && it.snapshot != null })
        assertTrue(steps.any { it.verdict?.hacked != null })
        assertNotNull(steps.first { it.op == "scan" }.input)
    }

    @Test
    fun sequenceStepsCarryWhatTheirOpRequires() {
        val steps = VerdictJson.decodeSequences(read("sequences.json")).flatMap { it.steps }
        assertEquals(1, steps.count { it.op == "sweep" })
        assertEquals(205, steps.count { it.op == "scan" })
        assertEquals(4, steps.count { it.op == "evaluate" })
        // Every scan and evaluate step has input, lists and a verdict; every scan also has a snapshot.
        val withVerdict = steps.filter { it.op != "sweep" }
        assertEquals(209, withVerdict.size)
        assertTrue(withVerdict.all { it.input != null && it.lists != null && it.verdict != null })
        assertTrue(steps.filter { it.op == "scan" }.all { it.snapshot != null })
        assertTrue(steps.filter { it.op == "sweep" }.all { it.input == null && it.verdict == null && it.snapshot == null })
    }

    private fun seqJson(step: String) =
        """[{"name":"s","note":"n","threat_list":[],"adult_list":[],"steps":[$step]}]"""

    @Test
    fun decodingRejectsStepsMissingTheirParts() {
        val scan = VerdictJson.decodeSequences(read("sequences.json")).flatMap { it.steps }.first { it.op == "scan" }
        val full = Json.encodeToString(StepDto.serializer(), scan)
        VerdictJson.decodeSequences(seqJson(full)) // a complete scan step decodes
        for (field in listOf("input", "lists", "verdict", "snapshot")) {
            val obj = Json.parseToJsonElement(full).jsonObject.toMutableMap()
            obj.remove(field)
            assertFailsWith<SerializationException>("scan without $field") {
                VerdictJson.decodeSequences(seqJson(JsonObject(obj).toString()))
            }
        }
        // An evaluate step needs input, lists and verdict but not a snapshot.
        val evaluate = Json.parseToJsonElement(full).jsonObject.toMutableMap().also { it["op"] = JsonPrimitive("evaluate") }
        evaluate.remove("snapshot")
        VerdictJson.decodeSequences(seqJson(JsonObject(evaluate).toString()))
        evaluate.remove("verdict")
        assertFailsWith<SerializationException> { VerdictJson.decodeSequences(seqJson(JsonObject(evaluate).toString())) }
        // A sweep with message data and an unknown op are errors.
        val sweepWithInput = Json.parseToJsonElement(full).jsonObject.toMutableMap().also { it["op"] = JsonPrimitive("sweep") }
        assertFailsWith<SerializationException> { VerdictJson.decodeSequences(seqJson(JsonObject(sweepWithInput).toString())) }
        val unknown = Json.parseToJsonElement(full).jsonObject.toMutableMap().also { it["op"] = JsonPrimitive("nope") }
        assertFailsWith<SerializationException> { VerdictJson.decodeSequences(seqJson(JsonObject(unknown).toString())) }
    }

    @Test
    fun analyzedAttachmentsMustCarrySignals() {
        val cases = VerdictJson.decodeCases(read("cases.json"))
        val withAnalysis = cases.first { it.analysis != null }
        val json = Json.parseToJsonElement(Json.encodeToString(CaseEntry.serializer(), withAnalysis)).jsonObject
        fun withContent(content: JsonObject): String {
            val analysis = json["analysis"]!!.jsonObject
            val atts = analysis["attachments"]!!.jsonArray.toMutableList()
            val first = atts[0].jsonObject.toMutableMap().also { it["content"] = content }
            atts[0] = JsonObject(first)
            val newAnalysis = JsonObject(analysis.toMutableMap().also { it["attachments"] = JsonArray(atts) })
            return JsonArray(listOf(JsonObject(json.toMutableMap().also { it["analysis"] = newAnalysis }))).toString()
        }
        assertFailsWith<SerializationException> {
            VerdictJson.decodeCases(withContent(buildJsonObject { put("type", "analyzed") }))
        }
        val signals = Json.parseToJsonElement(
            Json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(SignalDto.serializer()),
                cases.flatMap { it.verdict.signals }.take(1),
            ),
        )
        VerdictJson.decodeCases(withContent(buildJsonObject { put("type", "analyzed"); put("signals", signals) }))
        assertFailsWith<SerializationException> {
            VerdictJson.decodeCases(withContent(buildJsonObject { put("type", "pending"); put("signals", signals) }))
        }
        assertFailsWith<SerializationException> {
            VerdictJson.decodeCases(withContent(buildJsonObject { put("type", "mystery") }))
        }
    }

    @Test
    fun domainConversionKeepsWeightBitsAndFusesToTheGoldenScore() {
        val verdicts = VerdictJson.decodeCorpus(read("corpus.json")).map { it.verdict } +
            VerdictJson.decodeCases(read("cases.json")).map { it.verdict } +
            VerdictJson.decodeSequences(read("sequences.json")).flatMap { s -> s.steps.mapNotNull { it.verdict } }
        for (dto in verdicts) {
            for (sd in dto.signals) {
                assertEquals(sd.weightBits, sd.toDomain().weightBits)
                assertEquals(sd.weight.toFloat().toRawBits().toLong() and 0xFFFFFFFFL, sd.weightBits)
            }
            val v = dto.toDomain()
            assertEquals(v.score, fuse(v.signals), "score of ${v.signals.map { it.kind }}")
        }
    }
}
