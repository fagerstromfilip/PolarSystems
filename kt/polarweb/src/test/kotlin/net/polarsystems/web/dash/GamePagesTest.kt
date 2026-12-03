package net.polarsystems.web.dash

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.GameState
import net.polarsystems.web.account.location
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.db.Roles
import net.polarsystems.web.manager.FakeManager
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GamePagesTest {
    private fun FakeManager.standard() = apply {
        addGame("mc1", GameState.RUNNING)
        addGame("mc2")
        logs["mc1"] = listOf("[10:00] Server started", "<script>alert(1)</script>", "player joined")
        logs["mc2"] = listOf("idle")
    }

    private fun AccountEnv.grant(accountId: ByteArray, game: String?) = Roles(deps.db).grantGameAdmin(accountId, game, now, requireFactor = false)

    private fun AccountEnv.audits(accountId: ByteArray) = deps.audit.forAccount(accountId, 20).filter { it.action.startsWith("GAME_") }

    @Test fun `without a manager table the game pages do not exist`() {
        accountApp {
            val p = dashPerson("a@example.test", discordId = null)
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games").status)
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games/mc1").status)
        }
    }

    @Test fun `a person without a game admin grant gets a plain 404`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games").status)
            val known = p.dash.get("/games/mc1")
            val unknown = p.dash.get("/games/no-such-game")
            assertEquals(HttpStatusCode.NotFound, known.status)
            assertEquals(HttpStatusCode.NotFound, unknown.status)
            assertEquals(known.bodyAsText(), unknown.bodyAsText()) // nothing tells a real game from an invented one
            assertTrue(fake.controls.isEmpty())
        }
    }

    @Test fun `a grant without a registered second factor is still a 404`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", strong = false, discordId = null)
            grant(p.accountId, null)
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games").status)
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games/mc1").status)
            assertTrue(fake.connects.get() == 0 || fake.controls.isEmpty())
        }
    }

    @Test fun `someone who is not signed in on the dash is sent to the handoff`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val r = browser().on(DASH_HOST).get("/games/mc1")
            assertEquals(HttpStatusCode.Found, r.status)
            assertTrue(r.location()!!.startsWith("https://account.example/handoff?next="), r.location())
        }
    }

    @Test fun `a grant for one game shows that game and hides the others`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc1")
            val list = p.dash.get("/games").bodyAsText()
            assertContains(list, "/games/mc1")
            assertFalse(list.contains("mc2"), list)
            assertEquals(HttpStatusCode.OK, p.dash.get("/games/mc1").status)
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games/mc2").status)
        }
    }

    @Test fun `a grant for all games shows every game, and an unknown id is a 404`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, null)
            val list = p.dash.get("/games").bodyAsText()
            assertContains(list, "/games/mc1")
            assertContains(list, "/games/mc2")
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games/nope").status)
            assertEquals(HttpStatusCode.NotFound, p.dash.get("/games/Not%20Valid").status)
        }
    }

    @Test fun `the game page shows the state, the log in a pre block with script escaped, and a refresh button`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc1")
            val page = p.dash.get("/games/mc1").bodyAsText()
            assertContains(page, "State: running")
            assertContains(page, "Players: 2 of 20")
            assertContains(page, "<pre")
            assertContains(page, "[10:00] Server started")
            assertContains(page, "&lt;script&gt;alert(1)&lt;/script&gt;")
            assertFalse(page.contains("<script>"), page)
            assertContains(page, "Refresh")
            assertContains(page, "method=\"get\"")
            assertFalse(page.contains("disabled"), "buttons are live when control is on")
        }
    }

    @Test fun `a long log is cut to the last 200 lines`() = FakeManager().standard().use { fake ->
        fake.logs["mc1"] = (1..300).map { "line-$it" }
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc1")
            val page = p.dash.get("/games/mc1").bodyAsText()
            assertContains(page, "line-300")
            assertContains(page, "line-101")
            assertFalse(page.contains("line-100<"), "older lines are cut")
            assertFalse(page.contains("line-100\n"))
        }
    }

    @Test fun `start without a fresh strong step-up goes to the step-up page and starts nothing`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", stepped = false, discordId = null)
            grant(p.accountId, "mc2")
            val r = p.dash.post("/games/mc2/start", from = "/games/mc2")
            val to = r.interstitialUrl()
            assertTrue(to.startsWith("https://account.example/step-up?kind=admin&next="), to)
            assertTrue(fake.controls.isEmpty())
            assertTrue(audits(p.accountId).isEmpty())
        }
    }

    @Test fun `start, stop and restart ask the manager once each, are audited, and send the person back to the page`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc2")
            for (action in listOf("start", "stop", "restart")) {
                val r = p.dash.post("/games/mc2/$action", from = "/games/mc2")
                assertEquals(HttpStatusCode.SeeOther, r.status, action)
                assertEquals("/games/mc2?done=$action", r.location())
            }
            assertEquals(listOf("mc2" to ControlAction.START, "mc2" to ControlAction.STOP, "mc2" to ControlAction.RESTART), fake.controls.toList())
            val rows = audits(p.accountId).reversed()
            assertEquals(listOf("GAME_START", "GAME_STOP", "GAME_RESTART"), rows.map { it.action })
            assertTrue(rows.all { it.result == "OK" && it.target == "mc2" })
            assertContains(p.dash.get("/games/mc2?done=start").bodyAsText(), "Start requested")
        }
    }

    @Test fun `a game admin of another game cannot control this one`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc1")
            val token = p.dash.csrf("/games/mc1")
            assertEquals(HttpStatusCode.NotFound, p.dash.postWith("/games/mc2/stop", token, emptyList()).status)
            assertTrue(fake.controls.isEmpty())
        }
    }

    @Test fun `with can_control off the buttons are disabled with a note and the post is a 403`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake, canControl = false) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc2")
            val page = p.dash.get("/games/mc2").bodyAsText()
            assertContains(page, "Starting and stopping is turned off on the testing site.")
            assertEquals(3, Regex("""disabled="disabled"""").findAll(page).count(), page)
            val r = p.dash.post("/games/mc2/start", from = "/games/mc2")
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertTrue(fake.controls.isEmpty())
            assertEquals("DENIED", audits(p.accountId).single().result)
            // reading still works
            assertContains(page, "idle")
        }
    }

    @Test fun `a manager that does not answer gives the 503 page within 3_5 seconds, and a start that times out is audited`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake, controlTimeoutMs = 600) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc2")
            val token = p.dash.csrf("/games/mc2") // connected
            fake.silent = true
            val started = System.nanoTime()
            val r = p.dash.get("/games/mc2")
            val ms = (System.nanoTime() - started) / 1_000_000
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertContains(r.bodyAsText(), "Can't reach the game-server manager right now. Nothing was changed.")
            assertTrue(ms < 3_600, "took $ms ms")
            val post = p.dash.postWith("/games/mc2/start", token, emptyList())
            // control has its own, longer timeout; the page says the action may still complete
            assertEquals(HttpStatusCode.SeeOther, post.status)
            assertEquals("/games/mc2?done=timeout", post.location())
            val row = audits(p.accountId).single { it.action == "GAME_START" }
            assertEquals("FAILED", row.result)
            assertEquals("mc2:timeout", row.target)
            fake.silent = false
            assertContains(p.dash.get("/games/mc2?done=timeout").bodyAsText(), "The action may still complete")
        }
    }

    @Test fun `a refusal by systemd shows as a failed entry and an error notice`() = FakeManager().standard().use { fake ->
        accountApp(manager = fake) {
            val p = dashPerson("a@example.test", discordId = null)
            grant(p.accountId, "mc2")
            fake.failControl = true
            val r = p.dash.post("/games/mc2/start", from = "/games/mc2")
            assertEquals("/games/mc2?done=failed", r.location())
            assertEquals("FAILED", audits(p.accountId).single { it.action == AuditAction.GAME_START.name }.result)
            assertContains(p.dash.get("/games/mc2?done=failed").bodyAsText(), "did not do that")
        }
    }
}
