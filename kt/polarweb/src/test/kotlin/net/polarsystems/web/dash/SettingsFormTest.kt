package net.polarsystems.web.dash

import kotlinx.html.stream.createHTML
import kotlinx.html.form
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.polarsystems.botapi.SettingDto
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsFormTest {
    private val tr = Translator(Resources.NAMES + Resources.WEB_NAMES)

    private fun render(settings: List<SettingDto>, level: Int = 3, errors: Map<String, String> = emptyMap(), submitted: Map<String, String>? = null): String {
        val form = SettingsForm(tr)
        return createHTML(prettyPrint = false).form { with(form) { render(settings, level, errors, submitted) } }
    }

    private val range = buildJsonObject { put("min", 1); put("max", 10) }
    private val choices = JsonArray(listOf(JsonPrimitive("delete"), JsonPrimitive("timeout")))

    @Test fun `each setting type renders its own control`() {
        val html = render(
            listOf(
                dto("scanner.enabled", "bool", JsonPrimitive(true)),
                dto("raid.joins", "int_range", JsonPrimitive(5), allowed = range),
                dto("scanner.punish-action", "enum", JsonPrimitive("timeout"), allowed = choices),
                dto("config.log-channel", "channel", JsonPrimitive("123")),
                dto("scanner.mod-role", "role", JsonNull),
                dto("welcome.message", "text", JsonPrimitive("Hello")),
                dto("perms.role-levels", "role_level_map", buildJsonObject { put("9", "admin") }),
                dto("scanner.allow-domains", "read_only", JsonArray(listOf(JsonPrimitive("a.example"), JsonPrimitive("b.example")))),
            ),
            level = 4,
        )
        assertContains(html, """<input type="checkbox" name="scanner.enabled" id="f-scanner-enabled" value="1" checked="checked">""")
        assertContains(html, """<input type="hidden" name="~scanner.enabled" value="1">""")
        assertContains(html, """<input type="number" name="raid.joins" id="f-raid-joins" value="5" min="1" max="10">""")
        assertContains(html, """<option value="delete">delete</option><option value="timeout" selected="selected">Time out the sender</option>""")
        assertContains(html, """name="config.log-channel"""")
        assertContains(html, """value="123"""")
        assertContains(html, """inputmode="numeric"""")
        assertContains(html, """name="scanner.mod-role"""")
        assertContains(html, """>Hello</textarea>""")
        assertContains(html, "<table>")
        assertContains(html, "<td>9</td><td>admin</td>")
        assertContains(html, "<code>a.example, b.example</code>")
        // the table and the read-only text are not form fields
        assertFalse(html.contains("""name="perms.role-levels""""))
        assertFalse(html.contains("""name="scanner.allow-domains""""))
        assertContains(html, "<h2>Scanner</h2>")
        assertContains(html, "Log channel")
    }

    @Test fun `a field above the user's level is disabled and says why`() {
        val html = render(listOf(dto("config.log-level", "int_range", JsonPrimitive(2), level = 4, allowed = range), dto("scanner.enabled", "bool", JsonPrimitive(false), level = 4)), level = 3)
        assertEquals(2, Regex("""disabled="disabled"""").findAll(html).count())
        assertContains(html, "You need the Owner level on this Discord server to change this.")
        assertFalse(html.contains("~scanner.enabled"), "a disabled checkbox has no marker")
        val ok = render(listOf(dto("scanner.enabled", "bool", JsonPrimitive(false), level = 3)), level = 3)
        assertFalse(ok.contains("disabled"))
    }

    @Test fun `what was typed is shown again together with the error`() {
        val html = render(
            listOf(dto("raid.joins", "int_range", JsonPrimitive(5), allowed = range), dto("scanner.enabled", "bool", JsonPrimitive(true))),
            errors = mapOf("raid.joins" to "Too big"), submitted = mapOf("raid.joins" to "99", "~scanner.enabled" to "1"),
        )
        assertContains(html, "value=\"99\"")
        assertContains(html, "<p class=\"field-error\">Too big</p>")
        assertFalse(html.contains("checked"), "the box was switched off in the submitted form")
    }

    @Test fun `every setting of the bot's registry has a label and a group in the web wording`() {
        val keys = listOf(
            "config.log-channel", "config.log-level", "config.announcements-channel", "config.weekly-report", "config.log-everything",
            "perms.role-levels", "scanner.enabled", "scanner.actions-enabled", "scanner.threshold-log", "scanner.threshold-delete",
            "scanner.threshold-punish", "scanner.punish-action", "scanner.punish-timeout-secs", "scanner.hacked-action",
            "scanner.mod-role", "scanner.allow-invites", "scanner.channel-mode", "scanner.nsfw-links", "scanner.channel-rules",
            "scanner.exempt-roles", "scanner.allow-domains", "scanner.block-domains", "scanner.phrases", "welcome.channel",
            "welcome.message", "welcome.enabled", "welcome.autorole", "raid.joins", "raid.window-secs", "raid.auto-lock", "rolemenus",
        )
        for (k in keys) {
            val slug = k.replace('.', '-')
            assertTrue(tr.has("web-dash-setting-$slug"), "label for $k")
            assertTrue(tr.has("web-dash-group-${k.substringBefore('.').replace('.', '-')}"), "group of $k")
        }
        for (n in 1..4) assertTrue(tr.has("web-dash-level-$n"))
    }

    private val settings = listOf(
        dto("scanner.enabled", "bool", JsonPrimitive(false)),
        dto("raid.joins", "int_range", JsonPrimitive(5), allowed = range),
        dto("scanner.punish-action", "enum", JsonPrimitive("timeout"), allowed = choices),
        dto("config.log-channel", "channel", JsonPrimitive("123")),
        dto("scanner.mod-role", "role", JsonNull),
        dto("welcome.message", "text", JsonNull),
        dto("config.log-level", "int_range", JsonPrimitive(2), level = 4, allowed = range),
        dto("perms.role-levels", "role_level_map", buildJsonObject { }),
    )

    @Test fun `only values that differ become changes`() {
        val same = changesFor(settings, 4, mapOf("raid.joins" to "5", "~scanner.enabled" to "1", "scanner.punish-action" to "timeout", "config.log-channel" to "123", "scanner.mod-role" to "", "welcome.message" to ""))
        assertTrue(same.changes.isEmpty() && same.problems.isEmpty(), same.changes.toString())
        val d = changesFor(settings, 4, mapOf("raid.joins" to "6", "~scanner.enabled" to "1", "scanner.enabled" to "1", "scanner.punish-action" to "delete", "config.log-channel" to "", "scanner.mod-role" to "55", "welcome.message" to "Hi"))
        assertEquals(
            mapOf(
                "raid.joins" to JsonPrimitive(6L), "scanner.enabled" to JsonPrimitive(true), "scanner.punish-action" to JsonPrimitive("delete"),
                "config.log-channel" to JsonNull, "scanner.mod-role" to JsonPrimitive("55"), "welcome.message" to JsonPrimitive("Hi"),
            ),
            d.changes.associate { it.key to it.value },
        )
    }

    @Test fun `a missing field and a missing checkbox marker change nothing`() {
        assertTrue(changesFor(settings, 4, emptyMap()).changes.isEmpty())
        assertTrue(changesFor(settings, 4, mapOf("scanner.enabled" to "1")).changes.isEmpty())
        // the box was on the form and is not sent: switched off
        val on = settings.map { if (it.key == "scanner.enabled") dto("scanner.enabled", "bool", JsonPrimitive(true)) else it }
        assertEquals(JsonPrimitive(false), changesFor(on, 4, mapOf("~scanner.enabled" to "1")).changes.single().value)
    }

    @Test fun `a setting above the user's level, a table and read-only text are never sent`() {
        val d = changesFor(settings, 3, mapOf("config.log-level" to "9", "perms.role-levels" to "x"))
        assertTrue(d.changes.isEmpty() && d.problems.isEmpty())
        assertEquals(setOf("config.log-level"), changesFor(settings, 4, mapOf("config.log-level" to "3")).changes.map { it.key }.toSet())
    }

    @Test fun `bad numbers, choices and IDs are problems and not changes`() {
        val d = changesFor(settings, 4, mapOf("raid.joins" to "11", "scanner.punish-action" to "ban", "config.log-channel" to "12a", "config.log-level" to "abc"))
        assertEquals(mapOf("raid.joins" to "number", "scanner.punish-action" to "choice", "config.log-channel" to "id", "config.log-level" to "number"), d.problems)
        assertTrue(d.changes.isEmpty())
    }

    @Test fun `the form accepts exactly its own fields`() {
        val fields = formFields(settings)
        assertTrue("~scanner.enabled" in fields && "raid.joins" in fields)
        assertFalse("perms.role-levels" in fields)
        assertEquals(4000, fields["welcome.message"])
    }
}
