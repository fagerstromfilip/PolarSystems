package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.attribute.ISlowmodeChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.Request
import net.dv8tion.jda.api.requests.Response
import net.dv8tion.jda.api.requests.Route
import net.dv8tion.jda.api.utils.data.DataArray
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.internal.requests.RestActionImpl
import net.dv8tion.jda.internal.requests.restaction.AuditableRestActionImpl
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.commands.GuildCx
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.logging.isModActionLogged
import net.polarsystems.polarbot.permissions.effectivePermissions
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.util.function.BiFunction

/**
 * `/purge` and `/slowmode` (0.5.0, decisions D1 and D3): level (Mod) -> the bot's channel permissions -> Discord call with
 * audit reason -> modlog embed. There is no target member, so no hierarchy step; and `mod_actions` has no kind for
 * these, so nothing is stored: the modlog embed (log level 2) is the record, like a card in the log channel.
 */
private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.moderation.Channels")

const val PURGE_AMOUNT_MAX = 100
const val SLOWMODE_MAX_SECONDS = 21_600

/** Most messages one `/purge` looks at while searching for matches. */
const val PURGE_SCAN_MAX = 500

private const val PAGE = 100
private const val DISCORD_EPOCH_MS = 1_420_070_400_000L

/** Bulk delete refuses messages older than 14 days; a minute of margin covers the request's travel time. */
private const val BULK_MAX_AGE_MS = 14L * 24 * 3600 * 1000 - 60_000

/** A message as `/purge` needs it. */
data class ChannelMessage(val id: Long, val authorId: Long, val authorIsBot: Boolean, val content: String, val pinned: Boolean)

/** What the bot and the invoker may do in a channel; [thread] channels need Manage Threads instead of Manage Channel. */
data class ChannelAccess(
    val botPermissions: Set<Permission>,
    val actorCanView: Boolean,
    val thread: Boolean,
    /** Whether the channel type has a slowmode (announcement channels do not). */
    val supportsSlowmode: Boolean = true,
)

/** Every Discord call `/purge` and `/slowmode` make. [JdaChannelGateway] is the real one; tests use a fake. Failures are mapped [ModException]s. */
interface ChannelGateway {
    val actor: ModActor

    /** `null` when the bot cannot see the channel at all. */
    suspend fun access(channelId: Long): ChannelAccess?

    /** Up to [limit] (1..100) messages older than [before] (newest page when `null`), newest first. */
    suspend fun messagesBefore(channelId: Long, before: Long?, limit: Int): List<ChannelMessage>

    /** Bulk delete of 2..100 messages, none older than 14 days. */
    suspend fun bulkDelete(channelId: Long, ids: List<Long>, auditReason: String)

    /** Deletes one message; `false` when it was already gone (404: not an error, but not a deletion of ours either). */
    suspend fun deleteMessage(channelId: Long, messageId: Long, auditReason: String): Boolean

    suspend fun setSlowmode(channelId: Long, seconds: Int, auditReason: String)

    suspend fun postModlog(channelId: Long, embed: MessageEmbed)
}

/** Creation time of a snowflake in epoch milliseconds. */
fun snowflakeMillis(id: Long): Long = (id ushr 22) + DISCORD_EPOCH_MS

/** Whether bulk delete would refuse [id]. */
fun tooOldForBulk(id: Long, nowMs: Long): Boolean = nowMs - snowflakeMillis(id) >= BULK_MAX_AGE_MS

/** `/purge` filters; all that are set must match. [contains] matches case-insensitively. */
data class PurgeFilter(val user: Long?, val contains: String?, val botsOnly: Boolean) {
    fun matches(m: ChannelMessage): Boolean =
        (user == null || m.authorId == user) &&
            (!botsOnly || m.authorIsBot) &&
            (contains == null || m.content.contains(contains, ignoreCase = true))
}

/** What a purge did. */
data class PurgeOutcome(val deleted: Int, val skippedPinned: Int, val skippedOld: Int, val scanned: Int)

internal suspend fun requireMod(deps: ModDeps, guildId: Long, actor: ModActor) {
    val (level, _) = callerLevelFor(deps.roles, guildId, actor.permissions, actor.roles)
    checkLevel(level)
}

