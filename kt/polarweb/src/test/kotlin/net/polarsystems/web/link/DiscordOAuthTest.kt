package net.polarsystems.web.link

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.account.location
import net.polarsystems.web.account.signIn
import net.polarsystems.web.account.stepUp
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.auth.b64url
import net.polarsystems.web.auth.sha256
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.SecretCanary
import net.polarsystems.web.support.accountApp
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscordOAuthTest {
    private fun query(url: String): Map<String, String> = URI(url).rawQuery.split('&').associate {
        URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    private suspend fun AccountEnv.person(email: String): Pair<ByteArray, Browser> {
        val id = createAccount(email)
        return id to browser().also { it.signIn(email) }
    }

    /** Starts a link on [b]; the authorize URL it is sent to. */
    private suspend fun start(b: Browser): String {
        val r = b.get("/link/discord")
        assertEquals(HttpStatusCode.Found, r.status)
        return r.location()!!
    }

    @Test fun `the authorize URL asks for identify only, with PKCE S256 and a consent prompt`() = FakeDiscord().use { fake ->
        accountApp(discord = fake.oauth()) {
            val (_, b) = person("a@example.test")
            val url = start(b)
            assertTrue(url.startsWith("https://discord.com/oauth2/authorize?"), url)
            val q = query(url)
            assertEquals("identify", q["scope"])
            assertEquals("S256", q["code_challenge_method"])
            assertEquals("consent", q["prompt"])
            assertEquals("code", q["response_type"])
            assertEquals("client-1", q["client_id"])
            assertEquals("https://account.example/link/discord/callback", q["redirect_uri"])
            assertEquals(43, q["code_challenge"]!!.length)
            assertEquals(43, q["state"]!!.length)
            assertFalse(url.contains("email") || url.contains("guilds"), url)
        }
    }

    @Test fun `the happy path stores the Discord ID and sends the verifier that matches the challenge`() = FakeDiscord("4242").use { fake ->
        accountApp(discord = fake.oauth()) {
            val (id, b) = person("a@example.test")
            val q = query(start(b))
            val r = b.get("/link/discord/callback?code=the-code&state=${q["state"]}")
            assertEquals(HttpStatusCode.SeeOther, r.status)
            assertEquals("/link", r.location())
            assertEquals(4242L, deps.discordLinks.find(id))
            val form = fake.tokenForms.single()
            assertEquals("the-code", form["code"])
            assertEquals(CLIENT_SECRET, form["client_secret"])
            assertEquals("authorization_code", form["grant_type"])
            assertEquals("https://account.example/link/discord/callback", form["redirect_uri"])
            assertEquals(q["code_challenge"], b64url.encodeToString(sha256(form["code_verifier"]!!)))
            assertTrue(deps.audit.forAccount(id, 10).any { it.action == AuditAction.DISCORD_LINK.name && it.result == "OK" })
            assertContains(b.get("/link").bodyAsText(), "Your Discord account is linked")
        }
    }

    @Test fun `a state from another sign-in is refused and nothing is linked`() = FakeDiscord().use { fake ->
        accountApp(discord = fake.oauth()) {
            val (idA, a) = person("a@example.test")
            val (idB, b) = person("b@example.test")
            val state = query(start(a))["state"]
            val r = b.get("/link/discord/callback?code=the-code&state=$state")
            assertEquals(HttpStatusCode.BadRequest, r.status)
            assertNull(deps.discordLinks.find(idB))
            assertNull(deps.discordLinks.find(idA))
            assertTrue(fake.tokenForms.isEmpty(), "Discord must not be asked")
            // the state was used up by the attempt
            assertEquals(HttpStatusCode.BadRequest, a.get("/link/discord/callback?code=the-code&state=$state").status)
        }
    }

    @Test fun `a replayed state is refused`() = FakeDiscord().use { fake ->
        accountApp(discord = fake.oauth()) {
            val (id, b) = person("a@example.test")
            val state = query(start(b))["state"]
            assertEquals(HttpStatusCode.SeeOther, b.get("/link/discord/callback?code=c1&state=$state").status)
            assertTrue(b.get("/link/discord/unlink").status == HttpStatusCode.Found) // needs a step-up first
            deps.discordLinks.unlink(id)
            assertEquals(HttpStatusCode.BadRequest, b.get("/link/discord/callback?code=c2&state=$state").status)
            assertNull(deps.discordLinks.find(id))
            assertEquals(1, fake.tokenForms.size)
        }
    }

    @Test fun `an expired state, an unknown state and a missing code are refused`() = FakeDiscord().use { fake ->
        accountApp(discord = fake.oauth()) {
            val (_, b) = person("a@example.test")
            val state = query(start(b))["state"]
            now += OAUTH_STATE_TTL_MS + 1
            assertEquals(HttpStatusCode.BadRequest, b.get("/link/discord/callback?code=c&state=$state").status)
            assertEquals(HttpStatusCode.BadRequest, b.get("/link/discord/callback?code=c&state=nope").status)
            val fresh = query(start(b))["state"]
            assertEquals(HttpStatusCode.BadRequest, b.get("/link/discord/callback?state=$fresh").status)
            assertEquals(HttpStatusCode.BadRequest, b.get("/link/discord/callback?error=access_denied&state=$fresh").status)
            assertTrue(fake.tokenForms.isEmpty())
        }
    }

    @Test fun `a Discord ID linked to another account is refused with the generic page`() = FakeDiscord("4242").use { fake ->
        accountApp(discord = fake.oauth()) {
            val (idA, a) = person("a@example.test")
            val (idB, b) = person("b@example.test")
            assertEquals(HttpStatusCode.SeeOther, a.get("/link/discord/callback?code=c&state=${query(start(a))["state"]}").status)
            val r = b.get("/link/discord/callback?code=c&state=${query(start(b))["state"]}")
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertContains(r.bodyAsText(), "That Discord account is linked to another PolarSystems account.")
            assertNull(deps.discordLinks.find(idB))
            assertEquals(4242L, deps.discordLinks.find(idA))
        }
    }

    @Test fun `Discord refusing the code links nothing`() = FakeDiscord().use { fake ->
        fake.refuse = true
        accountApp(discord = fake.oauth()) {
            val (id, b) = person("a@example.test")
            val r = b.get("/link/discord/callback?code=c&state=${query(start(b))["state"]}")
            assertEquals(HttpStatusCode.BadGateway, r.status)
            assertNull(deps.discordLinks.find(id))
        }
    }

    @Test fun `no token, state or verifier is stored or logged`() = FakeDiscord().use { fake ->
        var verifier = ""
        var state = ""
        var dbText = ""
        val logs = SecretCanary.capture {
            accountApp(discord = fake.oauth()) {
                val (_, b) = person("a@example.test")
                state = query(start(b))["state"]!!
                b.get("/link/discord/callback?code=the-code&state=$state")
                verifier = fake.tokenForms.single()["code_verifier"]!!
                dbText = Files.list(dbDir).use { files -> files.toList().joinToString("\n") { String(Files.readAllBytes(it), Charsets.ISO_8859_1) } }
            }
        }
        for (secret in listOf(CANARY_TOKEN, CLIENT_SECRET, verifier, state, "the-code")) {
            assertFalse(logs.contains(secret), "a secret value reached the log")
            assertFalse(dbText.contains(secret), "a secret value reached the database")
        }
    }

    @Test fun `unlinking needs a step-up, removes the link and is audited`() = FakeDiscord().use { fake ->
        accountApp(discord = fake.oauth()) {
            val (id, b) = person("a@example.test")
            b.get("/link/discord/callback?code=c&state=${query(start(b))["state"]}")
            val denied = b.post("/link/discord/unlink", from = "/step-up")
            assertTrue(denied.location()!!.startsWith("/step-up"), denied.location())
            assertEquals(4242L, deps.discordLinks.find(id))
            b.stepUp("/link/discord/unlink", "password", GOOD_PASSWORD)
            assertEquals("/link", b.post("/link/discord/unlink", from = "/link/discord/unlink").location())
            assertNull(deps.discordLinks.find(id))
            assertTrue(deps.audit.forAccount(id, 10).any { it.action == AuditAction.DISCORD_UNLINK.name })
        }
    }

    @Test fun `the link routes need a session and do not exist without a discord table`() {
        accountApp {
            val (_, b) = person("a@example.test")
            assertEquals(HttpStatusCode.NotFound, b.get("/link/discord").status)
            assertEquals(HttpStatusCode.NotFound, b.get("/link").status)
            assertEquals(HttpStatusCode.NotFound, b.get("/link/discord/callback?code=c&state=s").status)
        }
        FakeDiscord().use { fake ->
            accountApp(discord = fake.oauth()) {
                assertEquals("/signin", browser().get("/link/discord").location())
                assertNotNull(browser().get("/link/discord/callback?code=c&state=s").location())
            }
        }
    }
}
