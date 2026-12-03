package net.polarsystems.web.dash

import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import net.polarsystems.botapi.ApplyAnswer
import net.polarsystems.botapi.Change
import net.polarsystems.botapi.Diff
import net.polarsystems.botapi.DirectoryAnswer
import net.polarsystems.botapi.NamedId
import net.polarsystems.botapi.BotUnavailable
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.botapi.LevelAnswer
import net.polarsystems.botapi.SettingDto
import net.polarsystems.web.account.STEP
import net.polarsystems.web.account.codeFor
import net.polarsystems.web.account.enableTotp
import net.polarsystems.web.account.location
import net.polarsystems.web.account.signIn
import net.polarsystems.web.account.stepUp
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

const val DASH_HOST = "dash.example"

fun dto(key: String, type: String, value: JsonElement, level: Int = 3, allowed: JsonElement = JsonNull) =
    SettingDto(key, key.substringBefore('.'), type, value, allowed, level, "dash-setting-$key", "dash-setting-$key-help")

/** A PolarBot for tests: levels by server, a fixed settings list, and a record of every change it was asked to apply. */
class FakeBot : BotGateway {
    val levels = HashMap<Long, LevelAnswer>()
    val servers = ArrayList<GuildSummary>()
    var settings: List<SettingDto> = emptyList()
    var answer: (List<Change>) -> ApplyAnswer = { c -> ApplyAnswer(true, diffs = c.map { Diff(it.key, "old", "new") }, logPosted = true) }
    var hang = false
    var hangApply = false
    /** Every call takes this long before it answers. */
    var delayMs = 0L
    /** Null: the directory call fails. */
    var directory: DirectoryAnswer? = DirectoryAnswer(listOf(NamedId(10, "general")), listOf(NamedId(20, "Mods")))
    val applied = CopyOnWriteArrayList<Triple<Long, Long, List<Change>>>()
    val guildCalls = AtomicInteger()
    /** What `myData` answers; null: the call fails. */
    var myData: kotlinx.serialization.json.JsonObject? = kotlinx.serialization.json.JsonObject(emptyMap())

    override suspend fun level(guild: Long, user: Long): LevelAnswer {
        if (hang) awaitCancellation()
        kotlinx.coroutines.delay(delayMs)
        return levels[guild] ?: LevelAnswer(null, false)
    }

    override suspend fun guilds(user: Long): List<GuildSummary> {
        if (hang) awaitCancellation()
        kotlinx.coroutines.delay(delayMs)
        guildCalls.incrementAndGet()
        return servers
    }

    override suspend fun settings(guild: Long, actor: Long): List<SettingDto> {
        if (hang) awaitCancellation()
        kotlinx.coroutines.delay(delayMs)
        return settings
    }

    override suspend fun applySettings(guild: Long, actor: Long, changes: List<Change>): ApplyAnswer {
        if (hang || hangApply) awaitCancellation()
        applied += Triple(guild, actor, changes)
        return answer(changes)
    }

    override suspend fun directory(guild: Long, actor: Long): DirectoryAnswer = directory ?: throw BotUnavailable("no directory")

    override suspend fun myData(user: Long): kotlinx.serialization.json.JsonObject {
        if (hang) awaitCancellation()
        return myData ?: throw BotUnavailable("no data")
    }
}

class DashUserFixture(val account: Browser, val dash: Browser, val accountId: ByteArray)

/**
 * A person with a dash session. [strong]: the account has an authenticator app and has just stepped up with it (a fresh,
 * strong step-up); otherwise the account has only a password. [discordId]: the linked Discord account, if any.
 */
suspend fun AccountEnv.dashPerson(email: String, strong: Boolean = true, stepped: Boolean = true, discordId: Long? = 77L): DashUserFixture {
    val id = createAccount(email)
    discordId?.let { deps.discordLinks.link(id, it, now) }
    val b = browser()
    b.signIn(email)
    if (strong) {
        val (secret, _) = enableTotp(b)
        if (stepped) {
            now += STEP
            b.stepUp("/", "totp", codeFor(secret))
        }
    }
    // The dash browser gets its nonce cookie first (/handoff/start), then account issues the code for that nonce.
    val dash = b.on(DASH_HOST)
    val back = dash.get("/handoff/start?next=/").location()!!.removePrefix("https://${net.polarsystems.web.http.HOST}")
    dash.get(b.get(back).location()!!.removePrefix("https://$DASH_HOST"))
    return DashUserFixture(b, dash, id)
}

fun JsonElement.str() = (this as JsonPrimitive).content

/** The target of a cross-host answer to a POST: the 200 page's link, which must match its meta refresh. Never a 3xx. */
internal suspend fun io.ktor.client.statement.HttpResponse.interstitialUrl(): String {
    kotlin.test.assertEquals(200, status.value)
    kotlin.test.assertNull(headers[io.ktor.http.HttpHeaders.Location])
    val body = this.bodyAsText()
    val href = Regex("""<a href="([^"]+)">Continue to""").find(body)!!.groupValues[1].replace("&amp;", "&")
    kotlin.test.assertTrue("""<meta http-equiv="refresh" content="0;url=${href.replace("&", "&amp;")}">""" in body, body)
    return href
}
