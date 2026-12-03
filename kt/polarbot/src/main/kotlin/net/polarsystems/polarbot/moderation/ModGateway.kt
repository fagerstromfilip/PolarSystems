package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.Route
import net.dv8tion.jda.api.utils.data.DataArray
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.internal.requests.RestActionImpl
import net.polarsystems.polarbot.permissions.effectivePermissions
import java.util.function.BiFunction
import net.dv8tion.jda.api.exceptions.HierarchyException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Discord "Unknown Ban" (unban of a user who is not banned). */
const val UNKNOWN_BAN = 10026

/** The moderator running a command: the interaction's member. */
data class ModActor(
    val userId: Long,
    val name: String,
    val roles: List<Long>,
    /** Guild-level permissions; the guild owner includes ADMINISTRATOR (Discord gives owners everything). */
    val permissions: Set<Permission>,
)

/** A role as the hierarchy check needs it: Discord's raw position and permission bits; [managed] roles belong to an integration or bot and cannot be given to members. */
data class RoleInfo(val position: Long, val permissions: Long, val managed: Boolean = false)

/**
 * Every Discord call the moderation flow makes. [JdaModGateway] is the real one; tests use a fake.
 * Implementations throw [ModException] (already mapped: 403/50013 => [ModException.BotMissingPermission] and so on,
 * see [mapDiscordFailure]); cancellation is not mapped.
 */
interface ModGateway {
    val actor: ModActor
    val botUserId: Long

    suspend fun guildOwnerId(): Long

    /**
     * The RAW role ids of member [userId] as Discord reports them (over HTTP), `null` when [userId] is not (or no longer)
     * in the guild. Never filtered through a role cache: an id the cache does not know must stay visible so the flow can
     * refresh the roles or refuse (Rust uses the raw ids the same way).
     */
    suspend fun memberRoleIds(userId: Long): List<Long>?

    /**
     * Every role of the guild with position and permissions: from the cache, or with [fresh] re-read over HTTP (used when
     * an id is missing from the cached copy).
     */
    suspend fun roles(fresh: Boolean): Map<Long, RoleInfo>

    suspend fun ban(target: Long, deleteMessageSeconds: Int, auditReason: String)
    suspend fun unban(target: Long, auditReason: String)
    suspend fun kick(target: Long, auditReason: String)
    suspend fun timeout(target: Long, until: Instant, auditReason: String)
    suspend fun untimeout(target: Long, auditReason: String)

    /** Posts [embed] in [channelId] with mentions disabled. May throw; the caller only logs. */
    suspend fun postModlog(channelId: Long, embed: MessageEmbed)
}

/** Rust `mod_error_from_parts`: `(HTTP status, Discord error code)` of a response, `null` for other failures. */
fun modErrorFromParts(parts: Pair<Int, Int?>?, display: String): ModException = when {
    parts == null -> ModException.Discord(display)
    parts.second == UNKNOWN_BAN -> ModException("err-not-banned")
    else -> ModException.fromHttpStatus(parts.first, parts.second)
}

/** Maps what JDA throws to the error the moderator sees (403/50013 => missing permission, 10007 => not a member, ...). */
fun mapDiscordFailure(e: Throwable): ModException = when (e) {
    is ModException -> e
    is ErrorResponseException -> {
        val r = modErrorFromParts(e.response.code to e.errorCode.takeIf { it > 0 }, e.toString())
        if (r is ModException.Discord) ModException.Discord(r.detail, e) else r
    }
    // JDA refuses locally (from cached permissions/roles) what Discord would answer with 403.
    is InsufficientPermissionException, is HierarchyException -> ModException.BotMissingPermission()
    else -> ModException.Discord(e.toString(), e)
}

private suspend fun <T> mapped(block: suspend () -> T): T =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw mapDiscordFailure(e)
    }

private val GET_MEMBER = Route.get("guilds/{guild_id}/members/{user_id}")
private val GET_ROLES = Route.get("guilds/{guild_id}/roles")

