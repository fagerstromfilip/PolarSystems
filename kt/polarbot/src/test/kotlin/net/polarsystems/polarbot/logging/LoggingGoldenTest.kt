package net.polarsystems.polarbot.logging

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.polarbot.logging.LogEvent.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val golden: JsonObject by lazy {
    val file = Path.of(System.getProperty("polar.testdata"), "logging.json")
    Json.parseToJsonElement(Files.readString(file)).jsonObject
}

private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content
private fun JsonObject.strOrNull(k: String) = this[k]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
private fun JsonObject.lng(k: String) = getValue(k).jsonPrimitive.long
private fun JsonObject.lngOrNull(k: String) = this[k]?.takeIf { it !is JsonNull }?.jsonPrimitive?.long
private fun JsonObject.strs(k: String) = getValue(k).jsonArray.map { it.jsonPrimitive.content }
private fun JsonObject.lngs(k: String) = getValue(k).jsonArray.map { it.jsonPrimitive.long }

private inline fun <reified E : Enum<E>> JsonObject.enum(k: String): E = enumValueOf<E>(str(k).uppercase())

/** Builds the Kotlin event from the golden's Rust-named JSON (see kt/testdata/README.md). */
internal fun decodeEvent(o: JsonObject): LogEvent = when (val kind = o.strOrNull("kind") ?: "Gateway") {
    "ScannerAction" -> ScannerAction(o.lng("channel_id"), o.lng("user_id"), o.enum("action"), o.getValue("score").jsonPrimitive.int, o.strs("reasons"), o.strOrNull("error"))
    "BotModeration" -> BotModeration(o.lng("moderator_id"), o.lng("target_id"), o.str("action"), o.strOrNull("reason"), o.lngOrNull("duration_secs"))
    "MessageFlagged" -> MessageFlagged(o.lng("channel_id"), o.lng("message_id"), o.lng("user_id"), o.getValue("score").jsonPrimitive.int, o.strs("reasons"))
    "BanAdd" -> BanAdd(o.lng("user_id"), o.lngOrNull("moderator_id"), o.strOrNull("reason"))
    "BanRemove" -> BanRemove(o.lng("user_id"), o.lngOrNull("moderator_id"))
    "NativeTimeout" -> NativeTimeout(o.lng("user_id"), o.lngOrNull("moderator_id"), o.lngOrNull("until"), o.strOrNull("reason"))
    "NativeKick" -> NativeKick(o.lng("user_id"), o.lngOrNull("moderator_id"), o.strOrNull("reason"))
    "AutoModExecution" -> AutoModExecution(o.lng("user_id"), o.lngOrNull("channel_id"), o.lng("rule_id"), o.str("action"), o.strOrNull("matched_content"))
    "MemberJoin" -> MemberJoin(o.lng("user_id"), o.lng("account_created_at"))
    "MemberLeave" -> MemberLeave(o.lng("user_id"))
    "InviteCreate" -> InviteCreate(o.str("code"), o.lng("channel_id"), o.lngOrNull("inviter_id"), o.lng("max_uses"), o.lng("max_age_secs"))
    "InviteDelete" -> InviteDelete(o.str("code"), o.lng("channel_id"))
    "InviteUse" -> InviteUse(o.strOrNull("code"), o.lng("user_id"))
    "MessageDelete" -> MessageDelete(o.lng("channel_id"), o.lng("message_id"), o.lngOrNull("author_id"), o.strOrNull("content"))
    "MessageBulkDelete" -> MessageBulkDelete(o.lng("channel_id"), o.lng("count"))
    "MessageEdit" -> MessageEdit(o.lng("channel_id"), o.lng("message_id"), o.lngOrNull("author_id"), o.strOrNull("before"), o.str("after"))
    "GuildObjectChange" -> GuildObjectChange(o.enum("object"), o.enum("change"), o.lngOrNull("id"), o.strOrNull("name"), o.strOrNull("detail"))
    "NicknameChange" -> NicknameChange(o.lng("user_id"), o.strOrNull("before"), o.strOrNull("after"))
    "AvatarChange" -> AvatarChange(o.lng("user_id"))
    "MemberRoles" -> MemberRoles(o.lng("user_id"), o.lngs("added"), o.lngs("removed"))
    "UsernameChange" -> UsernameChange(o.lng("user_id"), o.strOrNull("before"), o.str("after"))
    "Voice" -> Voice(o.lng("user_id"), o.enum("change"), o.lngOrNull("channel_id"), o.lngOrNull("from_channel_id"))
    "Reaction" -> Reaction(o.lng("channel_id"), o.lng("message_id"), o.lng("user_id"), o.str("emoji"), o.lngOrNull("emoji_id"), o.getValue("added").jsonPrimitive.boolean)
    "ThreadChange" -> ThreadChange(o.lng("thread_id"), o.lngOrNull("parent_id"), o.enum("change"), o.strOrNull("name"))
    "PinsUpdate" -> PinsUpdate(o.lng("channel_id"))
    "ScanScore" -> ScanScore(o.lng("channel_id"), o.lng("message_id"), o.lng("user_id"), o.getValue("score").jsonPrimitive.int, o.strs("reasons"))
    "MessageCreate" -> MessageCreate(o.lng("channel_id"), o.lng("message_id"), o.lng("author_id"), o.str("content"), o.strs("attachment_urls"))
    "Presence" -> Presence(o.lng("user_id"), o.str("status"), o.strOrNull("activity"))
    "Typing" -> Typing(o.lng("channel_id"), o.lng("user_id"))
    "Interaction" -> Interaction(o.lng("user_id"), o.lngOrNull("channel_id"), o.str("name"))
    "Gateway" -> Gateway(o.str("gateway_kind"))
    else -> error("unknown golden event kind $kind")
}

