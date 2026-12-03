package net.polarsystems.polarbot.visibility

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.utils.data.DataArray
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.api.utils.data.DataType
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.web.OAuthException
import net.polarsystems.polarbot.web.decryptRefreshToken
import net.polarsystems.polarbot.web.encryptRefreshToken
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

// Per-guild command permission sync (Rust `visibility/sync.rs`). Fail-closed rules:
// - Only roles whose mapped level meets a command's [requiredLevel] are allowed; `@everyone` is never added, and
//   unknown commands get an empty list (no override, so `default_member_permissions = 0` hides them from everyone but
//   Administrators).
// - An invalid token (HTTP 401, or 403 "Missing Access" / "Missing Permissions") deletes the stored authorization;
//   nothing new is exposed afterwards. Discord keeps the overrides of the last successful sync, and the in-bot level
//   check stays authoritative either way.
// - Mapped roles that no longer exist in the guild are dropped before the overrides are computed.
// - A failure for one command does not stop the others; the sync then reports the failed commands and is retried.

/** Discord allows at most this many permission overwrites per command. */
internal const val MAX_OVERWRITES = 100

/** Discord "Missing Access". */
internal const val MISSING_ACCESS = 50001L

/** Discord "Missing Permissions". */
internal const val MISSING_PERMISSIONS = 50013L

sealed interface SyncOutcome {
    data class Synced(val commands: Int) : SyncOutcome

    /** No stored authorization for the guild. */
    data object NotAuthorized : SyncOutcome

    /** The token was invalid; the row was deleted and the next `/perms` caller is told to re-authorize. */
    data object Revoked : SyncOutcome
}

/** Rust `SyncError::Discord` and `SyncError::Partial`; OAuth and database errors propagate as themselves. */
open class SyncException(message: String) : Exception(message) {
    class Partial(failed: Int, total: Int, first: String) :
        SyncException("$failed of $total commands not synced (first error: $first)")
}

/** A failed Discord call: HTTP status (null for transport errors) and Discord's JSON error code. No body. */
class DiscordCallException(val status: Int?, val code: Long?) :
    Exception(if (status != null) "HTTP $status" else "request failed")

/** What a failed permission PUT means for the sync. */
enum class PutFailure {
    /** The bearer token is refused: revoke the authorization. */
    REVOKE,

    /** The command no longer exists: skip it. */
    GONE,

    /** Anything else: count it, continue with the other commands, retry later. */
    FAILED,
}

/** Classifies a permission-PUT error by HTTP status and Discord error code. */
fun classifyPutError(status: Int?, code: Long?): PutFailure = when {
    status == 401 -> PutFailure.REVOKE
    status == 403 && (code == MISSING_ACCESS || code == MISSING_PERMISSIONS) -> PutFailure.REVOKE
    status == 404 -> PutFailure.GONE
    else -> PutFailure.FAILED
}

/** Keeps the mappings whose role still exists in the guild. */
fun existingMappings(mapped: List<Pair<Long, Level>>, exists: (Long) -> Boolean): List<Pair<Long, Level>> =
    mapped.filter { exists(it.first) }

/** Roles whose mapped level is at least [required] (sorted, without duplicates). */
fun allowedRoles(required: Level, mapped: List<Pair<Long, Level>>): List<Long> =
    mapped.filter { it.second >= required }.map { it.first }.distinct().sortedWith { a, b -> java.lang.Long.compareUnsigned(a, b) }

/** The roles to allow for one command: never `@everyone` (role id == guild id), at most [MAX_OVERWRITES]. Unknown commands get none. */
fun commandOverwrites(guild: Long, command: String, mapped: List<Pair<Long, Level>>): List<Long> {
    val required = requiredLevel(command) ?: return emptyList()
    return allowedRoles(required, mapped).filter { it != guild }.take(MAX_OVERWRITES)
}

/** The Discord calls a sync makes (faked in tests). All throw [DiscordCallException]. */
interface SyncGateway {
    /** The guild's role ids. */
    suspend fun guildRoleIds(guild: Long): Set<Long>

    /** Global commands (fetched once) plus the guild's own commands (dev-guild registration): (id, name). */
    suspend fun registeredCommands(guild: Long): List<Pair<Long, String>>