/**
 * The RAW role ids of [userId] in [guildId] over HTTP, `null` when [userId] is not (or no longer) a member
 * (10007 Unknown Member, 10013 Unknown User). Throws what JDA throws; callers map it with [mapDiscordFailure].
 */
internal suspend fun fetchMemberRoleIds(jda: JDA, guildId: Long, userId: Long): List<Long>? =
    try {
        val json = RestActionImpl<DataObject>(
            jda, GET_MEMBER.compile(guildId.toString(), userId.toString()),
            BiFunction { response, _ -> response.getObject() },
        ).submit().await()
        val roles = json.getArray("roles")
        List(roles.length()) { roles.getUnsignedLong(it) }
    } catch (e: ErrorResponseException) {
        if (e.errorCode == 10007 || e.errorCode == 10013) null else throw e
    }

/** Every role of [guildId] with position and permissions, over HTTP. */
internal suspend fun fetchRoles(jda: JDA, guildId: Long): Map<Long, RoleInfo> {
    val array = RestActionImpl<DataArray>(
        jda, GET_ROLES.compile(guildId.toString()),
        BiFunction { response, _ -> response.getArray() },
    ).submit().await()
    return (0 until array.length()).associate {
        val r = array.getObject(it)
        r.getUnsignedLong("id") to RoleInfo(r.getLong("position"), r.getString("permissions", "0").toLong(), r.getBoolean("managed", false))
    }
}

internal suspend fun <T> mapDiscord(block: suspend () -> T): T = mapped(block)

/**
 * The JDA implementation: [member] is the interaction's member of [guild].
 *
 * JDA drops role ids it does not have cached when it builds a `Member` (`EntityBuilder.createMember`), which would hide
 * exactly the stale-cache case the hierarchy check must refuse. So the target's and the bot's roles are read as raw
 * REST data instead. The ACTOR's roles come from the interaction payload through JDA's cache: an unknown id is dropped,
 * which can only make the actor look lower (a lower level and a lower top role), i.e. it fails closed.
 */
class JdaModGateway(private val jda: JDA, private val guild: Guild, member: Member) : ModGateway {
    override val actor: ModActor = ModActor(
        userId = member.idLong,
        name = member.user.name,
        roles = member.roles.map { it.idLong },
        permissions = effectivePermissions(member),
    )

    override val botUserId: Long get() = jda.selfUser.idLong

    override suspend fun guildOwnerId(): Long = guild.ownerIdLong

    override suspend fun memberRoleIds(userId: Long): List<Long>? = mapped { fetchMemberRoleIds(jda, guild.idLong, userId) }

    override suspend fun roles(fresh: Boolean): Map<Long, RoleInfo> =
        if (!fresh) {
            guild.roleCache.associate { it.idLong to RoleInfo(it.positionRaw.toLong(), it.permissionsRaw) }
        } else {
            mapped { fetchRoles(jda, guild.idLong) }
        }

    override suspend fun ban(target: Long, deleteMessageSeconds: Int, auditReason: String) = mapped {
        guild.ban(UserSnowflake.fromId(target), deleteMessageSeconds, TimeUnit.SECONDS).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun unban(target: Long, auditReason: String) = mapped {
        guild.unban(UserSnowflake.fromId(target)).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun kick(target: Long, auditReason: String) = mapped {
        guild.kick(UserSnowflake.fromId(target)).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun timeout(target: Long, until: Instant, auditReason: String) = mapped {
        guild.timeoutUntil(UserSnowflake.fromId(target), until).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun untimeout(target: Long, auditReason: String) = mapped {
        guild.removeTimeout(UserSnowflake.fromId(target)).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun postModlog(channelId: Long, embed: MessageEmbed) {
        val channel = jda.getChannelById(MessageChannel::class.java, channelId)
            ?: throw IllegalStateException("log channel $channelId is not visible to the bot")
        channel.sendMessageEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
    }
}
