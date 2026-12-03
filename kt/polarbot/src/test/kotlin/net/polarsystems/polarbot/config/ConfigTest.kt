package net.polarsystems.polarbot.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigTest {
    private val golden: JsonObject by lazy {
        val dir = File(System.getProperty("polar.testdata"))
        Json.parseToJsonElement(File(dir, "config.json").readText()).jsonObject
    }

    private fun source(s: ThreatSource) =
        JsonObject(mapOf("name" to JsonPrimitive(s.name), "url" to JsonPrimitive(s.url)))

    private fun idOrNull(v: Long?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)

    private fun toJson(c: Config): JsonObject = JsonObject(
        mapOf(
            "discord" to JsonObject(mapOf("dev_guild_id" to idOrNull(c.discord.devGuildId))),
            "database" to JsonObject(mapOf("path" to JsonPrimitive(c.database.path.toString()))),
            "log" to JsonObject(mapOf("level" to JsonPrimitive(c.log.level), "json" to JsonPrimitive(c.log.json))),
            "scanner" to JsonObject(
                mapOf(
                    "threatlists" to JsonArray(c.scanner.threatlists.map(::source)),
                    "adultlists" to JsonArray(c.scanner.adultlists.map(::source)),
                    "refresh_hours" to JsonPrimitive(c.scanner.refreshHours),
                    "max_list_bytes" to JsonPrimitive(c.scanner.maxListBytes),
                ),
            ),
            "web" to JsonObject(
                mapOf("bind" to JsonPrimitive(c.web.bind.toString()), "public_url" to JsonPrimitive(c.web.publicUrl)),
            ),
            "dns_health" to c.dnsHealth.let { d ->
                JsonObject(
                    mapOf(
                        "enabled" to JsonPrimitive(d.enabled),
                        "resolver" to JsonPrimitive(d.resolver.toString()),
                        "interval_secs" to JsonPrimitive(d.intervalSecs),
                        "timeout_secs" to JsonPrimitive(d.timeoutSecs),
                        "failures_before_alert" to JsonPrimitive(d.failuresBeforeAlert),
                        "successes_before_recovery" to JsonPrimitive(d.successesBeforeRecovery),
                        "canary_names" to JsonArray(d.canaryNames.map(::JsonPrimitive)),
                        "check_resolved" to JsonPrimitive(d.checkResolved),
                        "dnssec_good_name" to JsonPrimitive(d.dnssecGoodName),
                        "dnssec_bad_name" to JsonPrimitive(d.dnssecBadName),
                        "notify_user_id" to idOrNull(d.notifyUserId),
                        "notify_channel_id" to idOrNull(d.notifyChannelId),
                    ),
                )
            },
        ),
    )

    @Test
    fun defaultsMatchRust() {
        assertEquals(golden["defaults"]!!, toJson(Config.fromToml("")))
        assertEquals(Config(web = WebConfig(configured = true)), Config.fromToml("[scanner]\n[web]\n"))
        assertEquals(Config(), Config.fromToml("[scanner]\n"), "no [web] section: not configured")
    }

    @Test
    fun everyRustErrorIsAnError() {
        val errors = golden["errors"]!!.jsonArray
        assertEquals(42, errors.size)
        val own = Regex("must |duplicate|not valid|secret-looking")
        val linePrefix = Regex("^(invalid config: )line \\d+: ")
        for (e in errors) {
            val toml = e.jsonObject["toml"]!!.jsonPrimitive.content
            val expected = e.jsonObject["error"]!!.jsonPrimitive.content
            val ex = assertFailsWith<ConfigException>(toml) { Config.fromToml(toml) }
            if (own.containsMatchIn(expected)) {
                assertEquals(expected.replace(linePrefix, "$1"), ex.message, toml)
            }
            assertTrue(!ex.message!!.contains("supersecretvalue") && !ex.message!!.contains("hunter2"), ex.message)
        }
    }

    @Test
    fun secretKeysRefused() {
        val e = assertFailsWith<ConfigException> { Config.fromToml("[discord]\ntoken = \"x\"") }
        assertTrue(e.message!!.contains("`token`"))
        val e2 = assertFailsWith<ConfigException> { Config.fromToml("[a.b]\nPassword = 1") }
        assertTrue(e2.message!!.contains("`Password`"))
    }

    @Test
    fun parsesValues() {
        val c = Config.fromToml(
            "[discord]\ndev_guild_id = 0\n[database]\npath = \"/tmp/x.db\"\n[log]\nlevel = \"debug\"\njson = true\n" +
                "[web]\nbind = \"[::1]:9000\"\n[dns_health]\nenabled = true\ninterval_secs = 30\nnotify_user_id = 5\n",
        )
        assertEquals(0L, c.discord.devGuildId)
        assertEquals("/tmp/x.db", c.database.path.toString())
        assertEquals("debug", c.log.level)
        assertEquals("[::1]:9000", c.web.bind.toString())
        assertEquals(5L, c.dnsHealth.notifyUserId)
        assertNull(c.dnsHealth.notifyChannelId)
        assertFailsWith<ConfigException> { Config.fromToml("[web]\nbind = \"localhost:80\"") }
        assertFailsWith<ConfigException> { Config.fromToml("[log]\njson = \"yes\"") }
        assertFailsWith<ConfigException> { Config.fromToml("[scanner]\nrefresh_hours = -1") }
        assertFailsWith<ConfigException> { Config.fromToml("[scanner]\nrefresh_hours = 5.0") }
    }

    @Test
    fun loadMissingFileIsConfigException() {
        assertFailsWith<ConfigException> { Config.load(File("/nonexistent/polarbot.toml").toPath()) }
    }

    @Test
    fun deployConfigsParse() {
        val repo = File(System.getProperty("polar.repo"))
        Config.load(File(repo, "deploy/config.toml").toPath())
        Config.load(File(repo, "kt/polarbot/config.example.toml").toPath())
    }

    @Test
    fun duplicateKeysAndTablesRejected() {
        for (t in listOf(
            "a = 1\na = 2",
            "[t]\nx=1\n[t]\ny=2",
            "[log]\nlevel=\"info\"\nlevel=\"debug\"",
            "[log]\nlevel=\"info\"\n[log]\njson=true",
        )) assertFailsWith<ConfigException>(t) { Config.fromToml(t) }
    }

    @Test
    fun nineteenDigitIdsParseExactly() {
        assertEquals(1375916339582992424L, Config.fromToml("[discord]\ndev_guild_id = 1375916339582992424").discord.devGuildId)
        val dns = Config.fromToml(
            "[dns_health]\nnotify_user_id = 1250010334744285190\nnotify_channel_id = 9223372036854775807\n",
        ).dnsHealth
        assertEquals(1250010334744285190L, dns.notifyUserId)
        assertEquals(Long.MAX_VALUE, dns.notifyChannelId)
    }

    @Test
    fun integerAboveI64IsAnError() {
        val e = assertFailsWith<ConfigException> { Config.fromToml("[discord]\ndev_guild_id = 9223372036854775808") }
        assertTrue(!e.message!!.contains("9223372036854775808"), e.message)
        assertFailsWith<ConfigException> { Config.fromToml("[discord]\ndev_guild_id = 99999999999999999999999") }
    }

    @Test
    fun parseErrorsNeverEchoValues() {
        val leaks = listOf("abc9secret", "hunter2", "junkSECRET", "abcdef")
        for (t in listOf("token = 1abc9secret", "k = 0xZZhunter2", "token = \"ok\" junkSECRET", "x = 12345abcdef")) {
            val e = assertFailsWith<ConfigException>(t) { Config.fromToml(t) }
            for (l in leaks) assertTrue(!e.message!!.contains(l), e.message)
        }
    }

    @Test
    fun dottedKeysAndInlineTables() {
        assertTrue(Config.fromToml("dns_health.enabled = true").dnsHealth.enabled)
        assertEquals("debug", Config.fromToml("log = { level = \"debug\", json = false }").log.level)
        assertFailsWith<ConfigException> { Config.fromToml("log = { level = \"info\", bogus = 1 }") }
    }

    @Test
    fun nulInPathIsConfigException() {
        val e = assertFailsWith<ConfigException> { Config.fromToml("[database]\npath = \"a\\u0000b\"") }
        assertTrue(!e.message!!.contains("a\u0000b"))
    }

    @Test
    fun sourceUrlTable() {
        for (u in listOf("HTTPS://e.com/x", "https://[::1]:8080/x", "https://e.com./x", " https://e.com/x ", "\thttps://e.com/x\n", "https://e.com")) {
            assertTrue(isValidSourceUrl(u), u)
        }
        for (u in listOf("http://e.com", "https://user@e.com", "https://user:pw@e.com", "https://", "ftp://e.com", "")) {
            assertTrue(!isValidSourceUrl(u), u)
        }
    }

    @Test
    fun managerUrlMustBeSecureOrLocal() {
        assertEquals(null, Config.fromToml("").manager.url)
        assertEquals("ws://127.0.0.1:8080/v1/ws", Config.fromToml("[manager]\nurl = \"ws://127.0.0.1:8080/v1/ws\"").manager.url)
        assertEquals("wss://m.example/v1/ws", Config.fromToml("[manager]\nurl = \"wss://m.example/v1/ws\"").manager.url)
        for (bad in listOf("ws://10.0.0.5:8080/v1/ws", "http://127.0.0.1/", "ws://", "not a url")) {
            kotlin.test.assertFailsWith<ConfigException>(bad) { Config.fromToml("[manager]\nurl = \"$bad\"") }
        }
        kotlin.test.assertFailsWith<ConfigException> { Config.fromToml("[manager]\nname = \"Bad Name\"") }
    }
}