    /** PUTs the command's permission overrides (exactly [roles] allowed) with the guild's bearer token. */
    suspend fun putPermissions(accessToken: String, guild: Long, command: Long, roles: List<Long>)
}

/** Refreshes the guild's token, then PUTs each command's permission overrides (Rust `sync`, `run_logged`). */
class VisibilitySyncer(
    private val vis: VisibilityService,
    private val oauth: OAuthRepo,
    private val roles: RolesRepo,
    private val gateway: SyncGateway,
    private val applicationId: Long,
    private val now: () -> Long = ::nowUnix,
) {
    private val log = LoggerFactory.getLogger(VisibilitySyncer::class.java)

    /** Deletes the authorization if it still holds [ciphertext], and remembers the revocation. */
    private fun revoke(guild: Long, ciphertext: ByteArray, why: String): SyncOutcome {
        if (oauth.deleteGuildOAuthIfToken(guild, ciphertext)) {
            vis.markRevoked(guild)
            log.warn("OAuth authorization no longer valid; removed it, /perms will ask to re-authorize guild={} why={}", guild, why)
            return SyncOutcome.Revoked
        }
        // A new authorization replaced the row meanwhile; its own sync is queued.
        log.debug("authorization replaced during sync guild={}", guild)
        return SyncOutcome.NotAuthorized
    }

    suspend fun sync(guild: Long): SyncOutcome {
        val secrets = vis.secrets ?: return SyncOutcome.NotAuthorized
        val row = withContext(Dispatchers.IO) { oauth.guildOAuth(guild) } ?: return SyncOutcome.NotAuthorized
        val ct = row.encryptedRefreshToken

        // 1. Refresh. A token that cannot be decrypted (rotated `oauth_key`) is as good as revoked.
        val refresh = try {
            decryptRefreshToken(secrets.oauthKey, guild, ct, row.nonce)
        } catch (_: OAuthException.Crypto) {
            return revoke(guild, ct, "stored token cannot be decrypted")
        }
        val tokens = try {
            vis.oauthHttp.refresh(applicationId, secrets.clientSecret, refresh)
        } catch (_: OAuthException.InvalidGrant) {
            return revoke(guild, ct, "refresh token rejected")
        }
        if (!tokens.hasRequiredScope()) return revoke(guild, ct, "scope no longer granted")
        val sealed = encryptRefreshToken(secrets.oauthKey, guild, tokens.refreshToken)
        val replaced = withContext(Dispatchers.IO) { oauth.replaceGuildOAuthToken(guild, ct, sealed.ciphertext, sealed.nonce, now()) }
        if (!replaced) {
            // A new authorization replaced the row; its own sync is queued. The access token we hold is still valid,
            // and the overrides depend only on the current role mapping.
            log.debug("authorization replaced during token refresh guild={}", guild)
        }

        // 2. Compute (only roles that still exist) and 3. PUT each command's overrides.
        val roleIds = gateway.guildRoleIds(guild)
        val mapped = existingMappings(withContext(Dispatchers.IO) { roles.roleLevels(guild) }) { it in roleIds }
        val commands = gateway.registeredCommands(guild)
        var synced = 0
        var failed = 0
        var firstError: String? = null
        for ((id, name) in commands) {
            if (alwaysVisible(name)) continue
            try {
                gateway.putPermissions(tokens.accessToken, guild, id, commandOverwrites(guild, name, mapped))
                synced++
            } catch (e: DiscordCallException) {
                when (classifyPutError(e.status, e.code)) {
                    // 4. The access token we were just given is refused: treat as revoked.
                    PutFailure.REVOKE -> return revoke(guild, sealed.ciphertext, "access token rejected")
                    // A stale global command that no longer exists.
                    PutFailure.GONE -> log.debug("command gone; skipped guild={} command={}", guild, name)
                    // Keep going: one failing command must not leave the rest unsynced.
                    PutFailure.FAILED -> {
                        log.warn("command permissions not synced guild={} command={} error={}", guild, name, e.message)
                        failed++
                        if (firstError == null) firstError = "discord error: ${e.message}"
                    }
                }
            }
        }
        if (failed > 0) throw SyncException.Partial(failed, synced + failed, firstError.orEmpty())
        return SyncOutcome.Synced(synced)
    }

    /** Runs [sync] and logs the outcome. Returns `false` when it failed (fully or for some commands) and should be retried. */
    suspend fun runLogged(guild: Long): Boolean = try {
        when (val outcome = sync(guild)) {
            is SyncOutcome.Synced -> log.info("command visibility synced guild={} commands={}", guild, outcome.commands)
            SyncOutcome.NotAuthorized -> log.debug("visibility sync skipped: not authorized guild={}", guild)
            SyncOutcome.Revoked -> {}
        }
        true
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        val why = when (e) {
            is DiscordCallException -> "discord error: ${e.message}"
            else -> e.message ?: e.toString()
        }
        log.warn("command visibility sync failed; will retry guild={} error={}", guild, why)
        false
    }
}

