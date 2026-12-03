package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.api.requests.Route
import net.dv8tion.jda.internal.requests.RestActionImpl
import net.polarsystems.polarbot.moderation.fetchRoles
import net.polarsystems.polarbot.moderation.mapDiscord
import org.slf4j.LoggerFactory
import java.util.function.BiFunction

/**
 * The Discord reads `/scanner` and "Analyze with PolarBot" make, so the command logic runs without a connection in tests.
 * [JdaScannerGateway] is the real one.
 */
internal interface ScannerCommandGateway {
    /** The guild the channel belongs to: the cache, else HTTP; `null` when it cannot be verified (Rust `require_guild_channel`). */
    suspend fun channelGuildId(channelId: Long): Long?

    /** Whether the role belongs to [guildId]: the cache, else the guild's role list over HTTP (Rust `require_guild_role`). */
    suspend fun roleInGuild(guildId: Long, roleId: Long): Boolean

    /** Whether the presser may view [channelId] and read its history (a thread uses its parent's overwrites); unverifiable is `false`. */
    suspend fun presserCanRead(channelId: Long): Boolean

    /** The message as Discord has it; `null` when the bot cannot read it. */
    suspend fun fetchMessage(channelId: Long, messageId: Long): AnalyzeMessage?
}

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.scanner")
private val GET_CHANNEL = Route.get("channels/{channel_id}")
private val GET_MESSAGE = Route.get("channels/{channel_id}/messages/{message_id}")

private val GET_THREAD_MEMBER = Route.get("channels/{channel_id}/thread-members/{user_id}")

/** Discord's private thread channel type. */
internal const val PRIVATE_THREAD = 12

/**
 * Whether a presser may read a channel of [type] given their permissions on it (a thread: on its parent). Public threads
 * follow the parent; a private thread (R3-9, beyond Rust) also needs MANAGE_THREADS on the parent or verified membership
 * ([isMember] true; `null` = lookup failed or not made, refused).
 */
internal fun canReadThread(type: Int, parentPerms: Set<Permission>, isMember: Boolean?): Boolean {
    if (Permission.VIEW_CHANNEL !in parentPerms || Permission.MESSAGE_HISTORY !in parentPerms) return false
    if (type != PRIVATE_THREAD) return true
    return Permission.MANAGE_THREADS in parentPerms || isMember == true
}

/** Discord channel types that are threads (announcement, public, private). */
private val THREAD_TYPES = setOf(10, 11, 12)

/** [presser] is the interaction's member (JDA does not cache members). */
internal class JdaScannerGateway(private val jda: JDA, private val presser: Member?) : ScannerCommandGateway {
    private suspend fun rawChannel(channelId: Long): DataObject? = try {
        RestActionImpl<DataObject>(
            jda, GET_CHANNEL.compile(channelId.toString()),
            BiFunction { response, _ -> response.getObject() },
        ).submit().await()
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("scanner: cannot fetch channel channel={} error={}", channelId, e.toString())
        null
    }

    override suspend fun channelGuildId(channelId: Long): Long? {
        jda.getGuildChannelById(channelId)?.let { return it.guild.idLong }
        val json = rawChannel(channelId) ?: return null
        return if (json.isNull("guild_id") || !json.hasKey("guild_id")) null else json.getUnsignedLong("guild_id")
    }

    override suspend fun roleInGuild(guildId: Long, roleId: Long): Boolean {
        jda.getRoleById(roleId)?.let { return it.guild.idLong == guildId }
        return roleId in mapDiscord { fetchRoles(jda, guildId) }
    }

