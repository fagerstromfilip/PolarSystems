package net.polarsystems.i18n

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TranslatorTest {
    private val translator = Translator()

    private val golden: JsonArray by lazy {
        val dir = File(System.getProperty("polar.testdata"))
        Json.parseToJsonElement(File(dir, "i18n.json").readText()) as JsonArray
    }

    private fun argsOf(o: JsonObject): Map<String, Any> =
        o.mapValues { (_, v) ->
            val p = v.jsonPrimitive
            if (p.isString) p.content else p.long
        }

    @Test
    fun everyGoldenTextMatches() {
        val failures = mutableListOf<String>()
        for (entry in golden) {
            val o = entry.jsonObject
            val key = o["key"]!!.jsonPrimitive.content
            val args = argsOf(o["args"]!!.jsonObject)
            val expected = o["text"]!!.jsonPrimitive.content
            val actual = translator.t(Locale.EN, key, args)
            if (actual != expected) failures += "$key $args\n  expected: $expected\n  actual:   $actual"
        }
        assertTrue(failures.isEmpty(), "${failures.size} mismatches:\n" + failures.take(10).joinToString("\n"))
    }

    @Test
    fun missingKeyReturnsKey() {
        assertEquals("nope", translator.t(Locale.EN, "nope"))
        assertFalse(translator.has("nope"))
    }

    /**
     * Message ids added after 0.4.0 (the golden is frozen at Rust's keys). Every 0.5.0 feature adds its own pattern here;
     * the texts of the 0.4.0 keys stay checked by [everyGoldenTextMatches].
     */
    private val addedAfter040 = listOf(
        Regex("(cmd|help)-(verify|unverify)(-.*)?"),
        Regex("cmd-(purge|slowmode)(-.*)?"),
        Regex("help-(purge|slowmode)(-.*)?"),
        Regex("(purge|slowmode)-.*"),
        Regex("err-(purge|slowmode)-.*"),
        Regex("modlog-title-(purge|slowmode)"),
        Regex("modlog-field-(channel|deleted|filters|skipped|slowmode)"),
        Regex("modlog-purge-.*"),
        Regex("cmd-(lock|unlock)(-.*)?"),
        Regex("help-(lock|unlock)(-.*)?"),
        Regex("(lock|unlock)-.*"),
        Regex("err-(lock|slowmode)-.*"),
        Regex("modlog-title-(lock|unlock)(-server)?"),
        Regex("modlog-field-(channels|roles-skipped)"),
        Regex("cmd-raid(-.*)?"),
        Regex("help-raid(-.*)?"),
        Regex("raid-.*"),
        Regex("modlog-title-raid-(on|off)"),
        Regex("modlog-field-channels-restored"),
        Regex("err-raid-.*"),
        Regex("cmd-note(-.*)?"),
        Regex("help-note(-.*)?"),
        Regex("note-.*"),
        Regex("err-note-.*"),
        Regex("modlog-title-note-(add|remove)"),
        Regex("modlog-field-note-(id|author)"),
        Regex("lookup-(field-notes|notes-.*)"),
        Regex("privacy-my-notes-.*"),
        Regex("cmd-config-weekly-report(-.*)?"),
        Regex("help-config-sub-weekly-report(-.*)?"),
        Regex("config-weekly-report-.*"),
        Regex("config-view-weekly-report(-.*)?"),
        Regex("weekly-report-.*"),
        Regex("cmd-config-log-everything(-.*)?"),
        Regex("help-config-sub-log-everything(-.*)?"),
        Regex("config-log-everything-.*"),
        Regex("config-view-log-everything(-.*)?"),
        Regex("log-title-message-(part|details)"),
        Regex("log-field-(embeds|stickers|poll|ids|actor)"),
        Regex("log-(actor-own|truncated|and-more|embeds-count)"),
        // 0.8: dashboard setting changes as embeds
        Regex("log-title-dashboard"),
        Regex("log-field-setting"),
        Regex("help-fun-note"),
        Regex("cmd-scanner-phrase(-.*)?"),
        Regex("help-scanner-sub-phrase-.*"),
        Regex("scanner-phrase-.*"),
        Regex("err-scanner-phrase-.*"),
        Regex("scan-(reason|explain)-custom-phrase"),
        Regex("cmd-check(-.*)?"),
        Regex("help-check(-.*)?"),
        Regex("check-.*"),
        Regex("err-check-.*"),
        Regex("scanner-analyze-field-image-text"),
        Regex("cmd-(welcome|rolemenu)(-.*)?"),
        Regex("help-(welcome|rolemenu)(-.*)?"),
        Regex("(welcome|rolemenu)-.*"),
        Regex("err-(welcome|rolemenu|role)-.*"),
        Regex("cmd-ticket(-.*)?"),
        Regex("(cmd|help)-server(-.*)?"),
        Regex("(cmd|help)-link(-.*)?"),
        Regex("err-game-.*"),
        Regex("err-(link|pair)-.*"),
        Regex("game-.*"),
        Regex("err-game-.*"),
        Regex("help-ticket(-.*)?"),
        Regex("ticket-.*"),
        Regex("err-ticket-.*"),
        Regex("modlog-title-ticket-(open|close)"),
        Regex("modlog-field-ticket(-closed-by)?"),
        Regex("modlog-ticket-deleted"),
        Regex("privacy-my-tickets-.*"),
    )

    @Test
    fun keysEqualGoldenKeysPlusThoseAddedSince() {
        val goldenKeys = golden.map { it.jsonObject["key"]!!.jsonPrimitive.content }.toSet()
        assertTrue(translator.keys.containsAll(goldenKeys), "0.4.0 keys went missing: ${goldenKeys - translator.keys}")
        val extra = translator.keys - goldenKeys
        val unexplained = extra.filter { key -> addedAfter040.none { it.matches(key) } }
        assertTrue(unexplained.isEmpty(), "keys neither in the 0.4.0 golden nor registered as added since: $unexplained")
        assertTrue(extra.isNotEmpty())
    }

    @Test
    fun resourceNamesInRustOrder() {
        assertEquals(20, Resources.NAMES.size)
        assertEquals("main", Resources.NAMES.first())
        assertEquals("fun", Resources.NAMES.last())
    }

    @Test
    fun localeFallsBackToEnglish() {
        assertEquals(Locale.EN, Locale.fromDiscordOrDefault("de"))
        assertEquals(Locale.EN, Locale.fromDiscordOrDefault(null))
    }

    private fun one(src: String, key: String, args: Map<String, Any> = emptyMap()): String =
        Formatter(FluentResource.parse("test", src).messages).format(key, args)

    @Test
    fun parserHandlesIndentAndSelect() {
        val src = """
            # comment
            a = Hello { ${'$'}name }
            b = first
                second
                  third

                after blank
            c = { ${'$'}count ->
                [one] one thing
               *[other] { ${'$'}count } things
            }
            d = { "{" }x
        """.trimIndent()
        assertEquals("Hello Bo", one(src, "a", mapOf("name" to "Bo")))
        assertEquals("Hello {${'$'}name}", one(src, "a"))
        assertEquals("first\nsecond\n  third\n\nafter blank", one(src, "b"))
        assertEquals("one thing", one(src, "c", mapOf("count" to 1)))
        assertEquals("5 things", one(src, "c", mapOf("count" to 5)))
        assertEquals("{x", one(src, "d"))
    }

    @Test
    fun parseErrorNamesTheFile() {
        val e = assertFailsWith<IllegalArgumentException> { FluentResource.parse("broken.ftl", "a = { ${'$'}x") }
        assertTrue(e.message!!.contains("broken.ftl"))
    }
}
