package net.polarsystems.web.dash

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.polarsystems.botapi.ApplyAnswer
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.botapi.LevelAnswer
import net.polarsystems.web.account.location
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerPagesTest {
    private val evil = "<img src=x onerror=alert(1)>"

    private fun FakeBot.standard() = apply {
        levels[1] = LevelAnswer(3, true)
        levels[2] = LevelAnswer(2, true)
        levels[4] = LevelAnswer(4, true)
        servers += listOf(GuildSummary(1, "Alpha $evil"), GuildSummary(2, "Beta"), GuildSummary(4, "Delta"))
        settings = listOf(
            dto("scanner.enabled", "bool", JsonPrimitive(false)),
            dto("raid.joins", "int_range", JsonPrimitive(5), allowed = buildJsonObject { put("min", 3); put("max", 50) }),
            dto("welcome.message", "text", JsonPrimitive("Hello $evil")),
            dto("config.log-channel", "channel", JsonPrimitive("123")),
            dto("perms.role-levels", "role_level_map", buildJsonObject { put("9", "admin") }, level = 4),
        )
    }

    @Test fun `the list shows only servers where the bot says admin or more, with names escaped`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val page = p.dash.get("/").bodyAsText()
            assertContains(page, "/servers/1")
            assertContains(page, "/servers/4")
            assertFalse(page.contains("/servers/2"), page)
            assertFalse(page.contains(evil), "server name must be escaped")
            assertContains(page, "&lt;img src=x")
        }
    }

    @Test fun `the list is cached for a minute per account`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            p.dash.get("/")
            p.dash.get("/")
            assertEquals(1, bot.guildCalls.get())
            now += 61_000
            p.dash.get("/")
            assertEquals(2, bot.guildCalls.get())
        }
    }

    @Test fun `without a linked Discord account the list asks to link one`() {
        accountApp(botApi = FakeBot().standard()) {
            val p = dashPerson("a@example.test", discordId = null)
            val page = p.dash.get("/").bodyAsText()
            assertContains(page, "Link your Discord account")
            assertContains(page, "https://account.example/link")
        }
    }

    @Test fun `a password only account is told that admin pages need a passkey or authenticator app`() {
        accountApp(botApi = FakeBot().standard()) {
            val p = dashPerson("a@example.test", strong = false)
            assertContains(p.dash.get("/").bodyAsText(), "Admin pages need a passkey or authenticator app")
            val r = p.dash.get("/servers/1")
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertContains(r.bodyAsText(), "Admin pages need a passkey or authenticator app")
        }
    }

    @Test fun `without a session the dash goes to the account handoff`() {
        accountApp(botApi = FakeBot().standard()) {
            val r = browser().on(DASH_HOST).get("/servers/1")
            assertEquals("https://account.example/handoff?next=%2Fservers%2F1", r.location())
        }
    }

    @Test fun `a moderator gets 403 and a stranger 404, the same 404 as for an unknown server`() {
        accountApp(botApi = FakeBot().standard()) {
            val p = dashPerson("a@example.test")
            assertEquals(HttpStatusCode.Forbidden, p.dash.get("/servers/2").status)
            val unknown = p.dash.get("/servers/999")
            assertEquals(HttpStatusCode.NotFound, unknown.status)
            assertEquals(unknown.bodyAsText(), p.dash.get("/servers/998").bodyAsText())
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/servers/notanumber").status)
            assertEquals(HttpStatusCode.Forbidden, p.dash.post("/servers/2", "~scanner.enabled" to "1", from = "/servers/1").status)
        }
    }

    @Test fun `the server page shows the settings and escapes what came from Discord`() {
        accountApp(botApi = FakeBot().standard()) {
            val p = dashPerson("a@example.test")
            val page = p.dash.get("/servers/1").bodyAsText()
            assertContains(page, "<h1>Alpha &lt;img src=x")
            assertContains(page, "Hello &lt;img src=x")
            assertFalse(page.contains(evil))
        }
    }

    @Test fun `a post without a fresh strong step-up goes to the step-up page and changes nothing`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test", stepped = false)
            val r = p.dash.post("/servers/1", "~scanner.enabled" to "1", "scanner.enabled" to "1", from = "/servers/1")
            val to = r.interstitialUrl()
            assertTrue(to.startsWith("https://account.example/step-up?kind=admin&next="), to)
            assertTrue(bot.applied.isEmpty())
            // a step-up older than ten minutes counts as none
            val q = dashPerson("b@example.test", discordId = 78L)
            val token = q.dash.csrf("/servers/1")
            now += 11 * 60_000
            assertTrue(q.dash.postWith("/servers/1", token, listOf("~scanner.enabled" to "1", "scanner.enabled" to "1")).interstitialUrl().contains("/step-up"))
            assertTrue(bot.applied.isEmpty())
        }
    }

    @Test fun `the step-up comes back to the same server through the account host`() {
        accountApp(botApi = FakeBot().standard()) {
            val p = dashPerson("a@example.test")
            assertEquals("/handoff?next=%2Fservers%2F1", p.account.get("/link/return?to=%2Fservers%2F1").location())
            assertEquals("/handoff?next=%2F", p.account.get("/link/return?to=https%3A%2F%2Fevil.example").location())
            assertEquals("/handoff?next=%2F", p.account.get("/link/return?to=%2Fsecurity").location())
        }
    }

    @Test fun `only the changed fields are sent, the audit entry names the keys and not the values`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val r = p.dash.post(
                "/servers/1",
                "~scanner.enabled" to "1", "scanner.enabled" to "1", // switched on
                "raid.joins" to "5", // unchanged
                "welcome.message" to "Hello $evil", // unchanged
                "config.log-channel" to "123", // unchanged
                from = "/servers/1",
            )
            assertEquals(HttpStatusCode.OK, r.status)
            val (guild, actor, changes) = bot.applied.single()
            assertEquals(1L, guild)
            assertEquals(77L, actor)
            assertEquals(listOf("scanner.enabled"), changes.map { it.key })
            assertEquals(JsonPrimitive(true), changes.single().value)
            val row = deps.audit.forAccount(p.accountId, 10).first { it.action == AuditAction.SETTINGS_CHANGE.name }
            assertEquals("guild:1:scanner.enabled", row.target)
            assertEquals("OK", row.result)
        }
    }

    @Test fun `changes in several fields, a cleared channel and a level the user does not have`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            p.dash.post(
                "/servers/1", "raid.joins" to "9", "config.log-channel" to "", "welcome.message" to "Hi\r\nthere",
                "perms.role-levels" to "x", from = "/servers/1",
            )
            // role-levels is not an editable field of the form: a forged value is a bad request, nothing is applied
            assertTrue(bot.applied.isEmpty())
            p.dash.post("/servers/1", "raid.joins" to "9", "config.log-channel" to "", "welcome.message" to "Hi\r\nthere", from = "/servers/1")
            val changes = bot.applied.single().third.associate { it.key to it.value }
            assertEquals(JsonPrimitive(9L), changes["raid.joins"])
            assertEquals(net.polarsystems.botapi.Change("x", kotlinx.serialization.json.JsonNull).value, changes["config.log-channel"])
            assertEquals(JsonPrimitive("Hi\nthere"), changes["welcome.message"])
        }
    }

    @Test fun `a value that is not a number never reaches the bot and the error shows next to its field`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val r = p.dash.post("/servers/1", "raid.joins" to "99", from = "/servers/1")
            assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
            assertTrue(bot.applied.isEmpty())
            val page = r.bodyAsText()
            assertTrue(Regex("""f-raid-joins.*?field-error">Enter a whole number""").containsMatchIn(page), page)
            assertContains(page, "value=\"99\"") // what was typed stays
        }
    }

    @Test fun `a field the bot rejects shows its error next to it`() {
        val bot = FakeBot().standard()
        bot.answer = { ApplyAnswer(false, mapOf("config.log-channel" to "err-log-channel-no-access")) }
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val r = p.dash.post("/servers/1", "config.log-channel" to "555", from = "/servers/1")
            assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
            val page = r.bodyAsText()
            assertTrue(Regex("""f-config-log-channel.*?field-error">I can't post in that channel""").containsMatchIn(page), page)
            assertContains(page, "Nothing was saved")
            assertEquals("FAILED", deps.audit.forAccount(p.accountId, 10).first { it.action == "SETTINGS_CHANGE" }.result)
        }
    }

    @Test fun `saved says the change is posted when the server has a log channel`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val page = p.dash.post("/servers/1", "~scanner.enabled" to "1", "scanner.enabled" to "1", from = "/servers/1").bodyAsText()
            assertContains(page, "Saved. The change is posted in your log channel.")
            bot.answer = { c -> ApplyAnswer(true, diffs = listOf(net.polarsystems.botapi.Diff(c.first().key, "a", "b"))) } // the bot posted nothing
            val plain = p.dash.post("/servers/1", "raid.joins" to "9", from = "/servers/1").bodyAsText()
            assertContains(plain, "Saved.")
            assertFalse(plain.contains("log channel"), plain)
        }
    }

    @Test fun `a form made before a concurrent change cannot revert it`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            // the form was shown with raid.joins 5; meanwhile somebody set it to 8 elsewhere
            bot.settings = bot.settings.map { if (it.key == "raid.joins") dto("raid.joins", "int_range", JsonPrimitive(8), allowed = it.allowed) else it }
            p.dash.post("/servers/1", "o.raid.joins" to "5", "raid.joins" to "5", "o.scanner.enabled" to "0", "~scanner.enabled" to "1", "scanner.enabled" to "1", from = "/servers/1")
            assertEquals(listOf("scanner.enabled"), bot.applied.single().third.map { it.key })
        }
    }

    @Test fun `the whole request shares one budget, and an apply the bot never answers is audited as failed`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val token = p.dash.csrf("/servers/1")
            bot.delayMs = 1_500 // level, settings and guilds each take 1.5 s: over the budget together
            val started = System.nanoTime()
            val slow = p.dash.get("/servers/1")
            assertEquals(HttpStatusCode.ServiceUnavailable, slow.status)
            assertTrue((System.nanoTime() - started) / 1_000_000 < 3_500)
            bot.delayMs = 0
            bot.hangApply = true
            val r = p.dash.postWith("/servers/1", token, listOf("~scanner.enabled" to "1", "scanner.enabled" to "1"))
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            val row = deps.audit.forAccount(p.accountId, 10).first { it.action == "SETTINGS_CHANGE" }
            assertEquals("FAILED", row.result)
            assertEquals("guild:1:scanner.enabled", row.target)
        }
    }

    @Test fun `channels and roles are selects from the bot's list, or IDs when the list is missing`() {
        val bot = FakeBot().standard()
        bot.settings = listOf(dto("config.log-channel", "channel", JsonPrimitive("10")), dto("scanner.mod-role", "role", kotlinx.serialization.json.JsonNull), dto("welcome.channel", "channel", kotlinx.serialization.json.JsonNull))
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val page = p.dash.get("/servers/1").bodyAsText()
            assertContains(page, """<option value="10" selected="selected">#general</option>""")
            assertContains(page, """<option value="20">Mods</option>""")
            assertTrue(Regex("""name="scanner.mod-role"><option value="" selected="selected">None""").containsMatchIn(page), page)
            assertFalse(Regex("""name="welcome.channel"><option value="" """).containsMatchIn(page), "welcome.channel cannot be empty")
            bot.directory = null
            val plain = p.dash.get("/servers/1").bodyAsText()
            assertContains(plain, """inputmode="numeric"""")
        }
    }

    @Test fun `nothing changed means nothing is sent`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val page = p.dash.post("/servers/1", "raid.joins" to "5", "~scanner.enabled" to "1", from = "/servers/1").bodyAsText()
            assertContains(page, "Nothing to save")
            assertTrue(bot.applied.isEmpty())
        }
    }

    @Test fun `a bot that does not answer gives the 503 page within 3_5 seconds, on a list, a page and a post`() {
        val bot = FakeBot().standard()
        accountApp(botApi = bot) {
            val p = dashPerson("a@example.test")
            val token = p.dash.csrf("/servers/1")
            bot.hang = true
            for ((label, call) in listOf<Pair<String, suspend () -> io.ktor.client.statement.HttpResponse>>(
                "list" to { p.dash.get("/") },
                "post" to { p.dash.postWith("/servers/1", token, listOf("~scanner.enabled" to "1")) },
            )) {
                val started = System.nanoTime()
                val r = call()
                val ms = (System.nanoTime() - started) / 1_000_000
                assertEquals(HttpStatusCode.ServiceUnavailable, r.status, label)
                assertTrue(ms < 3_500, "$label took $ms ms")
                assertContains(r.bodyAsText(), "Can't reach PolarBot right now. Nothing was changed. Try again in a minute.")
            }
        }
    }

    @Test fun `the dash routes do not exist without a bot table`() {
        accountApp {
            val p = dashPerson("a@example.test")
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/servers/1").status)
        }
    }
}
