package net.polarsystems.web.link

import io.ktor.http.encodeURLParameter
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import net.polarsystems.web.Deps
import net.polarsystems.web.account.Pages
import net.polarsystems.web.account.StepUpKind
import net.polarsystems.web.account.auditCall
import net.polarsystems.web.account.hex
import net.polarsystems.web.account.limit
import net.polarsystems.web.account.noSecondStepBanner
import net.polarsystems.web.account.principal
import net.polarsystems.web.account.redirectSeeOther
import net.polarsystems.web.account.requireStepUp
import net.polarsystems.web.account.respondLimited
import net.polarsystems.web.account.respondPage
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.SigninId
import net.polarsystems.web.auth.b64url
import net.polarsystems.web.auth.sha256
import net.polarsystems.web.config.DiscordConfig
import net.polarsystems.web.db.Store
import net.polarsystems.web.http.csrfToken
import net.polarsystems.web.http.safeNext
import net.polarsystems.web.limit.ActionClass
import net.polarsystems.web.limit.Rules
import net.polarsystems.webui.Site
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.time.Duration

const val OAUTH_STATE_TTL_MS = 10 * 60_000L
private const val AUTHORIZE_URL = "https://discord.com/oauth2/authorize"
private const val MAX_ANSWER_BYTES = 64 * 1024
private val DISCORD_TIMEOUT = Duration.ofSeconds(5)

enum class LinkResult { OK, TAKEN, ALREADY }

class OAuthState(val signinId: ByteArray, val verifierEnc: ByteArray)

/** `discord_links` and `oauth_states`. A Discord ID belongs to one account (UNIQUE), an account has one Discord ID. */
class DiscordLinks(private val store: Store) {
    fun find(accountId: ByteArray): Long? = store.read { c ->
        c.prepareStatement("SELECT discord_id FROM discord_links WHERE account_id = ?").use {
            it.setBytes(1, accountId)
            it.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
        }
    }

    /** One writer at a time ([Store.tx]), so the checks and the insert cannot interleave with another link. */
    fun link(accountId: ByteArray, discordId: Long, now: Long): LinkResult = store.tx { c ->
        val mine = c.prepareStatement("SELECT discord_id FROM discord_links WHERE account_id = ?").use {
            it.setBytes(1, accountId)
            it.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
        }
        if (mine == discordId) return@tx LinkResult.OK
        if (mine != null) return@tx LinkResult.ALREADY
        val taken = c.prepareStatement("SELECT 1 FROM discord_links WHERE discord_id = ?").use {
            it.setLong(1, discordId)
            it.executeQuery().use { rs -> rs.next() }
        }
        if (taken) return@tx LinkResult.TAKEN
        c.prepareStatement("INSERT INTO discord_links (account_id, discord_id, linked_at) VALUES (?, ?, ?)").use {
            it.setBytes(1, accountId); it.setLong(2, discordId); it.setLong(3, now); it.executeUpdate()
        }
        LinkResult.OK
    }

    fun unlink(accountId: ByteArray): Boolean = store.tx { c ->
        c.prepareStatement("DELETE FROM discord_links WHERE account_id = ?").use { it.setBytes(1, accountId); it.executeUpdate() == 1 }
    }

    /** Also drops expired states, so the table cannot grow without bound. */
    fun putState(stateHash: ByteArray, signinId: ByteArray, verifierEnc: ByteArray, now: Long) {
        store.tx { c ->
            c.prepareStatement("DELETE FROM oauth_states WHERE expires_at <= ?").use { it.setLong(1, now); it.executeUpdate() }
            c.prepareStatement("INSERT INTO oauth_states (state_hash, signin_id, verifier_enc, expires_at) VALUES (?, ?, ?, ?)").use {
                it.setBytes(1, stateHash); it.setBytes(2, signinId); it.setBytes(3, verifierEnc); it.setLong(4, now + OAUTH_STATE_TTL_MS)
                it.executeUpdate()
            }
        }
    }

    /** Single use: reads and deletes in one transaction; null when unknown, used or expired. */
    fun takeState(stateHash: ByteArray, now: Long): OAuthState? = store.tx { c ->
        val row = c.prepareStatement("SELECT signin_id, verifier_enc, expires_at FROM oauth_states WHERE state_hash = ?").use {
            it.setBytes(1, stateHash)
            it.executeQuery().use { rs -> if (rs.next()) Triple(rs.getBytes(1), rs.getBytes(2), rs.getLong(3)) else null }
        } ?: return@tx null
        c.prepareStatement("DELETE FROM oauth_states WHERE state_hash = ?").use { it.setBytes(1, stateHash); it.executeUpdate() }
        if (row.third <= now) null else OAuthState(row.first, row.second)
    }
}

/**
 * Discord OAuth with the `identify` scope and PKCE (S256), for linking only: the token is used for one `GET /users/@me`,
 * only the `id` is kept, and the token is dropped. Nothing here is ever logged. [apiBase] is replaceable in tests only.
 */
