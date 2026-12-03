package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageType
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.entities.channel.attribute.IAgeRestrictedChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.Request
import net.dv8tion.jda.api.requests.Response
import net.dv8tion.jda.api.requests.Route
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.internal.requests.RestActionImpl
import net.dv8tion.jda.internal.requests.restaction.AuditableRestActionImpl
import net.polarsystems.polarbot.moderation.AUDIT_REASON_MAX
import net.polarsystems.polarbot.moderation.RoleInfo
import net.polarsystems.polarbot.moderation.fetchMemberRoleIds
import net.polarsystems.polarbot.moderation.fetchRoles
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.mapDiscord
import java.time.Instant
import java.time.OffsetDateTime
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import java.util.concurrent.TimeUnit
import java.util.function.BiFunction

/** What the pipeline needs to know about a channel to decide whether it is age-restricted. */
data class ChannelInfo(
    /** A thread follows its parent's flag. */
    val isThread: Boolean,
    /** The channel's own NSFW flag (`false` when Discord sent none). Unused for threads. */
    val nsfw: Boolean,
    val parentId: Long?,
)

/**
 * Every Discord call and cache read the live scanner makes, with the bot as the actor (ruling P3-2: the scanner has no
 * interaction member, so it cannot use [net.polarsystems.polarbot.moderation.ModGateway]). [JdaScanGateway] is the real
 * one; tests use a fake. Failing calls throw [net.polarsystems.polarbot.moderation.ModException] (already mapped, see
 * [mapDiscord]); cancellation is not mapped.
 */
interface ScanGateway {
    val botUserId: Long

    /** The guild owner from the cache; `null` when the guild is not cached. */
    fun guildOwnerId(guildId: Long): Long?

    /** Guild permissions of [roles] plus `@everyone` from the cache; unknown roles add nothing. */
    fun cachedPermissions(guildId: Long, roles: List<Long>): Set<Permission>

    /** The parent of a cached thread; `null` for anything else. */
    fun cachedThreadParent(channelId: Long): Long?

    /** The channel from the cache, else over HTTP; `null` when it cannot be read. */
    suspend fun channelInfo(channelId: Long): ChannelInfo?

    /** RAW role ids over HTTP; `null` when [userId] is not in the guild. */
    suspend fun memberRoleIds(guildId: Long, userId: Long): List<Long>?

    /** Every role with position and permissions: from the cache, or with [fresh] over HTTP. */
    suspend fun roles(guildId: Long, fresh: Boolean): Map<Long, RoleInfo>

    /** Deletes a message; one that is already gone (404) counts as deleted. */
    suspend fun deleteMessage(channelId: Long, messageId: Long, auditReason: String)

    /** A member over HTTP (raw role ids, timeout end, names); `null` when [userId] is not in the guild. */
    suspend fun member(guildId: Long, userId: Long): MemberInfo?

    /** Username and global name of a user over HTTP; empty when it cannot be read. */
    suspend fun userNames(userId: Long): List<String>

    /** Lifts a ban; `false` when [target] was not banned. */
    suspend fun unban(guildId: Long, target: Long, auditReason: String): Boolean
    suspend fun untimeout(guildId: Long, target: Long, auditReason: String)

    /** The buttons of a message as Discord has them now (a card button press re-checks them); `null` when unreadable. */
    suspend fun cardComponents(channelId: Long, messageId: Long): List<ComponentRow>?

    /** Posts a card (mentions: only [Card.mentionRoles]). Throws when Discord refuses. */
    suspend fun postCard(channelId: Long, card: Card)

    suspend fun timeout(guildId: Long, target: Long, until: Instant, auditReason: String)
    suspend fun kick(guildId: Long, target: Long, auditReason: String)
    suspend fun ban(guildId: Long, target: Long, auditReason: String)
}

/** A guild member as Discord reports it. */
data class MemberInfo(
    val roles: List<Long>,
    /** Unix seconds the timeout ends; `null` when never timed out. */
    val timedOutUntil: Long?,
    /** Username, global name and nickname (those present). */
    val names: List<String>,
)

