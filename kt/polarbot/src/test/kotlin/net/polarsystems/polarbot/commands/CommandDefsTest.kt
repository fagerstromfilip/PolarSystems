package net.polarsystems.polarbot.commands

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the comparison looks at; everything else (versions, localizations, ids) is ignored. */
internal fun normalize(command: JsonObject): JsonObject = JsonObject(
    mapOf(
        "name" to command.str("name"),
        "type" to JsonPrimitive(command.num("type") ?: 1.0),
        "description" to JsonPrimitive(command["description"].text() ?: ""),
        "options" to JsonArray((command["options"] as? JsonArray).orEmpty().map { normalizeOption(it.jsonObject) }),
        "contexts" to sortedNumbers(command["contexts"]),
        "integration_types" to sortedNumbers(command["integration_types"]),
        "default_member_permissions" to (command["default_member_permissions"].text()?.let(::JsonPrimitive) ?: JsonNull),
    ),
)

private fun normalizeOption(o: JsonObject): JsonObject = JsonObject(
    buildMap {
        put("name", o.str("name"))
        put("type", JsonPrimitive(o.num("type")))
        put("description", JsonPrimitive(o["description"].text() ?: ""))
        put("required", JsonPrimitive((o["required"] as? JsonPrimitive)?.booleanOrNull ?: false))
        put("autocomplete", JsonPrimitive((o["autocomplete"] as? JsonPrimitive)?.booleanOrNull ?: false))
        for (key in listOf("min_length", "max_length", "min_value", "max_value")) {
            o[key].takeUnless { it == null || it is JsonNull }?.let { put(key, JsonPrimitive(it.jsonPrimitive.doubleOrNull)) }
        }
        put("choices", JsonArray((o["choices"] as? JsonArray).orEmpty().map { c ->
            JsonObject(mapOf("name" to c.jsonObject.str("name"), "value" to JsonPrimitive(c.jsonObject["value"].text())))
        }))
        put("channel_types", sortedNumbers(o["channel_types"]))
        put("options", JsonArray((o["options"] as? JsonArray).orEmpty().map { normalizeOption(it.jsonObject) }))
    },
)

private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.let {
    it.doubleOrNull?.let { d -> if (d == Math.floor(d)) d.toLong().toString() else d.toString() } ?: it.contentOrNull
}

private fun JsonObject.str(key: String): JsonPrimitive = JsonPrimitive(this[key].text())
private fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
private fun sortedNumbers(e: JsonElement?): JsonArray =
    JsonArray(((e as? JsonArray).orEmpty()).map { it.jsonPrimitive.doubleOrNull!! }.sorted().map(::JsonPrimitive))

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

private fun golden(): Map<String, JsonObject> {
    val file = Path.of(System.getProperty("polar.testdata"), "commands.json")
    return Json.parseToJsonElement(Files.readString(file)).jsonArray.map { it.jsonObject }.associateBy { it.str("name").content }
}

private fun actual(data: CommandData): JsonObject = Json.parseToJsonElement(data.toData().toString()).jsonObject

/** Empty when [data] equals the golden entry of the same name; otherwise a description of the first difference. */
internal fun diffAgainstGolden(data: CommandData, golden: Map<String, JsonObject>, ignoreOptions: Set<String> = emptySet()): String? {
    val expected = golden[data.name] ?: return "no golden command named ${data.name}"
    val want = normalize(expected)
    val got = actual(data).let { a ->
        if (ignoreOptions.isEmpty()) a
        else JsonObject(a + ("options" to JsonArray((a["options"] as? JsonArray).orEmpty().filter { it.jsonObject.str("name").content !in ignoreOptions })))
    }.let(::normalize)
    return if (want == got) null else "command ${data.name} differs\n  golden: $want\n  kotlin: $got"
}

/**
 * Commands added after 0.4.0: they have no Rust golden. Everything else must keep matching `commands.json` exactly;
 * each name here needs a definition test of its own ([CommandDefsTest.newCommandsAreDefinedAsPlanned]).
 */