internal fun postInBackground(deps: ModDeps, gateway: ChannelGateway, settings: GuildSettings, embed: MessageEmbed) =
    postInBackground(deps, settings, embed, gateway::postModlog)

/** Posts [embed] to the guild's log channel in the background when one is set and the log level covers moderator actions; failures are only logged. */
internal fun postInBackground(deps: ModDeps, settings: GuildSettings, embed: MessageEmbed, post: suspend (Long, MessageEmbed) -> Unit) {
    val channel = settings.logChannelId ?: return
    if (!isModActionLogged(settings.effectiveLogLevel)) return
    deps.background.launch {
        try {
            post(channel, embed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to post modlog entry guild={} channel={}", settings.guildId, channel, e)
        }
    }
}

private fun purgeEmbed(tr: Translator, loc: Locale, actor: ModActor, channelId: Long, filter: PurgeFilter, o: PurgeOutcome): MessageEmbed {
    fun t(key: String) = tr.t(loc, key)
    val filters = buildList {
        filter.user?.let { add("<@$it>") }
        filter.contains?.let { add(inlineCode(it, 100)) }
        if (filter.botsOnly) add(t("modlog-purge-bots"))
    }.joinToString(", ").ifEmpty { t("modlog-purge-no-filter") }
    return EmbedBuilder()
        .setTitle(t("modlog-title-purge"))
        .setColor(0xFB8C00)
        .addField(t("modlog-field-moderator"), "<@${actor.userId}>", true)
        .addField(t("modlog-field-channel"), "<#$channelId>", true)
        .addField(t("modlog-field-deleted"), o.deleted.toString(), true)
        .addField(t("modlog-field-filters"), fitUtf16(filters, EMBED_FIELD_MAX), false)
        .addField(t("modlog-field-skipped"), tr.t(loc, "modlog-purge-skipped", mapOf("pinned" to o.skippedPinned, "old" to o.skippedOld)), false)
        .setTimestamp(Instant.now())
        .build()
}

private fun slowmodeEmbed(tr: Translator, loc: Locale, actor: ModActor, channelId: Long, seconds: Int): MessageEmbed {
    fun t(key: String) = tr.t(loc, key)
    return EmbedBuilder()
        .setTitle(t("modlog-title-slowmode"))
        .setColor(0xFDD835)
        .addField(t("modlog-field-moderator"), "<@${actor.userId}>", true)
        .addField(t("modlog-field-channel"), "<#$channelId>", true)
        .addField(t("modlog-field-slowmode"), if (seconds == 0) t("slowmode-off-value") else formatDuration(Duration.ofSeconds(seconds.toLong()), loc, tr), true)
        .setTimestamp(Instant.now())
        .build()
}

private fun purgeAudit(actor: ModActor, amount: Int, filter: PurgeFilter): String {
    val parts = buildList {
        add("purge $amount")
        filter.user?.let { add("user $it") }
        if (filter.botsOnly) add("bots")
        if (filter.contains != null) add("containing text")
    }
    return auditReason(actor.name, parts.joinToString(", "))
}

/**
 * Level -> bot permissions (Manage Messages, Read Message History) -> scan the newest [PURGE_SCAN_MAX] messages for up to
 * [amount] matches (pinned ones and those too old for bulk delete are skipped and counted) -> delete with an
 * audit reason -> modlog embed when something was deleted.
 */
suspend fun executePurge(
    deps: ModDeps,
    gateway: ChannelGateway,
    settings: GuildSettings,
    channelId: Long,
    amount: Int,
    filter: PurgeFilter,
    nowMs: Long = System.currentTimeMillis(),
): PurgeOutcome {
    val actor = gateway.actor
    requireMod(deps, settings.guildId, actor)
    if (amount !in 1..PURGE_AMOUNT_MAX) throw ModException.Discord("purge amount $amount out of range")
    val access = gateway.access(channelId)
    if (access == null || !access.actorCanView ||
        !access.botPermissions.containsAll(listOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_MANAGE, Permission.MESSAGE_HISTORY))
    ) throw ModException("err-purge-bot-permissions")

    val picked = ArrayList<Long>()
    var skippedPinned = 0
    var skippedOld = 0
    var scanned = 0
    var before: Long? = null
    // Newest first, so everything after the first too-old message is older still: finish that page's count, then stop.
    var reachedOld = false
    scan@ while (scanned < PURGE_SCAN_MAX && picked.size < amount && !reachedOld) {
        val want = minOf(PAGE, PURGE_SCAN_MAX - scanned)
        val page = gateway.messagesBefore(channelId, before, want)
        for (m in page) {
            if (picked.size >= amount) break@scan
            scanned++
            before = m.id
            if (!filter.matches(m)) continue
            if (m.pinned) {
                skippedPinned++
            } else if (tooOldForBulk(m.id, nowMs)) {
                skippedOld++
                reachedOld = true
            } else {
                picked += m.id
            }
        }
        if (page.size < want) break@scan
    }
    // At most `amount` (<= 100) ids, so one request; a single message uses the single delete route (bulk needs two).
    val audit = purgeAudit(actor, amount, filter)
    val deleted = when (picked.size) {
        0 -> 0
        1 -> if (gateway.deleteMessage(channelId, picked[0], audit)) 1 else 0
        else -> {
            gateway.bulkDelete(channelId, picked, audit)
            picked.size
        }
    }
    val outcome = PurgeOutcome(deleted, skippedPinned, skippedOld, scanned)
    log.info(
        "purge guild={} user={} channel={} deleted={} skipped_pinned={} skipped_old={} scanned={}",
        settings.guildId, actor.userId, channelId, deleted, skippedPinned, skippedOld, scanned,
    )
    if (deleted > 0) postInBackground(deps, gateway, settings, purgeEmbed(deps.tr, settings.locale, actor, channelId, filter, outcome))
    return outcome
}