private val GET_MEMBER = Route.get("guilds/{guild_id}/members/{user_id}")
private val GET_USER = Route.get("users/{user_id}")
private val GET_MESSAGE = Route.get("channels/{channel_id}/messages/{message_id}")
private val GET_CHANNEL = Route.get("channels/{channel_id}")
private val DELETE_MESSAGE = Route.delete("channels/{channel_id}/messages/{message_id}")

/** Discord channel types that are threads (announcement, public, private). */
private val THREAD_TYPES = setOf(10, 11, 12)

class JdaScanGateway(private val jda: JDA) : ScanGateway {
    override val botUserId: Long get() = jda.selfUser.idLong

    override fun guildOwnerId(guildId: Long): Long? = jda.getGuildById(guildId)?.ownerIdLong

    override fun cachedPermissions(guildId: Long, roles: List<Long>): Set<Permission> {
        val guild = jda.getGuildById(guildId) ?: return emptySet()
        var bits = guild.publicRole.permissionsRaw
        for (id in roles) bits = bits or (guild.getRoleById(id)?.permissionsRaw ?: 0L)
        return Permission.getPermissions(bits)
    }

    override fun cachedThreadParent(channelId: Long): Long? {
        val channel = jda.getChannelById(ThreadChannel::class.java, channelId) ?: return null
        return try {
            channel.parentChannel.idLong
        } catch (e: IllegalStateException) {
            null
        }
    }