internal val ADDED_AFTER_0_4_0: Set<String> = setOf("purge", "slowmode", "lock", "unlock", "raid", "note", "check", "Check with PolarBot", "welcome", "rolemenu", "ticket", "server", "link", "verify", "unverify")

/**
 * 0.4.0 commands that gained subcommands or groups: the new top-level option names per command. Everything else about the
 * command, and every other option, must still match the golden.
 */
internal val EXTENDED_AFTER_0_4_0: Map<String, Set<String>> = mapOf("scanner" to setOf("phrase"), "config" to setOf("weekly-report", "log-everything"))

class CommandDefsTest {
    @Test
    fun commandDefinitionsMatchRust() {
        val golden = golden()
        for (data in net.polarsystems.polarbot.visibility.prepareCommands(Commands.all())) {
            if (data.name in ADDED_AFTER_0_4_0) continue
            val diff = diffAgainstGolden(data, golden, EXTENDED_AFTER_0_4_0[data.name].orEmpty())
            assertEquals(null, diff, diff)
        }
    }

    @Test
    fun everyFrozenCommandIsStillRegisteredAndNewOnesAreNotInTheGolden() {
        val registered = Commands.all().map { it.name }.toSet()
        for (name in golden().keys) assertTrue(name in registered, "0.4.0 command $name disappeared")
        for (name in ADDED_AFTER_0_4_0) {
            assertTrue(name in registered, "$name is listed as new but not registered")
            assertTrue(name !in golden().keys, "$name is in the 0.4.0 golden, so it is not new")
        }
    }