/** Startup: queues one sync per authorized guild (after command registration). */
fun requestStartupSyncs(vis: VisibilityService, oauth: OAuthRepo) {
    if (vis.secrets == null) return
    val log = LoggerFactory.getLogger(VisibilityService::class.java)
    try {
        val guilds = oauth.authorizedGuilds()
        log.info("queueing startup visibility syncs guilds={}", guilds.size)
        guilds.forEach(vis::requestSync)
    } catch (e: Exception) {
        log.warn("cannot list authorized guilds error={}", e.toString())
    }
}

private const val API = "https://discord.com/api/v10"

/** [SyncGateway] on JDA (bot token) for roles and commands, `java.net.http` (bearer token) for the permission PUT. */
class JdaSyncGateway(
    private val jda: () -> JDA,
    private val applicationId: Long,
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
    private val apiBase: String = API,
) : SyncGateway {
    @Volatile
    private var globalCommands: List<Pair<Long, String>>? = null

    private suspend fun <T> discord(block: suspend () -> T): T = try {
        block()
    } catch (e: ErrorResponseException) {
        throw DiscordCallException(e.response?.code, e.errorCode.toLong())
    } catch (e: DiscordCallException) {
        throw e
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        throw DiscordCallException(null, null)
    }

    override suspend fun guildRoleIds(guild: Long): Set<Long> = discord {
        val g = jda().getGuildById(guild) ?: throw DiscordCallException(404, null)
        g.roles.map { it.idLong }.toSet()
    }

    override suspend fun registeredCommands(guild: Long): List<Pair<Long, String>> = discord {
        val global = globalCommands ?: jda().retrieveCommands().submit().await()
            .map { it.idLong to it.name }.also { globalCommands = it }
        val g = jda().getGuildById(guild) ?: throw DiscordCallException(404, null)
        global + g.retrieveCommands().submit().await().map { it.idLong to it.name }
    }

    override suspend fun putPermissions(accessToken: String, guild: Long, command: Long, roles: List<Long>) {
        val perms = DataArray.empty()
        for (role in roles) {
            perms.add(DataObject.empty().put("id", java.lang.Long.toUnsignedString(role)).put("type", 1).put("permission", true))
        }
        val body = DataObject.empty().put("permissions", perms).toString()
        val uri = URI.create(
            "$apiBase/applications/${java.lang.Long.toUnsignedString(applicationId)}/guilds/" +
                "${java.lang.Long.toUnsignedString(guild)}/commands/${java.lang.Long.toUnsignedString(command)}/permissions",
        )
        val request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Type", "application/json")
            .header("User-Agent", "DiscordBot (https://github.com/fagerstromfilip/PolarSystems, 1)")
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build()
        // One retry after a rate limit (Discord says how long; capped), as twilight's ratelimiter would wait.
        repeat(2) { attempt ->
            val (status, bytes) = try {
                withContext(Dispatchers.IO) {
                    val resp = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
                    resp.body().use { resp.statusCode() to it.readNBytes(64 * 1024) }
                }
            } catch (_: IOException) {
                throw DiscordCallException(null, null)
            }
            if (status in 200..299) return
            val json = runCatching { DataObject.fromJson(bytes) }.getOrNull()
            if (status == 429 && attempt == 0) {
                val wait = json?.takeIf { it.isType("retry_after", DataType.FLOAT) || it.isType("retry_after", DataType.INT) }
                    ?.getDouble("retry_after") ?: 1.0
                delay((wait.coerceIn(0.0, 10.0) * 1000).toLong())
                return@repeat
            }
            val code = json?.takeIf { it.isType("code", DataType.INT) }?.getLong("code")
            throw DiscordCallException(status, code)
        }
        throw DiscordCallException(429, null)
    }
}