/** Level -> the bot's Manage Channel (Manage Threads in a thread) -> PATCH `rate_limit_per_user` with audit reason -> modlog embed. */
suspend fun executeSlowmode(deps: ModDeps, gateway: ChannelGateway, settings: GuildSettings, channelId: Long, seconds: Int) {
    val actor = gateway.actor
    requireMod(deps, settings.guildId, actor)
    if (seconds !in 0..SLOWMODE_MAX_SECONDS) throw ModException("err-slowmode-range", mapOf("max" to SLOWMODE_MAX_SECONDS.toString()))
    val access = gateway.access(channelId)
    if (access != null && !access.supportsSlowmode) throw ModException("err-slowmode-unsupported")
    val needed = if (access?.thread == true) Permission.MANAGE_THREADS else Permission.MANAGE_CHANNEL
    if (access == null || !access.actorCanView || !access.botPermissions.containsAll(listOf(Permission.VIEW_CHANNEL, needed))) {
        throw ModException("err-slowmode-bot-permissions", mapOf("permission" to needed.getName()))
    }
    gateway.setSlowmode(channelId, seconds, auditReason(actor.name, "slowmode ${if (seconds == 0) "off" else "${seconds}s"}"))
    log.info("slowmode guild={} user={} channel={} seconds={}", settings.guildId, actor.userId, channelId, seconds)
    postInBackground(deps, gateway, settings, slowmodeEmbed(deps.tr, settings.locale, actor, channelId, seconds))
}

/** The purge confirmation for the moderator. */
fun purgeReply(tr: Translator, loc: Locale, o: PurgeOutcome): String {
    val args = mapOf("deleted" to o.deleted, "pinned" to o.skippedPinned, "old" to o.skippedOld, "scanned" to o.scanned)
    val sb = StringBuilder(tr.t(loc, if (o.deleted == 0) "purge-none" else "purge-done", args))
    if (o.skippedPinned > 0) sb.append('\n').append(tr.t(loc, "purge-skipped-pinned", args))
    if (o.skippedOld > 0) sb.append('\n').append(tr.t(loc, "purge-skipped-old", args))
    return sb.toString()
}

fun slowmodeReply(tr: Translator, loc: Locale, channelId: Long, seconds: Int): String =
    if (seconds == 0) tr.t(loc, "slowmode-off", mapOf("channel" to "<#$channelId>"))
    else tr.t(loc, "slowmode-set", mapOf("channel" to "<#$channelId>", "duration" to formatDuration(Duration.ofSeconds(seconds.toLong()), loc, tr)))