class DiscordOAuth(
    val config: DiscordConfig,
    private val clientSecret: ByteArray,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(DISCORD_TIMEOUT).build(),
) {
    fun authorizeUrl(state: String, challenge: String): String =
        "$AUTHORIZE_URL?response_type=code&client_id=${config.clientId.encodeURLParameter()}&scope=identify" +
            "&state=${state.encodeURLParameter()}&code_challenge=${challenge.encodeURLParameter()}&code_challenge_method=S256" +
            "&redirect_uri=${config.redirectUri.encodeURLParameter()}&prompt=consent"

    /** The Discord user ID the [code] belongs to, or null if Discord refuses or does not answer properly. */
    suspend fun userId(code: String, verifier: String): Long? = try {
        runInterruptible(Dispatchers.IO) { fetchId(code, verifier) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) { // malformed JSON or URI
        null
    }

    private fun fetchId(code: String, verifier: String): Long? {
        val form = listOf(
            "client_id" to config.clientId, "client_secret" to String(clientSecret, Charsets.UTF_8), "grant_type" to "authorization_code",
            "code" to code, "redirect_uri" to config.redirectUri, "code_verifier" to verifier,
        ).joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, Charsets.UTF_8)}" }
        val token = (send(HttpRequest.newBuilder(URI.create("${config.apiBase}/oauth2/token"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form)))
            ?.get("access_token") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val me = send(HttpRequest.newBuilder(URI.create("${config.apiBase}/users/@me")).header("Authorization", "Bearer $token").GET())
        // Only the ID is kept; the token goes out of scope here.
        return (me?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.length in 1..20 && it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0 }
    }

    private fun send(b: HttpRequest.Builder): JsonObject? {
        val response = http.send(b.timeout(DISCORD_TIMEOUT).build(), HttpResponse.BodyHandlers.ofInputStream())
        val bytes = response.body().use { it.readNBytes(MAX_ANSWER_BYTES) }
        if (response.statusCode() != 200) return null
        return Json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
    }
}

private val random = SecureRandom()

private fun randomToken(): String = b64url.encodeToString(ByteArray(32).also(random::nextBytes))

private fun oauthAad(signinId: ByteArray) = "oauth:".toByteArray() + signinId

internal const val LINK_PAGE = "/link"
internal const val UNLINK_PAGE = "/link/discord/unlink"

/** Linking a Discord account. Without a `[discord]` table these routes do not exist (404). */
internal fun Route.discordRoutes(deps: Deps) {
    // Where a dash step-up comes back to: on to the dash handoff with a path from the dash allowlist, never anything else.
    get("/link/return") {
        call.respondRedirect("/handoff?next=" + safeNext(call.request.queryParameters["to"], Site.DASH).encodeURLParameter())
    }
    val oauth = deps.discord ?: return
    val pages = DiscordPages(deps.tr)

    get(LINK_PAGE) {
        val me = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        call.respondPage(pages.overview(deps.discordLinks.find(me.accountId) != null, deps.noSecondStepBanner(me.accountId), deps.manager != null))
    }

    get("/link/discord") {
        val me = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        deps.limit(ActionClass.GENERAL, "link:acct:${hex(me.accountId)}", Rules.stepUpAccount)?.let {
            return@get call.respondLimited(Pages(deps.tr), it)
        }
        if (deps.discordLinks.find(me.accountId) != null) return@get call.redirectSeeOther(LINK_PAGE)
        val state = randomToken()
        val verifier = randomToken()
        val challenge = b64url.encodeToString(sha256(verifier))
        deps.discordLinks.putState(
            sha256(state), me.signinId.bytes, deps.secretBox.seal(verifier.toByteArray(), oauthAad(me.signinId.bytes)), deps.clock(),
        )
        call.respondRedirect(oauth.authorizeUrl(state, challenge))
    }

    get("/link/discord/callback") {
        val me = deps.principal(call) ?: return@get call.respondRedirect("/signin")
        val q = call.request.queryParameters
        val code = q["code"]?.takeIf { it.length in 1..512 }
        val state = q["state"]?.takeIf { it.length in 1..64 }
        // The state is used up by the first look at it, whatever follows; one from another sign-in does not match.
        val saved = state?.let { deps.discordLinks.takeState(sha256(it), deps.clock()) }
        val verifier = saved?.takeIf { SigninId(it.signinId) == me.signinId }?.let {
            try {
                String(deps.secretBox.open(it.verifierEnc, oauthAad(it.signinId)), Charsets.UTF_8)
            } catch (_: GeneralSecurityException) {
                null
            }
        }
        if (code == null || verifier == null) return@get call.respondPage(pages.failed(), io.ktor.http.HttpStatusCode.BadRequest)
        val discordId = oauth.userId(code, verifier) ?: return@get call.respondPage(pages.failed(), io.ktor.http.HttpStatusCode.BadGateway)
        when (deps.discordLinks.link(me.accountId, discordId, deps.clock())) {
            LinkResult.OK -> {
                deps.levelCache.invalidate(me.accountId)
                deps.auditCall(call, me.accountId, AuditAction.DISCORD_LINK, AuditResult.OK)
                call.redirectSeeOther(LINK_PAGE)
            }
            LinkResult.TAKEN -> {
                deps.auditCall(call, me.accountId, AuditAction.DISCORD_LINK, AuditResult.DENIED)
                call.respondPage(pages.taken(), io.ktor.http.HttpStatusCode.Conflict)
            }
            LinkResult.ALREADY -> {
                deps.auditCall(call, me.accountId, AuditAction.DISCORD_LINK, AuditResult.DENIED)
                call.respondPage(pages.alreadyLinked(), io.ktor.http.HttpStatusCode.Conflict)
            }
        }
    }

    requireStepUp(StepUpKind.ACCOUNT) {
        get(UNLINK_PAGE) { call.respondPage(pages.confirmUnlink(csrfToken(call))) }

        post(UNLINK_PAGE) {
            val me = deps.principal(call) ?: return@post call.respondRedirect("/signin")
            if (deps.discordLinks.unlink(me.accountId)) {
                deps.levelCache.invalidate(me.accountId)
                deps.auditCall(call, me.accountId, AuditAction.DISCORD_UNLINK, AuditResult.OK)
            }
            call.redirectSeeOther(LINK_PAGE)
        }
    }
}