private fun assertEmbedEquals(expected: JsonObject, actual: MessageEmbed, what: String) {
    assertEquals(expected.str("title"), actual.title, "$what title")
    assertEquals(expected.strOrNull("description"), actual.description, "$what description")
    assertEquals(expected.lng("color").toInt(), actual.colorRaw and 0xFFFFFF, "$what colour")
    val fields = expected.getValue("fields").jsonArray.map { it.jsonObject }
    assertEquals(fields.size, actual.fields.size, "$what field count")
    for ((i, f) in fields.withIndex()) {
        val a = actual.fields[i]
        assertEquals(f.str("name"), a.name, "$what field $i name")
        assertEquals(f.str("value"), a.value, "$what field $i value")
        assertEquals(f.getValue("inline").jsonPrimitive.boolean, a.isInline, "$what field $i inline")
    }
    assertEquals(expected.getValue("footer").jsonObject.str("text"), actual.footer?.text, "$what footer")
    assertTrue(expected.getValue("timestamp") is JsonNull && expected.getValue("author") is JsonNull)
    assertNull(actual.timestamp, "$what timestamp")
    assertNull(actual.author, "$what author")
    assertNull(actual.url, "$what url")
    assertNull(actual.image, "$what image")
    assertNull(actual.thumbnail, "$what thumbnail")
    assertNull(actual.videoInfo, "$what video")
    assertNull(actual.siteProvider, "$what provider")
    assertEquals(expected.str("kind"), actual.type.name.lowercase(), "$what kind")
    assertEquals(expected.getValue("chars").jsonPrimitive.int, embedChars(actual), "$what chars")
}

class LoggingGoldenTest {
    @Test
    fun constantsMatchRust() {
        val c = golden.getValue("constants").jsonObject
        assertEquals(c.getValue("message_embeds_total_max").jsonPrimitive.int, MESSAGE_EMBEDS_TOTAL_MAX)
        assertEquals(c.getValue("message_embeds_max").jsonPrimitive.int, MESSAGE_EMBEDS_MAX)
        assertEquals(c.getValue("event_embed_max").jsonPrimitive.int, EVENT_EMBED_MAX)
    }

    @Test
    fun levelTableMatchesRust() {
        val table = golden.getValue("level_table").jsonArray.map { it.jsonObject }
        assertEquals(VARIANTS, table.size)
        val events = samples("x", 1)
        for ((i, row) in table.withIndex()) {
            // The sample list is in declaration order, like the table.
            assertEquals(row.str("kind"), events[i]::class.simpleName, "row $i")
            assertEquals(row.getValue("min_level").jsonPrimitive.int, minLevel(events[i]), row.str("kind"))
        }
    }

    @Test
    fun logEmbedsMatchRust() {
        val cases = golden.getValue("embeds").jsonArray.map { it.jsonObject }
        assertEquals(441, cases.size)
        for (c in cases) {
            val what = c.str("name")
            val event = decodeEvent(c.getValue("event").jsonObject)
            assertEquals(c.getValue("level").jsonPrimitive.int, minLevel(event), "$what level")
            assertEmbedEquals(c.getValue("embed").jsonObject, toEmbed(event), what)
        }
    }

    @Test
    fun packMatchesRust() {
        val batches = golden.getValue("pack").jsonArray.map { it.jsonObject }
        assertEquals(6, batches.size)
        for (b in batches) {
            val what = b.str("name")
            val embeds = b.getValue("events").jsonArray.map { toEmbed(decodeEvent(it.jsonObject)) }
            val packed = pack(embeds)
            val chunks = b.getValue("chunks").jsonArray.map { c -> c.jsonArray.map { it.jsonPrimitive.int } }
            assertEquals(chunks.map { it.size }, packed.map { it.size }, "$what chunk sizes")
            // Same embeds in the same order, split at the same places.
            val flat = packed.flatten()
            assertEquals(embeds.size, flat.size, what)
            var at = 0
            for ((ci, idx) in chunks.withIndex()) {
                for ((k, i) in idx.withIndex()) {
                    assertEquals(i, at + k, "$what chunk $ci is contiguous")
                    assertTrue(embeds[i] === packed[ci][k], "$what chunk $ci item $k")
                }
                at += idx.size
            }
            assertEquals(
                b.getValue("chunk_chars").jsonArray.map { it.jsonPrimitive.int },
                packed.map { m -> m.sumOf(::embedChars) },
                "$what chunk chars",
            )
        }
    }
}