private val GET_MESSAGES = Route.get("channels/{channel_id}/messages")
private val DELETE_MESSAGE = Route.delete("channels/{channel_id}/messages/{message_id}")
private val BULK_DELETE = Route.post("channels/{channel_id}/messages/bulk-delete")
private val PATCH_CHANNEL = Route.patch("channels/{channel_id}")

/** The JDA implementation for the member who ran the command in [guild]. */
class JdaChannelGateway(private val jda: JDA, private val guild: Guild, private val member: Member) : ChannelGateway {
    override val actor: ModActor = ModActor(member.idLong, member.user.name, member.roles.map { it.idLong }, effectivePermissions(member))

    override suspend fun access(channelId: Long): ChannelAccess? {
        val channel = guild.getGuildChannelById(channelId) ?: guild.getThreadChannelById(channelId) ?: return null
        return channelAccess(channel)
    }

    private fun channelAccess(channel: GuildChannel): ChannelAccess = ChannelAccess(
        botPermissions = guild.selfMember.getPermissions(channel),
        actorCanView = member.hasPermission(channel, Permission.VIEW_CHANNEL),
        thread = channel is ThreadChannel,
        supportsSlowmode = channel is ISlowmodeChannel,
    )

    override suspend fun messagesBefore(channelId: Long, before: Long?, limit: Int): List<ChannelMessage> = mapDiscord {
        val params = buildList { add("limit"); add(limit.toString()); if (before != null) { add("before"); add(before.toString()) } }
        val array = RestActionImpl<DataArray>(
            jda, GET_MESSAGES.compile(channelId.toString()).withQueryParams(*params.toTypedArray()),
            BiFunction { response, _ -> response.getArray() },
        ).submit().await()
        List(array.length()) {
            val m = array.getObject(it)
            val author = m.getObject("author")
            ChannelMessage(m.getUnsignedLong("id"), author.getUnsignedLong("id"), author.getBoolean("bot", false), m.getString("content", ""), m.getBoolean("pinned", false))
        }
    }

    override suspend fun bulkDelete(channelId: Long, ids: List<Long>, auditReason: String) = mapDiscord {
        AuditableRestActionImpl(
            jda, BULK_DELETE.compile(channelId.toString()), DataObject.empty().put("messages", ids.map { it.toString() }),
            BiFunction<Response, Request<Unit>, Unit> { _, _ -> },
        ).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun deleteMessage(channelId: Long, messageId: Long, auditReason: String): Boolean = mapDiscord {
        try {
            AuditableRestActionImpl(
                jda, DELETE_MESSAGE.compile(channelId.toString(), messageId.toString()),
                BiFunction<Response, Request<Unit>, Unit> { _, _ -> },
            ).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
            true
        } catch (e: ErrorResponseException) {
            if (e.response.code != 404) throw e
            false
        }
    }

    override suspend fun setSlowmode(channelId: Long, seconds: Int, auditReason: String) = mapDiscord {
        AuditableRestActionImpl(
            jda, PATCH_CHANNEL.compile(channelId.toString()), DataObject.empty().put("rate_limit_per_user", seconds),
            BiFunction<Response, Request<Unit>, Unit> { _, _ -> },
        ).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        Unit
    }

    override suspend fun postModlog(channelId: Long, embed: MessageEmbed) {
        val channel = jda.getChannelById(MessageChannel::class.java, channelId)
            ?: throw IllegalStateException("log channel $channelId is not visible to the bot")
        channel.sendMessageEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
    }
}

/** [executePurge] for the member who ran [cx]. */
suspend fun runPurge(app: App, cx: GuildCx, channelId: Long, amount: Int, filter: PurgeFilter): PurgeOutcome =
    executePurge(ModDeps(app.roles, app.modLog, app.tr, app.background), JdaChannelGateway(app.jda, cx.guild, cx.member), cx.settings, channelId, amount, filter)

/** [executeSlowmode] for the member who ran [cx]. */
suspend fun runSlowmode(app: App, cx: GuildCx, channelId: Long, seconds: Int) =
    executeSlowmode(ModDeps(app.roles, app.modLog, app.tr, app.background), JdaChannelGateway(app.jda, cx.guild, cx.member), cx.settings, channelId, seconds)