    override suspend fun channelInfo(channelId: Long): ChannelInfo? {
        cachedChannelInfo(channelId)?.let { return it }
        return try {
            val json = RestActionImpl<DataObject>(
                jda, GET_CHANNEL.compile(channelId.toString()),
                BiFunction { response, _ -> response.getObject() },
            ).submit().await()
            val thread = json.getInt("type", -1) in THREAD_TYPES
            ChannelInfo(thread, json.getBoolean("nsfw", false), if (json.isNull("parent_id")) null else json.getUnsignedLong("parent_id"))
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun cachedChannelInfo(channelId: Long): ChannelInfo? {
        val channel = jda.getChannelById(GuildChannel::class.java, channelId) ?: return null
        if (channel is ThreadChannel) {
            val parent = try {
                channel.parentChannel.idLong
            } catch (e: IllegalStateException) {
                null
            }
            return ChannelInfo(true, false, parent)
        }
        return ChannelInfo(false, (channel as? IAgeRestrictedChannel)?.isNSFW ?: false, null)
    }

    override suspend fun memberRoleIds(guildId: Long, userId: Long): List<Long>? =
        mapDiscord { fetchMemberRoleIds(jda, guildId, userId) }

    override suspend fun roles(guildId: Long, fresh: Boolean): Map<Long, RoleInfo> {
        if (fresh) return mapDiscord { fetchRoles(jda, guildId) }
        val guild = jda.getGuildById(guildId) ?: return emptyMap()
        return guild.roleCache.associate { it.idLong to RoleInfo(it.positionRaw.toLong(), it.permissionsRaw) }
    }

    override suspend fun member(guildId: Long, userId: Long): MemberInfo? = mapDiscord {
        try {
            val json = RestActionImpl<DataObject>(
                jda, GET_MEMBER.compile(guildId.toString(), userId.toString()),
                BiFunction { response, _ -> response.getObject() },
            ).submit().await()
            val roles = json.getArray("roles")
            val user = json.optObject("user").orElse(null)
            MemberInfo(
                roles = List(roles.length()) { roles.getUnsignedLong(it) },
                timedOutUntil = json.getString("communication_disabled_until", null)?.let { OffsetDateTime.parse(it).toEpochSecond() },
                names = listOfNotNull(user?.getString("username", null), user?.getString("global_name", null), json.getString("nick", null)),
            )
        } catch (e: ErrorResponseException) {
            if (e.errorCode == 10007 || e.errorCode == 10013) null else throw e
        }
    }

    override suspend fun userNames(userId: Long): List<String> = try {
        val json = RestActionImpl<DataObject>(
            jda, GET_USER.compile(userId.toString()),
            BiFunction { response, _ -> response.getObject() },
        ).submit().await()
        listOfNotNull(json.getString("username", null), json.getString("global_name", null))
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    override suspend fun unban(guildId: Long, target: Long, auditReason: String): Boolean = mapDiscord {
        try {
            guild(guildId).unban(UserSnowflake.fromId(target)).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
            true
        } catch (e: ErrorResponseException) {
            if (e.response.code == 404) false else throw e
        }
    }

    override suspend fun untimeout(guildId: Long, target: Long, auditReason: String) = mapDiscord {
        guild(guildId).removeTimeout(UserSnowflake.fromId(target)).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun cardComponents(channelId: Long, messageId: Long): List<ComponentRow>? = try {
        val json = RestActionImpl<DataObject>(
            jda, GET_MESSAGE.compile(channelId.toString(), messageId.toString()),
            BiFunction { response, _ -> response.getObject() },
        ).submit().await()
        rawComponentRows(json)
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun postCard(channelId: Long, card: Card) = mapDiscord {
        val channel = jda.getChannelById(MessageChannel::class.java, channelId)
            ?: throw IllegalStateException("log channel $channelId is not visible to the bot")
        channel.sendMessage(toCreateData(card)).submit().await()
        Unit
    }

    override suspend fun deleteMessage(channelId: Long, messageId: Long, auditReason: String) = mapDiscord {
        try {
            AuditableRestActionImpl(
                jda, DELETE_MESSAGE.compile(channelId.toString(), messageId.toString()),
                BiFunction<Response, Request<Unit>, Unit> { _, _ -> },
            ).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        } catch (e: ErrorResponseException) {
            if (e.response.code != 404) throw e
        }
        Unit
    }

    private fun guild(guildId: Long) =
        jda.getGuildById(guildId) ?: throw IllegalStateException("guild $guildId is not cached")

    override suspend fun timeout(guildId: Long, target: Long, until: Instant, auditReason: String) = mapDiscord {
        guild(guildId).timeoutUntil(UserSnowflake.fromId(target), until).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun kick(guildId: Long, target: Long, auditReason: String) = mapDiscord {
        guild(guildId).kick(UserSnowflake.fromId(target)).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun ban(guildId: Long, target: Long, auditReason: String) = mapDiscord {
        guild(guildId).ban(UserSnowflake.fromId(target), 0, TimeUnit.SECONDS).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }
}

/** Only these message kinds are scanned (Rust `MessageType::Regular | Reply`). */
enum class MessageKind { REGULAR, REPLY, OTHER }

/** A forwarded message's text and attachment file names (`message_snapshots`). */
data class Snapshot(val content: String, val attachmentNames: List<String> = emptyList())

/**
 * The parts of a Discord message the scanner reads, extracted from JDA's `Message` ([scanMessageOf]) so the pipeline and
 * its tests need no JDA objects. Nothing here is stored.
 */
data class ScanMessage(
    val id: Long,
    val channelId: Long,
    /** `null` in a DM. */
    val guildId: Long?,
    val authorId: Long,
    /** A bot or a system user. */
    val authorIsBot: Boolean = false,
    val webhook: Boolean = false,
    val kind: MessageKind = MessageKind.REGULAR,
    val content: String,
    /** Unix seconds of `edited_timestamp`; `null` when the message was never edited. */
    val editedAt: Long? = null,
    val attachmentNames: List<String> = emptyList(),
    val snapshots: List<Snapshot> = emptyList(),
    /** The roles of the message's member data; empty without one. */
    val memberRoles: List<Long> = emptyList(),
    /** Unix seconds; `null` without member data. */
    val joinedAt: Long? = null,
    val mentionCount: Long = 0,
    val roleMentionCount: Long = 0,
    /**
     * [memberRoles] are the raw ids of the gateway payload. `false` when the payload was not available and the ids come
     * from JDA's cache-filtered member (unknown roles dropped): then exempt/staff checks may miss a role, so the
     * pipeline never punishes on such a message (it only deletes).
     */
    val rolesComplete: Boolean = true,
) {
    val edited: Boolean get() = editedAt != null
}

/**
 * What the raw `MESSAGE_CREATE`/`MESSAGE_UPDATE` payload says that JDA's entities lose (Rust reads these from the payload).
 * [complete]: the payload had a `member` object, so [roles] are the author's raw role ids; without one nothing is known
 * about the roles (they are not "none").
 */
data class RawMessageData(
    val roles: List<Long>,
    val mentions: Long,
    val roleMentions: Long,
    val complete: Boolean,
    /** The payload's `edited_timestamp` in epoch seconds (`null`: never edited). With [digest] it identifies the update. */
    val editedAt: Long?,
    /** [EditTracker.hash] of the payload's `content`. */
    val digest: ContentDigest,
)

/** The raw ids of a message payload (`d`), or `null` for a message outside a guild. */
fun rawMessageData(payload: DataObject): RawMessageData? {
    if (!payload.hasKey("guild_id") || payload.isNull("guild_id")) return null
    val member = payload.optObject("member").orElse(null)
    val roles = member?.optArray("roles")?.orElse(null)?.let { a -> List(a.length()) { a.getUnsignedLong(it) } }
    return RawMessageData(
        roles ?: emptyList(),
        (payload.optArray("mentions").orElse(null)?.length() ?: 0).toLong(),
        (payload.optArray("mention_roles").orElse(null)?.length() ?: 0).toLong(),
        complete = roles != null,
        editedAt = payload.getString("edited_timestamp", null)?.let {
            try {
                java.time.OffsetDateTime.parse(it).toEpochSecond()
            } catch (e: java.time.DateTimeException) {
                null
            }
        },
        digest = EditTracker.hash(payload.getString("content", "")),
    )
}

/** A message ready to scan. */
data class PairedMessage(val message: ScanMessage, val isEdit: Boolean)

/**
 * What [MessagePairing.parsed] decided. A [parked] message must be released by `expire(isEdit, id, token)` if its raw
 * payload does not follow.
 */
data class PairResult(val ready: List<PairedMessage>, val parked: Boolean, val token: Long = 0)

/**
 * Pairs JDA's parsed message event with the raw gateway event of the same message. In JDA 6.7 the parsed event is fired
 * FIRST and the raw event right after it, on the same thread; during an EventCache replay (guild still loading) the raw
 * event came earlier. So whichever arrives first waits for the other:
 *  - [parsed] with a matching stashed raw entry: merged and ready at once; otherwise the message is parked.
 *  - [raw] with a matching parked message: merged and ready; otherwise the raw data is stashed.
 *  - [expire]: the fallback. A parked message whose raw event never came (raw events off) is released unmerged, with
 *    `rolesComplete = false` (it is still scanned and deleted, never punished). The caller calls it after a short delay.
 *
 * A raw payload only pairs with a message that has the same `edited_timestamp` and content digest. JDA fires no parsed
 * event for some updates (partial updates such as link-preview unfurls, ephemeral or system messages) but the raw event
 * still comes; such an orphan would otherwise be merged into the NEXT real edit, scoring every edit one payload late. A
 * mismatching entry is discarded. Raw entries also expire after [rawTtlMs]. Create and update are keyed apart.
 * Both maps are bounded; a parked message pushed out by the bound is released unmerged, never dropped.
 */
class MessagePairing(
    private val maxParked: Int = 1_024,
    private val maxRaw: Int = 10_000,
    private val rawTtlMs: Long = 600_000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Key(val isEdit: Boolean, val id: Long)
    private class Parked(val message: ScanMessage, val token: Long)
    private class Stashed(val data: RawMessageData, val at: Long)

    private var nextToken = 1L
    private val parkedMap = LinkedHashMap<Key, Parked>()
    private val rawMap = LinkedHashMap<Key, Stashed>()

    private fun matches(m: ScanMessage, d: RawMessageData) = d.editedAt == m.editedAt && d.digest == EditTracker.hash(m.content)

    private fun dropExpiredRaw() {
        val now = clock()
        val it = rawMap.values.iterator()
        while (it.hasNext() && now - it.next().at >= rawTtlMs) it.remove()
    }

    @Synchronized
    fun parsed(isEdit: Boolean, message: ScanMessage): PairResult {
        val key = Key(isEdit, message.id)
        dropExpiredRaw()
        rawMap.remove(key)?.let { stashed ->
            if (matches(message, stashed.data)) {
                return PairResult(listOf(PairedMessage(merge(message, stashed.data), isEdit)), parked = false)
            }
            // A stale orphan (its parsed event never came): discard and wait for this message's own payload.
        }
        val out = ArrayList<PairedMessage>(1)
        val token = nextToken++
        parkedMap[key] = Parked(message, token)
        while (parkedMap.size > maxParked) {
            val eldest = parkedMap.entries.first()
            parkedMap.remove(eldest.key)
            out += PairedMessage(eldest.value.message, eldest.key.isEdit)
        }
        return PairResult(out, parked = key in parkedMap, token = token)
    }

    @Synchronized
    fun raw(isEdit: Boolean, id: Long, data: RawMessageData): List<PairedMessage> {
        val key = Key(isEdit, id)
        val parked = parkedMap[key]
        if (parked != null && matches(parked.message, data)) {
            parkedMap.remove(key)
            return listOf(PairedMessage(merge(parked.message, data), isEdit))
        }
        dropExpiredRaw()
        rawMap.remove(key)
        rawMap[key] = Stashed(data, clock())
        while (rawMap.size > maxRaw) rawMap.remove(rawMap.keys.first())
        return emptyList()
    }

    /** Releases the message parked under [token]; an older timer cannot release a newer park of the same message. */
    @Synchronized
    fun expire(isEdit: Boolean, id: Long, token: Long): PairedMessage? {
        val key = Key(isEdit, id)
        val parked = parkedMap[key] ?: return null
        if (parked.token != token) return null
        parkedMap.remove(key)
        return PairedMessage(parked.message, isEdit)
    }

    @Synchronized internal fun parkedCount() = parkedMap.size

    @Synchronized internal fun rawCount() = rawMap.size

    private fun merge(m: ScanMessage, d: RawMessageData) = m.copy(
        memberRoles = if (d.complete) d.roles else m.memberRoles,
        mentionCount = d.mentions,
        roleMentionCount = d.roleMentions,
        rolesComplete = d.complete,
    )
}

/** The guild message JDA delivered, as the scanner sees it (roles from JDA's cache until [MessagePairing] merges the raw ids). Call only for `isFromGuild` messages. */
fun scanMessageOf(m: Message): ScanMessage {
    val member = m.member
    return ScanMessage(
        id = m.idLong,
        channelId = m.channelIdLong,
        guildId = if (m.isFromGuild) m.guildIdLong else null,
        authorId = m.author.idLong,
        authorIsBot = m.author.isBot || m.author.isSystem,
        webhook = m.isWebhookMessage,
        kind = when (m.type) {
            MessageType.DEFAULT -> MessageKind.REGULAR
            MessageType.INLINE_REPLY -> MessageKind.REPLY
            else -> MessageKind.OTHER
        },
        content = m.contentRaw,
        editedAt = m.timeEdited?.toEpochSecond(),
        attachmentNames = m.attachments.map { it.fileName },
        snapshots = m.messageSnapshots.map { s -> Snapshot(s.contentRaw, s.attachments.map { it.fileName }) },
        memberRoles = member?.roles?.map { it.idLong } ?: emptyList(),
        joinedAt = member?.timeJoined?.toEpochSecond(),
        mentionCount = m.mentions.users.size.toLong(),
        roleMentionCount = m.mentions.roles.size.toLong(),
        rolesComplete = false, // until MessagePairing merges the raw payload
    )
}
