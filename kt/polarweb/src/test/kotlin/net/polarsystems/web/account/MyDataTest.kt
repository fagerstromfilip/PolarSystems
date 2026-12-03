package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.web.auth.CodePurpose
import net.polarsystems.web.dash.FakeBot
import net.polarsystems.web.manager.FakeManager
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.SecretCanary
import net.polarsystems.web.support.accountApp
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MyDataTest {
    private suspend fun AccountEnv.person(email: String = "ann@example.org", discord: Long? = null): Pair<ByteArray, Browser> {
        val id = createAccount(email)
        discord?.let { deps.discordLinks.link(id, it, now) }
        val b = browser()
        b.signIn(email)
        b.stepUp("/data/export", "password", GOOD_PASSWORD)
        return id to b
    }

    private suspend fun Browser.export() = post("/data/export", from = "/data/export")

    @Test fun `the data page links to the export and the deletion`() = accountApp {
        val (_, b) = person()
        val page = b.get("/data").bodyAsText()
        assertContains(page, "/data/export")
        assertContains(page, "/data/delete")
        assertContains(page, "7 days")
    }

    @Test fun `the export needs a fresh step-up`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val r = b.get("/data/export")
        assertEquals(HttpStatusCode.Found, r.status)
        assertTrue(r.location()!!.startsWith("/step-up?next="), r.location())
    }

    @Test fun `the export is a JSON attachment with the account and holds no secret`() = accountApp {
        val (id, b) = person()
        // Everything a factor or a code could leak: a sealed TOTP secret, recovery hashes, a passkey, mailed codes.
        val sealed = deps.secretBox.seal(SecretCanary.TOTP_SECRET.toByteArray(), id)
        deps.factors.putPending(id, sealed, now)
        val recoveryHash = ByteArray(32) { (it + 40).toByte() }
        deps.factors.confirmPending(id, sealed, 1, now, listOf(recoveryHash))
        val credential = ByteArray(32) { (it + 70).toByte() }
        val publicKey = ByteArray(77) { (it + 90).toByte() }
        deps.factors.addPasskey(ByteArray(16) { 5 }, id, credential, publicKey, 0, ByteArray(16), "Work laptop", now)
        val issued = deps.emailCodes.issue(id, CodePurpose.RESET)
        val hash = deps.accounts.findById(id)!!.passwordHash!!
        strongStepUp(b) // the account has a second factor now: the password step-up from before no longer counts

        val r = b.export()
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("attachment; filename=\"polarsystems-data.json\"", r.headers[HttpHeaders.ContentDisposition])
        val text = r.bodyAsText()
        val json = Json.parseToJsonElement(text).jsonObject

        assertEquals("ann@example.org", json["account"]!!.jsonObject["email"]!!.jsonPrimitive.content)
        assertEquals("Work laptop", json["passkeys"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue(json["totp"]!!.jsonObject["on"]!!.jsonPrimitive.boolean)
        assertEquals(1, json["recovery_codes_left"]!!.jsonPrimitive.content.toInt())
        assertTrue(json["signins"]!!.jsonArray.isNotEmpty())
        assertTrue(json["audit"]!!.jsonArray.any { it.jsonObject["action"]!!.jsonPrimitive.content == "SIGNIN" })

        val forbidden = SecretCanary.values + listOf(
            GOOD_PASSWORD, hash, "argon2", issued.code8, issued.linkToken,
        ) + listOf(sealed, recoveryHash, credential, publicKey).flatMap { raw ->
            listOf(raw.joinToString("") { "%02x".format(it) }, Base64.getEncoder().encodeToString(raw), Base64.getUrlEncoder().withoutPadding().encodeToString(raw))
        } + b.cookies.values
        for (secret in forbidden) assertFalse(text.contains(secret), "the export contains a secret")
        for (key in listOf("secret", "hash", "public_key", "credential", "password", "token")) {
            assertFalse(Regex("\"[a-z_]*$key[a-z_]*\"").containsMatchIn(text), "a key named like $key")
        }
        assertTrue(deps.audit.forAccount(id, 10).any { it.action == "EXPORT" })
    }

    @Test fun `without bot and manager both sections say unavailable`() = accountApp {
        val (_, b) = person(discord = 77)
        val json = Json.parseToJsonElement(b.export().bodyAsText()).jsonObject
        assertEquals(JsonPrimitive(77), json["discord_id"])
        for (section in listOf("bot", "manager")) assertTrue(json[section]!!.jsonObject["unavailable"]!!.jsonPrimitive.boolean, section)
    }

    @Test fun `bot and manager data is included when they answer`() = FakeManager().use { fake ->
        fake.link(77, LinkPlatform.MINECRAFT, "069a79f4-44e9-4726-a5be-fca90e38aaf5")
        val bot = FakeBot().apply { myData = JsonObject(mapOf("moderation" to JsonArray(listOf(JsonPrimitive("warned"))))) }
        accountApp(botApi = bot, manager = fake) {
            val (_, b) = person(discord = 77)
            val json = Json.parseToJsonElement(b.export().bodyAsText()).jsonObject
            assertEquals(JsonPrimitive("warned"), json["bot"]!!.jsonObject["moderation"]!!.jsonArray.single())
            val link = json["manager"]!!.jsonObject["links"]!!.jsonArray.single().jsonObject
            assertEquals("069a79f4-44e9-4726-a5be-fca90e38aaf5", link["account"]!!.jsonPrimitive.content)
            assertEquals(listOf(77L), fake.myDataFor.toList())
        }
    }

    @Test fun `a hanging bot and a failing manager never fail the export`() = FakeManager().use { fake ->
        fake.silent = true
        val bot = FakeBot().apply { hang = true }
        accountApp(botApi = bot, manager = fake) {
            val (_, b) = person(discord = 77)
            val started = System.nanoTime()
            val r = b.export()
            assertEquals(HttpStatusCode.OK, r.status)
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "each section has its own 2 s budget, in parallel")
            val json = Json.parseToJsonElement(r.bodyAsText()).jsonObject
            for (section in listOf("bot", "manager")) assertTrue(json[section]!!.jsonObject["unavailable"]!!.jsonPrimitive.boolean, section)
            assertTrue(json["account"]!!.jsonObject.isNotEmpty())
        }
    }
}
