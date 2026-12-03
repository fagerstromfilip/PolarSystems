package net.polarsystems.web.link

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.web.account.location
import net.polarsystems.web.account.signIn
import net.polarsystems.web.account.stepUp
import net.polarsystems.web.manager.FakeManager
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GameLinkPagesTest {
    private val steam = "76561198000000001"
    private val uuid = "069a79f4-44e9-4726-a5be-fca90e38aaf5"

    private suspend fun AccountEnv.person(email: String, discordId: Long? = 77L): Pair<ByteArray, Browser> {
        val id = createAccount(email)
        discordId?.let { deps.discordLinks.link(id, it, now) }
        return id to browser().also { it.signIn(email) }
    }

    private fun AccountEnv.audits(id: ByteArray) = deps.audit.forAccount(id, 20).filter { it.action.startsWith("GAME_") }

    @Test fun `without a manager table the routes do not exist`() {
        accountApp {
            val (_, b) = person("a@example.test")
            assertEquals(HttpStatusCode.NotFound, b.get("/link/games").status)
        }
    }

    @Test fun `someone who is not signed in goes to sign in`() = FakeManager().use { fake ->
        accountApp(manager = fake) {
            assertEquals("/signin", browser().get("/link/games").location())
        }
    }

    @Test fun `without a linked Discord account the page asks to link one and asks the manager nothing`() = FakeManager().use { fake ->
        accountApp(manager = fake) {
            val (_, b) = person("a@example.test", discordId = null)
            val page = b.get("/link/games").bodyAsText()
            assertContains(page, "Link your Discord account first")
            assertTrue(fake.myDataFor.isEmpty())
            val r = b.post("/link/games", "code" to "1234567890", from = "/step-up")
            assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
            assertTrue(fake.confirms.isEmpty())
        }
    }

    @Test fun `the list comes from my_data for the linked Discord ID`() = FakeManager().use { fake ->
        fake.link(77, LinkPlatform.STORMWORKS, steam, at = 1_700_000_000)
        fake.link(78, LinkPlatform.MINECRAFT, uuid)
        accountApp(manager = fake) {
            val (_, b) = person("a@example.test")
            val page = b.get("/link/games").bodyAsText()
            assertContains(page, "Stormworks: $steam, linked on 2023-11-14")
            assertFalse(page.contains(uuid), "another person's account")
            assertEquals(listOf(77L), fake.myDataFor.toList())
        }
    }

    @Test fun `a code of the wrong length is a form error and nothing is sent to the manager`() = FakeManager().use { fake ->
        accountApp(manager = fake) {
            val (_, b) = person("a@example.test")
            for (bad in listOf("123456", "12345678901", "abcdefghij", "", "12 4567890")) {
                val r = b.post("/link/games", "code" to bad, from = "/link/games")
                assertEquals(HttpStatusCode.UnprocessableEntity, r.status, bad)
                assertContains(r.bodyAsText(), "Enter the 10 digits from the game.")
            }
            assertTrue(fake.confirms.isEmpty())
        }
    }

    @Test fun `a good code links, is audited, and a wrong one gives one generic text`() = FakeManager().use { fake ->
        fake.validCodes += "1234567890"
        accountApp(manager = fake) {
            val (id, b) = person("a@example.test")
            val wrong = b.post("/link/games", "code" to "0987654321", from = "/link/games")
            assertEquals(HttpStatusCode.UnprocessableEntity, wrong.status)
            assertContains(wrong.bodyAsText(), "That code did not work.")
            val ok = b.post("/link/games", "code" to " 1234567890 ", from = "/link/games")
            assertEquals(HttpStatusCode.SeeOther, ok.status)
            assertEquals("/link/games", ok.location())
            assertEquals(listOf(77L to "0987654321", 77L to "1234567890"), fake.confirms.toList())
            assertEquals(listOf("DENIED", "OK"), audits(id).reversed().map { it.result })
            assertTrue(audits(id).all { it.action == "GAME_LINK" })
        }
    }

    @Test fun `a manager that does not answer gives the 503 page`() = FakeManager().use { fake ->
        accountApp(manager = fake) {
            val (_, b) = person("a@example.test")
            b.get("/link/games")
            fake.silent = true
            val r = b.get("/link/games")
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertContains(r.bodyAsText(), "Can't reach the game-server manager right now. Nothing was changed.")
        }
    }

    @Test fun `unlinking needs a fresh step-up, removes the account of the linked Discord ID only, and is audited`() = FakeManager().use { fake ->
        fake.link(77, LinkPlatform.STORMWORKS, steam)
        fake.link(78, LinkPlatform.STORMWORKS, "76561198000000002")
        accountApp(manager = fake) {
            val (id, b) = person("a@example.test")
            val confirm = "/link/games/remove?platform=stormworks&account=$steam"
            val r = b.get(confirm)
            assertEquals(HttpStatusCode.Found, r.status)
            assertTrue(r.location()!!.startsWith("/step-up?next="), r.location())
            b.stepUp(confirm, "password", GOOD_PASSWORD)
            assertContains(b.get(confirm).bodyAsText(), steam)
            // a forged form cannot name someone else's account: the Discord ID comes from the server
            val forged = b.post("/link/games/remove", "platform" to "stormworks", "account" to "76561198000000002", from = confirm)
            assertEquals("/link/games", forged.location())
            assertEquals(listOf(77L to "76561198000000002"), fake.removals.map { it.first to it.third })
            assertEquals(1, fake.links[78]!!.size)
            val real = b.post("/link/games/remove", "platform" to "stormworks", "account" to steam, from = confirm)
            assertEquals("/link/games", real.location())
            assertTrue(fake.links[77].orEmpty().isEmpty())
            assertEquals(listOf("DENIED", "OK"), audits(id).reversed().map { it.result })
            assertTrue(audits(id).all { it.action == "GAME_UNLINK" })
            // junk is refused before it reaches the manager
            assertEquals(HttpStatusCode.NotFound, b.get("/link/games/remove?platform=stormworks&account=%3Cscript%3E").status)
            assertEquals(HttpStatusCode.BadRequest, b.post("/link/games/remove", "platform" to "stormworks", "account" to "x", from = confirm).status)
            assertEquals(2, fake.removals.size)
        }
    }

    @Test fun `a sanction in force refuses the unlink with its own text and an audit entry`() = FakeManager().use { fake ->
        fake.link(77, LinkPlatform.STORMWORKS, steam)
        fake.removeForbidden = true
        accountApp(manager = fake) {
            val (id, b) = person("a@example.test")
            val confirm = "/link/games/remove?platform=stormworks&account=$steam"
            b.stepUp(confirm, "password", GOOD_PASSWORD)
            val r = b.post("/link/games/remove", "platform" to "stormworks", "account" to steam, from = confirm)
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertContains(r.bodyAsText(), "A moderation action is active on one of your game accounts")
            assertEquals("DENIED", audits(id).single().result)
        }
    }

    @Test fun `without a step-up the post is redirected and removes nothing`() = FakeManager().use { fake ->
        fake.link(77, LinkPlatform.STORMWORKS, steam)
        accountApp(manager = fake) {
            val (_, b) = person("a@example.test")
            val token = b.csrf("/link/games")
            val r = b.postWith("/link/games/remove", token, listOf("platform" to "stormworks", "account" to steam))
            assertEquals(HttpStatusCode.Found, r.status)
            assertTrue(r.location()!!.startsWith("/step-up"))
            assertTrue(fake.removals.isEmpty())
        }
    }

    @Test fun `the Discord page links to the game accounts when the manager is configured`() = FakeManager().use { fake ->
        FakeDiscord().use { discord ->
            accountApp(manager = fake, discord = discord.oauth()) {
                val (_, b) = person("a@example.test")
                assertContains(b.get("/link").bodyAsText(), "/link/games")
            }
        }
    }
}
