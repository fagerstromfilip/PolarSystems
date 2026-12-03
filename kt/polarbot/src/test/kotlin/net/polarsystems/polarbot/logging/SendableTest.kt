package net.polarsystems.polarbot.logging

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.polarsystems.polarbot.logging.LogEvent.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val golden: JsonObject by lazy {
    Json.parseToJsonElement(Files.readString(Path.of(System.getProperty("polar.testdata"), "logging.json"))).jsonObject
}

/** Everything Discord checks, in UTF-16 units, plus JDA's own builder check (which throws on a bad embed). */
internal fun assertSendable(message: List<MessageEmbed>, what: String) {
    assertTrue(message.size in 1..10, "$what: ${message.size} embeds")
    assertTrue(message.sumOf { embedUnits(it) } <= 6000, "$what: total ${message.sumOf { embedUnits(it) }}")
    for (e in message) {
        assertTrue(e.isSendable, "$what: not sendable")
        assertTrue((e.title?.length ?: 0) <= 256, "$what: title")
        assertTrue((e.description?.length ?: 0) <= 4096, "$what: description")
        assertTrue((e.footer?.text?.length ?: 0) <= 2048, "$what: footer")
        assertTrue(e.fields.size <= 25, "$what: fields")
        for (f in e.fields) {
            assertTrue(f.name.orEmpty().length in 1..256, "$what: field name")
            assertTrue(f.value.orEmpty().length in 1..1024, "$what: field value ${f.value.orEmpty().length}")
        }
        for (t in texts(e)) assertNoLoneSurrogate(t, what)
    }
    MessageCreateBuilder().setEmbeds(message).setAllowedMentions(emptyList()).build()
}

private fun assertNoLoneSurrogate(s: String, what: String) {
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (Character.isHighSurrogate(c)) {
            assertTrue(i + 1 < s.length && Character.isLowSurrogate(s[i + 1]), "$what: lone high surrogate")
            i++
        } else {
            assertFalse(Character.isLowSurrogate(c), "$what: lone low surrogate")
        }
        i++
    }
}

class SendableTest {
    private fun astralEmbeds(): List<MessageEmbed> {
        val out = ArrayList<MessageEmbed>()
        for (n in listOf(10, 400, 1000, 1500, 3000)) {
            for (e in samples("😀".repeat(n), 5)) out += toEmbed(e)
        }
        return out
    }

    @Test
    fun astralHeavyEmbedsEndUpSendable() {
        val embeds = astralEmbeds()
        // The premise: Rust's code point accounting leaves some over the UTF-16 limits.
        assertTrue(embeds.any { e -> e.fields.any { it.value.orEmpty().length > 1024 } || embedUnits(e) > 6000 })
        val messages = sendableMessages(pack(embeds))
        assertTrue(messages.isNotEmpty())
        for ((i, m) in messages.withIndex()) assertSendable(m, "astral message $i")
        // Nothing dropped, order kept.
        assertEquals(embeds.size, messages.sumOf { it.size })
        assertEquals(embeds.map { it.title }, messages.flatten().map { it.title })
    }

    @Test
    fun goldenAstralEmbedsAndPacksEndUpSendable() {
        var seen = 0
        for (entry in golden.getValue("embeds").jsonArray) {
            val o = entry.jsonObject
            if ("astral" !in o.getValue("name").jsonPrimitive.content) continue
            seen++
            for (m in sendableMessages(listOf(listOf(toEmbed(decodeEvent(o.getValue("event").jsonObject)))))) {
                assertSendable(m, o.getValue("name").jsonPrimitive.content)
            }
        }
        assertTrue(seen > 0)
        for (entry in golden.getValue("pack").jsonArray) {
            val o = entry.jsonObject
            val embeds = o.getValue("events").jsonArray.map { toEmbed(decodeEvent(it.jsonObject)) }
            val messages = sendableMessages(pack(embeds))
            for (m in messages) assertSendable(m, o.getValue("name").jsonPrimitive.content)
            assertEquals(embeds.size, messages.sumOf { it.size }, o.getValue("name").jsonPrimitive.content)
        }
    }

    @Test
    fun anOverTotalChunkIsSplitFurtherNotDropped() {
        // 6 embeds of 2000 UTF-16 units each: one code point chunk of 6 x 1000 chars fits Rust's 6000, but not Discord's.
        val text = "😀".repeat(500) // 500 code points, 1000 units
        val embed = toEmbed(MessageEdit(1, 2, 3, text, text))
        val chunk = List(6) { embed }
        val packed = pack(chunk)
        val messages = sendableMessages(packed)
        assertTrue(messages.size > packed.size, "split further: ${packed.size} -> ${messages.size}")
        assertEquals(6, messages.sumOf { it.size })
        messages.forEach { assertSendable(it, "split") }
    }

    @Test
    fun aSingleOverlongPartIsTrimmedWithAnEllipsisAtASurrogateBoundary() {
        val value = "😀".repeat(1016) // Rust's cut: 1016 code points = 2032 units
        val e = MessageEmbed(
            null, "t", "d", net.dv8tion.jda.api.entities.EmbedType.RICH, null, 0, null, null, null, null,
            MessageEmbed.Footer("f", null, null), null,
            listOf(MessageEmbed.Field("n", value, false, false)), 2040,
        )
        val fitted = fitEmbed(e)
        val v = fitted.fields.single().value!!
        assertTrue(v.length <= 1024)
        assertTrue(v.endsWith("…"))
        assertTrue(v.length % 2 == 1) // whole pairs + the ellipsis
        assertSendable(listOf(fitted), "trimmed")
        // An embed that already fits is returned as it is.
        val small = toEmbed(MessageDelete(1, 2, 3, "hi"))
        assertTrue(fitEmbed(small) === small)
    }

    @Test
    fun anEmbedOverTheWholeLimitIsShortenedPartByPart() {
        val big = "x".repeat(4096)
        val fields = List(6) { MessageEmbed.Field("n$it", "y".repeat(1024), false, false) }
        val e = MessageEmbed(
            null, "t".repeat(256), big, net.dv8tion.jda.api.entities.EmbedType.RICH, null, 0, null, null, null, null,
            MessageEmbed.Footer("f".repeat(2048), null, null), null, fields, 99_999,
        )
        val fitted = fitEmbed(e)
        assertTrue(embedUnits(fitted) <= 6000)
        assertEquals(6, fitted.fields.size)
        assertSendable(listOf(fitted), "whole")
    }

    @Test
    fun tooManyFieldsAreCutTo25() {
        val fields = List(40) { MessageEmbed.Field("n$it", "v", false, false) }
        val e = MessageEmbed(null, "t", null, net.dv8tion.jda.api.entities.EmbedType.RICH, null, 0, null, null, null, null, null, null, fields, 100)
        assertEquals(25, fitEmbed(e).fields.size)
    }
}