    @Test
    fun newCommandsAreDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        fun cmd(name: String) = Json.parseToJsonElement(all.getValue(name).toData().toString()).jsonObject
        fun options(name: String) = cmd(name)["options"]!!.jsonArray.map { it.jsonObject }
        for (name in listOf("purge", "slowmode", "lock", "unlock")) {
            val c = cmd(name)
            assertEquals(listOf(0.0), c["contexts"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }) // guild only
            assertEquals(listOf(0.0), c["integration_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }) // guild install
            assertEquals("0", c["default_member_permissions"]!!.jsonPrimitive.content) // hidden until /perms authorize
        }
        val purge = options("purge")
        assertEquals(listOf("amount", "user", "contains", "bots"), purge.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(true, false, false, false), purge.map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false })
        assertEquals(listOf(4.0, 6.0, 3.0, 5.0), purge.map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertEquals(1.0, purge[0]["min_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(100.0, purge[0]["max_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(100.0, purge[2]["max_length"]!!.jsonPrimitive.doubleOrNull)
        val slow = options("slowmode")
        assertEquals(listOf("seconds", "channel"), slow.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(true, false), slow.map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false })
        assertEquals(0.0, slow[0]["min_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(21_600.0, slow[0]["max_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(7, slow[1]["type"]!!.jsonPrimitive.doubleOrNull!!.toInt())
        val lock = options("lock")
        assertEquals(listOf("channel", "reason", "server"), lock.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(false, false, false), lock.map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false })
        assertEquals(listOf(7.0, 3.0, 5.0), lock.map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertEquals(listOf(0, 5, 15, 16), lock[0]["channel_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull!!.toInt() }.sorted())
        assertEquals(500.0, lock[1]["max_length"]!!.jsonPrimitive.doubleOrNull)
        val unlock = options("unlock")
        assertEquals(listOf("channel", "server"), unlock.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(7.0, 5.0), unlock.map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertEquals(listOf(0, 5, 15, 16), unlock[0]["channel_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull!!.toInt() }.sorted())
        for (name in listOf("purge", "slowmode", "lock", "unlock")) assertTrue(cmd(name)["description"]!!.jsonPrimitive.content.length in 1..100)
    }

    @Test
    fun raidIsDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        val raid = Json.parseToJsonElement(all.getValue("raid").toData().toString()).jsonObject
        assertEquals(listOf(0.0), raid["contexts"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull })
        assertEquals(listOf(0.0), raid["integration_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull })
        assertEquals("0", raid["default_member_permissions"]!!.jsonPrimitive.content)
        val subs = raid["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("on", "off", "status", "settings"), subs.map { it["name"]!!.jsonPrimitive.content })
        assertTrue(subs.all { it["type"]!!.jsonPrimitive.doubleOrNull == 1.0 })
        for (s in listOf(0, 1, 2)) assertTrue(subs[s]["options"] == null || subs[s]["options"]!!.jsonArray.isEmpty())
        val opts = subs[3]["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("joins", "window", "auto-lock"), opts.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(4.0, 4.0, 5.0), opts.map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertTrue(opts.all { it["required"]?.jsonPrimitive?.booleanOrNull != true }, "every settings option is optional")
        assertEquals(3.0, opts[0]["min_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(100.0, opts[0]["max_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(10.0, opts[1]["min_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(600.0, opts[1]["max_value"]!!.jsonPrimitive.doubleOrNull)
        assertTrue(raid["description"]!!.jsonPrimitive.content.length in 1..100)
        assertEquals(net.polarsystems.polarbot.permissions.Level.MOD, net.polarsystems.polarbot.commands.raidRequiredLevel("on"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.MOD, net.polarsystems.polarbot.commands.raidRequiredLevel("off"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.MOD, net.polarsystems.polarbot.commands.raidRequiredLevel("status"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.commands.raidRequiredLevel("settings"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.OWNER, net.polarsystems.polarbot.commands.raidRequiredLevel("nope"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.OWNER, net.polarsystems.polarbot.commands.raidRequiredLevel(null))
    }

    @Test
    fun checkIsDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        fun cmd(name: String) = Json.parseToJsonElement(all.getValue(name).toData().toString()).jsonObject
        val everywhere = listOf(0.0, 1.0, 2.0) // guild, bot DM, private channel
        val installs = listOf(0.0, 1.0) // guild install, user install
        for (name in listOf("check", "Check with PolarBot")) {
            val c = cmd(name)
            assertEquals(everywhere, c["contexts"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }.sortedBy { it }, name)
            assertEquals(installs, c["integration_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }.sortedBy { it }, name)
            assertEquals(null, c["default_member_permissions"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.jsonPrimitive?.content, "$name is open to everyone")
        }
        assertEquals(1.0, cmd("check")["type"]?.jsonPrimitive?.doubleOrNull ?: 1.0)
        assertEquals(3.0, cmd("Check with PolarBot")["type"]!!.jsonPrimitive.doubleOrNull)
        val opts = cmd("check")["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("text", "image"), opts.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(3.0, 11.0), opts.map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertEquals(listOf(false, false), opts.map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false })
        assertEquals(2000.0, opts[0]["max_length"]!!.jsonPrimitive.doubleOrNull)
        assertTrue(cmd("check")["description"]!!.jsonPrimitive.content.length in 1..100)
        assertTrue(opts.all { it["description"]!!.jsonPrimitive.content.length in 1..100 })
        assertEquals(null, net.polarsystems.polarbot.visibility.requiredLevel("check"))
        assertTrue(net.polarsystems.polarbot.visibility.alwaysVisible("check"))
        assertTrue(net.polarsystems.polarbot.visibility.alwaysVisible("Check with PolarBot"))
    }

    @Test
    fun noteIsDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        val note = Json.parseToJsonElement(all.getValue("note").toData().toString()).jsonObject
        assertEquals(listOf(0.0), note["contexts"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull })
        assertEquals(listOf(0.0), note["integration_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull })
        assertEquals("0", note["default_member_permissions"]!!.jsonPrimitive.content)
        val subs = note["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("add", "list", "remove"), subs.map { it["name"]!!.jsonPrimitive.content })
        assertTrue(subs.all { it["type"]!!.jsonPrimitive.doubleOrNull == 1.0 })
        fun opts(i: Int) = subs[i]["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "text"), opts(0).map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(6.0, 3.0), opts(0).map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertEquals(1.0, opts(0)[1]["min_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(1000.0, opts(0)[1]["max_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(listOf("user"), opts(1).map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf("id"), opts(2).map { it["name"]!!.jsonPrimitive.content })
        assertEquals(4.0, opts(2)[0]["type"]!!.jsonPrimitive.doubleOrNull)
        for (s in 0..2) assertTrue(opts(s).all { it["required"]!!.jsonPrimitive.booleanOrNull == true }, "every /note option is required")
        assertTrue(note["description"]!!.jsonPrimitive.content.length in 1..100)
        assertEquals(net.polarsystems.polarbot.permissions.Level.MOD, net.polarsystems.polarbot.visibility.requiredLevel("note"))
    }

    /**
     * `/config` is a 0.4.0 command that gained the `weekly-report` subcommand: [commandDefinitionsMatchRust] still checks
     * the command and every pre-existing subcommand against the golden ([EXTENDED_AFTER_0_4_0] only skips the new one).
     */
    @Test
    fun configWeeklyReportIsDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        val config = Json.parseToJsonElement(all.getValue("config").toData().toString()).jsonObject
        val subs = config["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("log-channel", "log-level", "announcements-channel", "weekly-report", "log-everything", "view"), subs.map { it["name"]!!.jsonPrimitive.content })
        val weekly = subs.first { it["name"]!!.jsonPrimitive.content == "weekly-report" }
        assertEquals(1.0, weekly["type"]!!.jsonPrimitive.doubleOrNull)
        val opts = weekly["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("enabled"), opts.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(5.0, opts[0]["type"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(true, opts[0]["required"]!!.jsonPrimitive.booleanOrNull)
        assertTrue(weekly["description"]!!.jsonPrimitive.content.length in 1..100)
        assertTrue(opts[0]["description"]!!.jsonPrimitive.content.length in 1..100)
        assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.commands.configRequiredLevel("weekly-report"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.visibility.requiredLevel("config"))
    }

    @Test
    fun welcomeAndRolemenuAreDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        fun cmd(name: String) = Json.parseToJsonElement(all.getValue(name).toData().toString()).jsonObject
        for (name in listOf("welcome", "rolemenu")) {
            val c = cmd(name)
            assertEquals(listOf(0.0), c["contexts"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }, name) // guild only
            assertEquals(listOf(0.0), c["integration_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }, name) // guild install
            assertEquals("0", c["default_member_permissions"]!!.jsonPrimitive.content, name) // hidden until /perms authorize
            assertTrue(c["description"]!!.jsonPrimitive.content.length in 1..100, name)
            assertTrue(c["options"]!!.jsonArray.all { it.jsonObject["type"]!!.jsonPrimitive.doubleOrNull == 1.0 }, "$name has subcommands only")
            assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.visibility.requiredLevel(name), name)
        }
        fun subs(name: String) = cmd(name)["options"]!!.jsonArray.map { it.jsonObject }
        fun opts(sub: JsonObject) = (sub["options"]?.jsonArray ?: JsonArray(emptyList())).map { it.jsonObject }
        fun names(list: List<JsonObject>) = list.map { it["name"]!!.jsonPrimitive.content }
        fun required(list: List<JsonObject>) = list.map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false }
        fun types(list: List<JsonObject>) = list.map { it["type"]!!.jsonPrimitive.doubleOrNull }

        val welcome = subs("welcome")
        assertEquals(listOf("set", "off", "test", "autorole", "autorole-off"), names(welcome))
        assertEquals(listOf("channel", "message"), names(opts(welcome[0])))
        assertEquals(listOf(7.0, 3.0), types(opts(welcome[0])))
        assertEquals(listOf(true, true), required(opts(welcome[0])))
        assertEquals(listOf(0, 5), opts(welcome[0])[0]["channel_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull!!.toInt() }.sorted())
        assertEquals(1.0, opts(welcome[0])[1]["min_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(1000.0, opts(welcome[0])[1]["max_length"]!!.jsonPrimitive.doubleOrNull)
        for (i in listOf(1, 2, 4)) assertEquals(emptyList(), opts(welcome[i]), "no options")
        assertEquals(listOf("role"), names(opts(welcome[3])))
        assertEquals(listOf(8.0), types(opts(welcome[3])))
        assertEquals(listOf(true), required(opts(welcome[3])))

        val menu = subs("rolemenu")
        assertEquals(listOf("create", "add", "remove"), names(menu))
        assertEquals(listOf("channel", "title", "description"), names(opts(menu[0])))
        assertEquals(listOf(7.0, 3.0, 3.0), types(opts(menu[0])))
        assertEquals(listOf(true, true, false), required(opts(menu[0])))
        assertEquals(256.0, opts(menu[0])[1]["max_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(2000.0, opts(menu[0])[2]["max_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(listOf("message", "role", "label", "emoji"), names(opts(menu[1])))
        assertEquals(listOf(3.0, 8.0, 3.0, 3.0), types(opts(menu[1])))
        assertEquals(listOf(true, true, false, false), required(opts(menu[1])))
        assertEquals(100.0, opts(menu[1])[2]["max_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(listOf("message", "role"), names(opts(menu[2])))
        assertEquals(listOf(true, true), required(opts(menu[2])))

        assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.commands.welcomeRequiredLevel("set"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.commands.welcomeRequiredLevel("autorole-off"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.OWNER, net.polarsystems.polarbot.commands.welcomeRequiredLevel("nope"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.OWNER, net.polarsystems.polarbot.commands.welcomeRequiredLevel(null))
        assertEquals(net.polarsystems.polarbot.permissions.Level.ADMIN, net.polarsystems.polarbot.commands.rolemenuRequiredLevel("add"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.OWNER, net.polarsystems.polarbot.commands.rolemenuRequiredLevel("nope"))
        assertEquals(net.polarsystems.polarbot.permissions.Level.OWNER, net.polarsystems.polarbot.commands.rolemenuRequiredLevel(null))
    }

    @Test
    fun serverAndLinkAreDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        fun cmd(n: String) = Json.parseToJsonElement(all.getValue(n).toData().toString()).jsonObject
        val server = cmd("server")
        assertEquals(listOf(0.0), server["contexts"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }) // guild only
        assertEquals("0", server["default_member_permissions"]!!.jsonPrimitive.content) // hidden until /perms authorize
        val subs = server["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("status", "start", "stop", "restart", "setup", "remove", "unlink", "logs", "create", "version", "channel", "address", "icon"), subs.map { it["name"]!!.jsonPrimitive.content })
        fun opts(i: Int) = subs[i]["options"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
        assertEquals(listOf(false), opts(0).map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false })
        for (i in 1..3) assertEquals(listOf(true), opts(i).map { it["required"]!!.jsonPrimitive.booleanOrNull })
        assertEquals(listOf("game", "public"), opts(4).map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf("game", "delete-channels"), opts(5).map { it["name"]!!.jsonPrimitive.content })
        assertTrue(subs.all { it["description"]!!.jsonPrimitive.content.length in 1..100 })
        val link = cmd("link")
        assertEquals("0", link["default_member_permissions"]?.jsonPrimitive?.contentOrNull) // /link is Admin only
        val lsubs = link["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("polarmanager"), lsubs.map { it["name"]!!.jsonPrimitive.content })
        val verify = cmd("verify")
        assertEquals(null, verify["default_member_permissions"]?.jsonPrimitive?.contentOrNull)
        assertEquals(null, cmd("unverify")["default_member_permissions"]?.jsonPrimitive?.contentOrNull)
        val code = verify["options"]!!.jsonArray.single().jsonObject
        assertEquals(listOf(10.0, 10.0), listOf(code["min_length"], code["max_length"]).map { it!!.jsonPrimitive.doubleOrNull })
    }

    @Test
    fun ticketIsDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        val c = Json.parseToJsonElement(all.getValue("ticket").toData().toString()).jsonObject
        assertEquals(listOf(0.0), c["contexts"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }) // guild only
        assertEquals(listOf(0.0), c["integration_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }) // guild install
        // Everyone sees /ticket (the opener closes their own ticket); the level checks are in the bot.
        assertEquals(null, c["default_member_permissions"]?.jsonPrimitive?.contentOrNull)
        assertTrue(net.polarsystems.polarbot.visibility.alwaysVisible("ticket"))
        assertEquals(null, net.polarsystems.polarbot.visibility.requiredLevel("ticket"))
        assertTrue(c["description"]!!.jsonPrimitive.content.length in 1..100)
        val subs = c["options"]!!.jsonArray.map { it.jsonObject }
        assertTrue(subs.all { it["type"]!!.jsonPrimitive.doubleOrNull == 1.0 }, "subcommands only")
        assertEquals(listOf("panel", "close", "add"), subs.map { it["name"]!!.jsonPrimitive.content })
        assertTrue(subs.all { it["description"]!!.jsonPrimitive.content.length in 1..100 })
        fun opts(i: Int) = subs[i]["options"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
        // panel: channel (required, text channels only)
        assertEquals(listOf("channel"), opts(0).map { it["name"]!!.jsonPrimitive.content })
        assertEquals(7.0, opts(0)[0]["type"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(true, opts(0)[0]["required"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(listOf(0.0), opts(0)[0]["channel_types"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull })
        // close: optional reason of at most 200 characters
        assertEquals(listOf("reason"), opts(1).map { it["name"]!!.jsonPrimitive.content })
        assertEquals(3.0, opts(1)[0]["type"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(false, opts(1)[0]["required"]?.jsonPrimitive?.booleanOrNull ?: false)
        assertEquals(200.0, opts(1)[0]["max_length"]!!.jsonPrimitive.doubleOrNull)
        // add: user (required)
        assertEquals(listOf("user"), opts(2).map { it["name"]!!.jsonPrimitive.content })
        assertEquals(6.0, opts(2)[0]["type"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(true, opts(2)[0]["required"]!!.jsonPrimitive.booleanOrNull)
    }

    @Test
    fun scannerPhraseGroupIsDefinedAsPlanned() {
        val all = net.polarsystems.polarbot.visibility.prepareCommands(Commands.all()).associateBy { it.name }
        val scanner = Json.parseToJsonElement(all.getValue("scanner").toData().toString()).jsonObject
        val group = scanner["options"]!!.jsonArray.map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == "phrase" }
        assertEquals(2, group["type"]!!.jsonPrimitive.doubleOrNull!!.toInt()) // subcommand group
        val subs = group["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("add", "remove", "list"), subs.map { it["name"]!!.jsonPrimitive.content })
        assertTrue(subs.all { it["type"]!!.jsonPrimitive.doubleOrNull!!.toInt() == 1 })
        fun opts(sub: Int) = subs[sub]["options"]?.jsonArray.orEmpty().map { it.jsonObject }
        val add = opts(0)
        assertEquals(listOf("text", "weight"), add.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(3.0, 4.0), add.map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertEquals(listOf(true, true), add.map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false })
        assertEquals(3.0, add[0]["min_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(100.0, add[0]["max_length"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(1.0, add[1]["min_value"]!!.jsonPrimitive.doubleOrNull)
        assertEquals(5.0, add[1]["max_value"]!!.jsonPrimitive.doubleOrNull)
        val remove = opts(1)
        assertEquals(listOf("id", "text"), remove.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(listOf(4.0, 3.0), remove.map { it["type"]!!.jsonPrimitive.doubleOrNull })
        assertEquals(listOf(false, false), remove.map { it["required"]?.jsonPrimitive?.booleanOrNull ?: false })
        assertEquals(100.0, remove[1]["max_length"]!!.jsonPrimitive.doubleOrNull)
        assertTrue(opts(2).isEmpty())
        for (o in listOf(group) + subs + add + remove) assertTrue(o["description"]!!.jsonPrimitive.content.length in 1..100)
        // The 17 frozen subcommands are untouched and the command is still hidden until /perms authorize.
        assertEquals(17 + 1, scanner["options"]!!.jsonArray.size)
        assertEquals("0", scanner["default_member_permissions"]!!.jsonPrimitive.content)
    }

    @Test
    fun registeredCommandsAreUniquelyNamed() {
        val names = Commands.all().map { it.name }
        assertEquals(names.distinct(), names)
    }

    // The comparison itself: Rust's `about`, `gif`, `ban` rebuilt by hand must match their golden entries.

    @Test
    fun selfTestAboutMatchesGolden() {
        val about = Jda.slash("about", "Show the bot's version, license and source code")
            .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
        assertEquals(null, diffAgainstGolden(about, golden()))
    }

    @Test
    fun selfTestGifOptionsAndContextMenu() {
        val all = listOf(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
        val both = arrayOf(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)
        val gif = Jda.slash("gif", "Turn an image into a GIF, optionally with a caption on top")
            .setContexts(all).setIntegrationTypes(*both)
            .addOptions(
                OptionData(OptionType.ATTACHMENT, "image", "The image (PNG, JPEG, WebP or GIF, animated too)", true),
                OptionData(OptionType.STRING, "caption", "Text in a white bar above the image", false).setMaxLength(200),
            )
        assertEquals(null, diffAgainstGolden(gif, golden()))
        val menu = Jda.message("Make GIF").setContexts(all).setIntegrationTypes(*both)
        assertEquals(null, diffAgainstGolden(menu, golden()))
    }

    @Test
    fun selfTestChoicesAndPermissions() {
        val ban = Jda.slash("ban", "Ban a user from the server")
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .setDefaultPermissions(DefaultMemberPermissions.DISABLED)
            .addOptions(
                OptionData(OptionType.USER, "user", "User to ban", true),
                OptionData(OptionType.STRING, "reason", "Reason, shown in the audit log and the modlog", false).setMaxLength(500),
                OptionData(OptionType.STRING, "delete_messages", "Also delete the user's recent messages", false)
                    .addChoice("Don't delete any", "none").addChoice("Previous hour", "1h")
                    .addChoice("Previous 24 hours", "1d").addChoice("Previous 7 days", "7d"),
            )
        assertEquals(null, diffAgainstGolden(ban, golden()))
    }

    @Test
    fun comparisonDetectsDifferences() {
        val g = golden()
        val base = { Jda.slash("about", "Show the bot's version, license and source code")
            .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL) }
        val variants = mapOf(
            "description" to Jda.slash("about", "Something else")
                .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
                .setIntegrationTypes(IntegrationType.GUILD_INSTALL),
            "contexts" to base().setContexts(InteractionContextType.GUILD),
            "integration types" to base().setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL),
            "permissions" to base().setDefaultPermissions(DefaultMemberPermissions.DISABLED),
            "option" to base().addOption(OptionType.STRING, "x", "y"),
            "unknown name" to Jda.slash("nope", "x"),
        )
        for ((what, data) in variants) {
            assertTrue(diffAgainstGolden(data, g) != null, "a different $what must not match")
        }
        // Option details count too.
        val gifBase = Jda.slash("8ball", "Ask the magic 8-ball a yes/no question")
            .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)
        val good = gifBase.addOptions(OptionData(OptionType.STRING, "question", "Your question", true).setMaxLength(400))
        assertEquals(null, diffAgainstGolden(good, g))
        val bad = Jda.slash("8ball", "Ask the magic 8-ball a yes/no question")
            .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)
            .addOptions(OptionData(OptionType.STRING, "question", "Your question", true).setMaxLength(401))
        assertTrue(diffAgainstGolden(bad, g) != null)
    }
}