    override suspend fun presserCanRead(channelId: Long): Boolean {
        val member = presser ?: return false
        val cached = jda.getGuildChannelById(channelId)
        val type: Int
        val parent: net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
        if (cached == null) {
            // An archived thread is not cached: its parent decides.
            val json = rawChannel(channelId) ?: return false
            type = json.getInt("type", -1)
            if (type !in THREAD_TYPES || json.isNull("parent_id")) return false
            parent = jda.getGuildChannelById(json.getUnsignedLong("parent_id")) ?: return false
        } else if (cached is net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel) {
            type = if (cached.type == net.dv8tion.jda.api.entities.channel.ChannelType.GUILD_PRIVATE_THREAD) PRIVATE_THREAD else 11
            parent = try {
                cached.parentChannel
            } catch (e: RuntimeException) {
                // Parent unknown or not a container: refuse cleanly (err-analyze-no-access), not err-internal.
                return false
            }
        } else {
            type = -1
            parent = cached
        }
        val perms = setOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY, Permission.MANAGE_THREADS)
            .filter { member.hasPermission(parent, it) }.toSet()
        // Never the thread-member cache: private threads ask Discord.
        val isMember = if (type == PRIVATE_THREAD && Permission.MANAGE_THREADS !in perms) threadMember(channelId, member.idLong) else null
        return canReadThread(type, perms, isMember)
    }

    private suspend fun threadMember(threadId: Long, userId: Long): Boolean? = try {
        RestActionImpl<Boolean>(
            jda, GET_THREAD_MEMBER.compile(threadId.toString(), userId.toString()),
            BiFunction { _, _ -> true },
        ).submit().await()
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun fetchMessage(channelId: Long, messageId: Long): AnalyzeMessage? = try {
        val json = RestActionImpl<DataObject>(
            jda, GET_MESSAGE.compile(channelId.toString(), messageId.toString()),
            BiFunction { response, _ -> response.getObject() },
        ).submit().await()
        analyzeMessageOf(json)
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        log.debug("analyze: cannot fetch message channel={} error={}", channelId, e.toString())
        null
    }
}

private fun attachmentsOf(array: net.dv8tion.jda.api.utils.data.DataArray?): List<AnalyzeAttachment> =
    if (array == null) emptyList() else List(array.length()) {
        val a = array.getObject(it)
        AnalyzeAttachment(a.getString("filename", ""), a.getString("content_type", null), a.getLong("size", 0), a.getString("url", null))
    }

/** An HTTP message object (`GET /channels/{c}/messages/{m}`) as the analysis reads it. */
internal fun analyzeMessageOf(json: DataObject): AnalyzeMessage {
    val snapshots = json.optArray("message_snapshots").orElse(null)?.let { a ->
        List(a.length()) {
            val inner = a.getObject(it).optObject("message").orElse(null)
            AnalyzeSnapshot(inner?.getString("content", "") ?: "", attachmentsOf(inner?.optArray("attachments")?.orElse(null)))
        }
    } ?: emptyList()
    return AnalyzeMessage(
        id = json.getUnsignedLong("id"),
        channelId = json.getUnsignedLong("channel_id"),
        authorId = json.getObject("author").getUnsignedLong("id"),
        content = json.getString("content", ""),
        attachments = attachmentsOf(json.optArray("attachments").orElse(null)),
        snapshots = snapshots,
        mentions = (json.optArray("mentions").orElse(null)?.length() ?: 0).toLong(),
        roleMentions = (json.optArray("mention_roles").orElse(null)?.length() ?: 0).toLong(),
        joinedAt = json.optObject("member").orElse(null)?.getString("joined_at", null)
            ?.let { java.time.OffsetDateTime.parse(it).toEpochSecond() },
    )
}

private val ROLE_MENTION = Regex("<@&(\\d+)>")

/** Distinct role ids written as `<@&id>` in [text] (Discord's `mention_roles` has each role once). */
internal fun distinctRoleMentions(text: String): Long = ROLE_MENTION.findAll(text).map { it.groupValues[1].trimStart('0') }.toSet().size.toLong()

/** A JDA message (the clicked one, from the interaction's resolved data) as the analysis reads it. */
internal fun analyzeMessageOf(m: Message): AnalyzeMessage = AnalyzeMessage(
    id = m.idLong,
    channelId = m.channelIdLong,
    authorId = m.author.idLong,
    content = m.contentRaw,
    attachments = m.attachments.map { AnalyzeAttachment(it.fileName, it.contentType, it.size.toLong(), it.url) },
    snapshots = m.messageSnapshots.map { s ->
        AnalyzeSnapshot(s.contentRaw, s.attachments.map { AnalyzeAttachment(it.fileName, it.contentType, it.size.toLong(), it.url) })
    },
    mentions = m.mentions.users.size.toLong(),
    roleMentions = distinctRoleMentions(m.contentRaw),
    joinedAt = m.member?.timeJoined?.toEpochSecond(),
)
