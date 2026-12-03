package net.polarsystems.polarbot.logging

import net.polarsystems.polarbot.scanner.EditTracker
import net.polarsystems.polarbot.scanner.isContentEdit
import net.polarsystems.polarbot.scanner.snowflakeUnixSecs

/*
 * Gateway events => LogEvents (Rust `gateway_log.rs` `map_event`, all levels). Everything in this
 * file is pure (raw payload parsing is in `RawGateway.kt`): small input types the JDA listener fills in, mapping functions, the early-drop rule. No JDA entity
 * is needed, so all of it is tested with fakes.
 *
 * Differences from the Rust shard loop that are forced by JDA (R4-2), also listed in the task report:
 *  - JDA keeps no message, member or voice cache (MemberCachePolicy.NONE, no VOICE_STATE flag), so the "before"
 *    snapshots twilight's cache gave Rust come from [MessageCache] (R4-1) and [GatewayState] (members and voice
 *    states, filled from the raw gateway events; bounded, memory only, the same data twilight cached). Roles, channels,
 *    the guild name, emojis and stickers likewise ([ServerState]).
 *  - Every event after level 6 is mapped from the raw gateway event of the same name (`routeRaw` in `RawGateway.kt`), which
 *    also gives the "other" events their name ("event GUILD_INTEGRATIONS_UPDATE") exactly as twilight's event kinds did.
 */

/** Lowest log level at which each kind of gateway event can produce anything (Rust `hint_level`). */
enum class GatewayHint(val level: Int) {
    /** Audit-log moderation and AutoMod. */
    MODERATION(4),
    MEMBER_JOIN_LEAVE(5),
    INVITE(5),
    MESSAGE_CHANGE(6),
    /** Role, channel, guild, emoji, sticker and webhook changes. */
    SERVER_CHANGE(7),
    MEMBER_UPDATE(8),
    VOICE(8),
    /** Reactions, threads and pins. */
    ACTIVITY(9),
    /** Messages, presence, typing, interactions and every other event. */
    EVERYTHING(10),
}

/**
 * True if an event is never posted and so needs no work (Rust `prepare`): the bot's own doing ([author]), a guild whose
 * cached settings ([target]; `null` = not cached, nothing is known) cannot post it, or it happened in the log channel.
 */
fun dropEarly(target: LogTarget?, min: GatewayHint, channel: Long?, author: Long?, bot: Long): Boolean {
    if (author == bot && target?.everythingActive != true) return true
    if (target == null) return false
    if (target.effectiveLevel < min.level) return true
    return target.channel != null && channel == target.channel
}

/** Keeps the events a guild at [level] posts (Rust `is_logged` per event). */
fun gate(level: Int, events: List<LogEvent>): List<LogEvent> = events.filter { isLogged(level, it) }

// --- level 5 ---

fun memberJoin(userId: Long): LogEvent = LogEvent.MemberJoin(userId, snowflakeUnixSecs(userId))

fun memberLeave(userId: Long): LogEvent = LogEvent.MemberLeave(userId)

fun inviteCreate(code: String, channelId: Long, inviterId: Long?, maxUses: Long, maxAgeSecs: Long): LogEvent =
    LogEvent.InviteCreate(code, channelId, inviterId, maxUses, maxAgeSecs)

fun inviteDelete(code: String, channelId: Long): LogEvent = LogEvent.InviteDelete(code, channelId)

// --- level 6 ---

/** A guild message as MESSAGE_UPDATE delivers it. [editedAt] is the edit timestamp in Unix seconds (`null`: never edited). */
data class MessageUpdateInput(
    val guildId: Long,
    val channelId: Long,
    val messageId: Long,
    val authorId: Long,
    val content: String,
    val editedAt: Long?,
    val attachmentNames: List<String>,
    /** Attachments, embeds, stickers and poll, for log-everything only. */
    val extras: MessageExtras = MessageExtras(),
    /** Authored by another bot or a webhook (not this bot). */
    val automated: Boolean = false,
)

fun messageDelete(channelId: Long, messageId: Long, before: CachedMessage?): LogEvent =
    LogEvent.MessageDelete(channelId, messageId, before?.authorId, before?.content)

fun messageBulkDelete(channelId: Long, count: Int): LogEvent = LogEvent.MessageBulkDelete(channelId, count.toLong())

/**
 * The edit, if the update changed the text ([isContentEdit], shared with the scanner): never without an edit timestamp
 * (a link preview, a pin); with a cached [before] the text must differ; without one the edit must be recent.
 * [now] is Unix seconds.
 */
fun messageEdit(m: MessageUpdateInput, before: CachedMessage?, now: Long): List<LogEvent> {
    val previous = before?.let { EditTracker.hash(it.content) }
    if (!isContentEdit(previous, EditTracker.hash(m.content), m.editedAt, now)) return emptyList()
    return listOf(LogEvent.MessageEdit(m.channelId, m.messageId, m.authorId, before?.content, m.content))
}

/** Log-everything form of an edit ([MessageEdit] becomes a [FullMessage]; anything else is kept). */
fun fullEdit(e: LogEvent, extras: MessageExtras): LogEvent =
    if (e is LogEvent.MessageEdit) LogEvent.FullMessage(true, e.channelId, e.messageId, e.authorId ?: 0L, e.after, e.before, extras) else e

/** Log-everything form of a new message. */
fun fullMessage(m: CachedMessage, extras: MessageExtras): LogEvent =
    LogEvent.FullMessage(false, m.channelId, m.id, m.authorId, m.content, null, extras)

/**
 * The `*_id` fields (and `id`) of a raw payload as (name, id), sorted by name, at most [RAW_IDS_MAX]; nothing else of the
 * payload is read, so no text can end up in the log.
 */
fun rawIds(d: net.dv8tion.jda.api.utils.data.DataObject): List<Pair<String, Long>> {
    val out = ArrayList<Pair<String, Long>>()
    for (k in d.keys().sorted()) {
        if (k != "id" && !k.endsWith("_id")) continue
        if (!RAW_KEY.matches(k)) continue
        val v = d.opt(k).orElse(null)
        val id = when (v) {
            is String -> v.toULongOrNull()?.toLong()
            is Number -> v.toLong()
            else -> null
        } ?: continue
        out += k to id
        if (out.size >= RAW_IDS_MAX) break
    }
    return out
}

const val RAW_IDS_MAX = 8
private val RAW_KEY = Regex("[a-z_]{1,32}")

/** Raw gateway types that are mapped elsewhere (or are connection state) and so never become a log-everything "event X". */
val RAW_NEVER_EXTRA: Set<String> = setOf(
    "READY", "RESUMED", "GUILD_CREATE", "GUILD_DELETE", "GUILD_MEMBERS_CHUNK", "GUILD_BAN_ADD", "GUILD_BAN_REMOVE",
    "MESSAGE_CREATE", "MESSAGE_UPDATE", "MESSAGE_DELETE", "MESSAGE_DELETE_BULK", "GUILD_MEMBER_ADD", "GUILD_MEMBER_REMOVE",
    "INVITE_CREATE", "INVITE_DELETE",
)

// --- level 8 ---

/** What is known of a member between events (twilight's member and user cache entries). */
data class MemberState(
    val nick: String?,
    /** The guild avatar hash. */
    val avatar: String?,
    val roles: List<Long>,
    val userName: String,
    val userAvatar: String?,
)

/** A GUILD_MEMBER_UPDATE (the member's new state). */
data class MemberUpdateInput(val guildId: Long, val userId: Long, val state: MemberState)

/** Nickname, role, avatar and username changes (Rust `member_update`); nothing without a [before]. */
fun memberUpdate(userId: Long, before: MemberState?, now: MemberState): List<LogEvent> {
    before ?: return emptyList() // nothing to compare with
    val out = ArrayList<LogEvent>()
    if (before.nick != now.nick) out += LogEvent.NicknameChange(userId, before.nick, now.nick)
    val oldRoles = before.roles.toSet()
    val newRoles = now.roles.toSet()
    val unsigned = Comparator<Long> { a, b -> java.lang.Long.compareUnsigned(a, b) }
    val added = now.roles.filter { it !in oldRoles }.sortedWith(unsigned)
    val removed = before.roles.filter { it !in newRoles }.sortedWith(unsigned)
    if (added.isNotEmpty() || removed.isNotEmpty()) out += LogEvent.MemberRoles(userId, added, removed)
    if (before.avatar != now.avatar || before.userAvatar != now.userAvatar) out += LogEvent.AvatarChange(userId)
    if (before.userName != now.userName) out += LogEvent.UsernameChange(userId, before.userName, now.userName)
    return out
}

/** A user's voice state: the channel and whether they are muted / deafened (server or self). */
data class VoiceState(val channel: Long, val muted: Boolean, val deafened: Boolean)

/** A VOICE_STATE_UPDATE; [state] is `null` when the user is in no channel now. */
data class VoiceUpdateInput(val guildId: Long, val userId: Long, val state: VoiceState?)

/** Join, leave, move, mute, deafen (Rust `voice_update`); streaming, video and suppress are not logged. */
fun voiceUpdate(userId: Long, before: VoiceState?, now: VoiceState?): LogEvent? {
    fun event(change: VoiceChange, channel: Long?, from: Long? = null) = LogEvent.Voice(userId, change, channel, from)
    return when {
        before == null && now == null -> null
        before == null -> event(VoiceChange.JOIN, now!!.channel)
        now == null -> event(VoiceChange.LEAVE, before.channel)
        before.channel != now.channel -> event(VoiceChange.MOVE, now.channel, before.channel)
        before.deafened != now.deafened -> event(if (now.deafened) VoiceChange.DEAFEN else VoiceChange.UNDEAFEN, now.channel)
        before.muted != now.muted -> event(if (now.muted) VoiceChange.MUTE else VoiceChange.UNMUTE, now.channel)
        else -> null
    }
}

// --- level 4 ---

/** Audit-log action types the log reads (Discord `audit_log_event`). */
const val AUDIT_MEMBER_KICK = 20
const val AUDIT_MEMBER_BAN_ADD = 22
const val AUDIT_MEMBER_BAN_REMOVE = 23
const val AUDIT_MEMBER_UPDATE = 24

/** A `communication_disabled_until` change of an audit-log entry; `until == null`: the timeout was removed. Unix seconds. */
data class TimeoutChange(val until: Long?)

/** What the log reads of a `GUILD_AUDIT_LOG_ENTRY_CREATE`: [timeoutChange] is set when the entry changes the timeout. */
data class AuditEntryInput(
    val actionType: Int,
    val targetId: Long?,
    val moderatorId: Long?,
    val reason: String?,
    val timeoutChange: TimeoutChange?,
)

/**
 * Discord-native moderation from the audit log: bans, unbans, kicks and timeouts (Rust `audit_event`). Bans are logged
 * from here only, once; the `GUILD_BAN_ADD` / `GUILD_BAN_REMOVE` gateway events are not mapped, as in Rust. A member
 * update that does not change the timeout (a nickname, say) is not moderation.
 */
fun auditEvent(a: AuditEntryInput): LogEvent? {
    val user = a.targetId ?: return null
    return when (a.actionType) {
        AUDIT_MEMBER_BAN_ADD -> LogEvent.BanAdd(user, a.moderatorId, a.reason)
        AUDIT_MEMBER_BAN_REMOVE -> LogEvent.BanRemove(user, a.moderatorId)
        AUDIT_MEMBER_KICK -> LogEvent.NativeKick(user, a.moderatorId, a.reason)
        AUDIT_MEMBER_UPDATE -> a.timeoutChange?.let { LogEvent.NativeTimeout(user, a.moderatorId, it.until, a.reason) }
        else -> null
    }
}

/** The AutoMod action type as Rust printed it (`{:?}` of twilight's `AutoModerationActionType`). */
fun autoModActionName(type: Int): String = when (type) {
    1 -> "BlockMessage"
    2 -> "SendAlertMessage"
    3 -> "Timeout"
    4 -> "BlockMemberInteraction"
    else -> "Unknown($type)"
}

fun autoModExecution(userId: Long, channelId: Long?, ruleId: Long, actionType: Int, matchedContent: String?): LogEvent =
    LogEvent.AutoModExecution(userId, channelId, ruleId, autoModActionName(actionType), matchedContent?.takeIf { it.isNotEmpty() })

// --- level 7 ---

/** The role fields whose change is logged (position is left out: a reorder updates every role below). */
data class RoleState(
    val name: String,
    /** Primary/secondary/tertiary colour, one string so it compares as a unit. */
    val colors: String,
    val permissions: String,
    val hoist: Boolean,
    val mentionable: Boolean,
    val icon: String?,
    val unicodeEmoji: String?,
)

/** The channel fields whose change is logged (position is left out). */
data class ChannelState(
    val name: String?,
    val topic: String?,
    val nsfw: Boolean,
    val slowmode: Int,
    /** The permission overwrites, in order, as one string. */
    val overwrites: String,
    val parent: Long?,
    /** Bitrate and user limit as one string. */
    val voice: String,
)

private fun change(obj: GuildObject, change: ChangeKind, id: Long?, name: String?, detail: String? = null): LogEvent =
    LogEvent.GuildObjectChange(obj, change, id, name, detail)

/** Names of the role fields that changed (Rust `role_diff`). */
fun roleDiff(old: RoleState, now: RoleState): List<String> = buildList {
    if (old.name != now.name) add("name")
    if (old.colors != now.colors) add("color")
    if (old.permissions != now.permissions) add("permissions")
    if (old.hoist != now.hoist) add("hoist")
    if (old.mentionable != now.mentionable) add("mentionable")
    if (old.icon != now.icon || old.unicodeEmoji != now.unicodeEmoji) add("icon")
}

/** Names of the channel fields that changed (Rust `channel_diff`). */
fun channelDiff(old: ChannelState, now: ChannelState): List<String> = buildList {
    if (old.name != now.name) add("name")
    if (old.topic != now.topic) add("topic")
    if (old.nsfw != now.nsfw) add("nsfw")
    if (old.slowmode != now.slowmode) add("slowmode")
    if (old.overwrites != now.overwrites) add("permissions")
    if (old.parent != now.parent) add("category")
    if (old.voice != now.voice) add("voice settings")
}

fun roleCreate(id: Long, now: RoleState): LogEvent = change(GuildObject.ROLE, ChangeKind.CREATE, id, now.name)

/** A role update; nothing when only the position moved. Without a [before] one generic update. */
fun roleUpdate(id: Long, now: RoleState, before: RoleState?): List<LogEvent> {
    val detail = if (before != null) {
        val d = roleDiff(before, now)
        if (d.isEmpty()) return emptyList()
        d.joinToString(", ")
    } else {
        null
    }
    return listOf(change(GuildObject.ROLE, ChangeKind.UPDATE, id, now.name, detail))
}

fun roleDelete(id: Long, before: RoleState?): LogEvent = change(GuildObject.ROLE, ChangeKind.DELETE, id, before?.name)

fun channelCreate(id: Long, now: ChannelState): LogEvent = change(GuildObject.CHANNEL, ChangeKind.CREATE, id, now.name)

fun channelDelete(id: Long, now: ChannelState): LogEvent = change(GuildObject.CHANNEL, ChangeKind.DELETE, id, now.name)

/** A channel update; nothing when only the position moved. Without a [before] one generic update. */
fun channelUpdate(id: Long, now: ChannelState, before: ChannelState?): List<LogEvent> {
    val detail = if (before != null) {
        val d = channelDiff(before, now)
        if (d.isEmpty()) return emptyList()
        d.joinToString(", ")
    } else {
        null
    }
    return listOf(change(GuildObject.CHANNEL, ChangeKind.UPDATE, id, now.name, detail))
}

/** `GUILD_UPDATE`: always one event; the detail names the old name when it changed. */
fun guildUpdate(name: String, before: String?): LogEvent =
    change(GuildObject.GUILD, ChangeKind.UPDATE, null, name, if (before != null && before != name) "name: $before" else null)

/**
 * Emoji or sticker changes from the remembered list ([before], in the order it arrived; `null` or empty = unknown) to
 * [now]. Without a list, one generic update (Rust `items_diff`): creates and renames in the new order, then deletes.
 */
fun itemsDiff(kind: GuildObject, before: Map<Long, String>?, now: List<Pair<Long, String>>): List<LogEvent> {
    if (before.isNullOrEmpty()) return listOf(change(kind, ChangeKind.UPDATE, null, null))
    val out = ArrayList<LogEvent>()
    for ((id, name) in now) {
        val old = before[id]
        when {
            old == null -> out += change(kind, ChangeKind.CREATE, id, name)
            old != name -> out += change(kind, ChangeKind.UPDATE, id, name, "name: $old")
        }
    }
    val kept = now.mapTo(HashSet()) { it.first }
    for ((id, name) in before) if (id !in kept) out += change(kind, ChangeKind.DELETE, id, name)
    return out
}

fun webhooksUpdate(channelId: Long): LogEvent =
    change(GuildObject.WEBHOOK, ChangeKind.UPDATE, null, null, "in #${java.lang.Long.toUnsignedString(channelId)}")

// --- level 9 ---

/** The reaction's label: a custom emoji's name (its id when nameless), a Unicode emoji's characters. */
fun emojiLabel(id: Long?, name: String?): String? = if (id != null) name ?: java.lang.Long.toUnsignedString(id) else name

fun reaction(channelId: Long, messageId: Long, userId: Long, emoji: String, emojiId: Long?, added: Boolean): LogEvent =
    LogEvent.Reaction(channelId, messageId, userId, emoji, emojiId, added)

fun threadChange(threadId: Long, parentId: Long?, change: ChangeKind, name: String?): LogEvent =
    LogEvent.ThreadChange(threadId, parentId, change, name)

// --- level 10 ---

fun messageCreate(m: CachedMessage, attachmentUrls: List<String>): LogEvent =
    LogEvent.MessageCreate(m.channelId, m.id, m.authorId, m.content, attachmentUrls)

/** Presence status words twilight knows; anything else is not a presence update it would have delivered. */
val PRESENCE_STATUSES: Set<String> = setOf("dnd", "idle", "invisible", "offline", "online")

/** [activity] is the first activity's text: a custom status keeps it in `state`, others in `name`. */
fun presence(userId: Long, status: String, activity: String?): LogEvent = LogEvent.Presence(userId, status, activity)

/** The `custom_id` prefix of a component or modal; never its state (Rust `custom_id_prefix`). */
fun customIdPrefix(customId: String): String = customId.substringBefore(':')

/**
 * Gateway events with a guild that Rust logs as "event X" at level 10 because nothing maps them: every guild event of
 * twilight's `Event` that `map_event` has no arm for and `hint_level` does not exclude.
 */
val OTHER_GATEWAY_EVENTS: Set<String> = setOf(
    "APPLICATION_COMMAND_PERMISSIONS_UPDATE",
    "AUTO_MODERATION_RULE_CREATE", "AUTO_MODERATION_RULE_UPDATE", "AUTO_MODERATION_RULE_DELETE",
    "GUILD_INTEGRATIONS_UPDATE", "INTEGRATION_CREATE", "INTEGRATION_UPDATE", "INTEGRATION_DELETE",
    "GUILD_SCHEDULED_EVENT_CREATE", "GUILD_SCHEDULED_EVENT_UPDATE", "GUILD_SCHEDULED_EVENT_DELETE",
    "GUILD_SCHEDULED_EVENT_USER_ADD", "GUILD_SCHEDULED_EVENT_USER_REMOVE",
    "MESSAGE_POLL_VOTE_ADD", "MESSAGE_POLL_VOTE_REMOVE",
    "MESSAGE_REACTION_REMOVE_ALL", "MESSAGE_REACTION_REMOVE_EMOJI",
    "STAGE_INSTANCE_CREATE", "STAGE_INSTANCE_UPDATE", "STAGE_INSTANCE_DELETE",
    "THREAD_LIST_SYNC", "THREAD_MEMBER_UPDATE", "THREAD_MEMBERS_UPDATE",
    "VOICE_SERVER_UPDATE",
)

fun gatewayEvent(kind: String): LogEvent = LogEvent.Gateway(kind)

/**
 * The lowest log level at which a raw gateway event type can produce anything; `null` for types never logged (Rust
 * `hint_level`): `GUILD_CREATE` / `GUILD_DELETE` (connection state), `GUILD_BAN_ADD` / `GUILD_BAN_REMOVE` (bans come
 * from the audit log), member chunks and everything without a guild.
 */
fun rawHint(type: String): GatewayHint? = when (type) {
    "GUILD_AUDIT_LOG_ENTRY_CREATE", "AUTO_MODERATION_ACTION_EXECUTION" -> GatewayHint.MODERATION
    "GUILD_MEMBER_ADD", "GUILD_MEMBER_REMOVE", "INVITE_CREATE", "INVITE_DELETE" -> GatewayHint.MEMBER_JOIN_LEAVE
    "MESSAGE_DELETE", "MESSAGE_DELETE_BULK", "MESSAGE_UPDATE" -> GatewayHint.MESSAGE_CHANGE
    "GUILD_ROLE_CREATE", "GUILD_ROLE_UPDATE", "GUILD_ROLE_DELETE", "CHANNEL_CREATE", "CHANNEL_UPDATE", "CHANNEL_DELETE",
    "GUILD_UPDATE", "GUILD_EMOJIS_UPDATE", "GUILD_STICKERS_UPDATE", "WEBHOOKS_UPDATE" -> GatewayHint.SERVER_CHANGE
    "GUILD_MEMBER_UPDATE", "VOICE_STATE_UPDATE" -> GatewayHint.MEMBER_UPDATE
    "MESSAGE_REACTION_ADD", "MESSAGE_REACTION_REMOVE", "THREAD_CREATE", "THREAD_UPDATE", "THREAD_DELETE",
    "CHANNEL_PINS_UPDATE" -> GatewayHint.ACTIVITY
    "MESSAGE_CREATE", "PRESENCE_UPDATE", "TYPING_START", "INTERACTION_CREATE" -> GatewayHint.EVERYTHING
    else -> if (type in OTHER_GATEWAY_EVENTS) GatewayHint.EVERYTHING else null
}

/** Most objects (roles, channels, emojis, stickers) remembered over all guilds; a JVM-side bound (a guild has at most about 1500). */
const val SERVER_STATE_MAX_OBJECTS = 100_000

/** One guild's remembered roles, channels, name, emojis and stickers. */
private class GuildServer {
    val roles = HashMap<Long, RoleState>()
    val channels = HashMap<Long, ChannelState>()
    var name: String? = null

    /** Id -> name in the order of the last list; `null`: never seen. */
    var emojis: Map<Long, String>? = null
    var stickers: Map<Long, String>? = null
    val size: Int get() = roles.size + channels.size + (emojis?.size ?: 0) + (stickers?.size ?: 0)
}

/** Everything of a `GUILD_CREATE` the server-change "before" state starts from. */
class ServerSeed(
    val name: String?,
    val roles: Map<Long, RoleState>,
    val channels: Map<Long, ChannelState>,
    val emojis: List<Pair<Long, String>>,
    val stickers: List<Pair<Long, String>>,
)

/**
 * The role, channel, guild name, emoji and sticker "before" snapshots (R4-2: twilight's cache gave Rust these; the raw
 * events arrive after JDA has applied them, so JDA's own entities cannot give the old value). Filled from `GUILD_CREATE`
 * and the change events themselves; bounded by [maxObjects] over all guilds (the least recently updated guild is
 * forgotten whole: its next change is then logged without detail, as Rust for an uncached object). Memory only.
 */
class ServerState(private val maxObjects: Int = SERVER_STATE_MAX_OBJECTS) {
    private val lock = Any()
    private val guilds = LinkedHashMap<Long, GuildServer>(16, 0.75f, true)
    private var total = 0

    private inline fun <T> edit(guild: Long, block: (GuildServer) -> T): T = synchronized(lock) {
        val g = guilds.getOrPut(guild) { GuildServer() }
        val before = g.size
        val result = block(g)
        total += g.size - before
        evict(guild)
        result
    }

    /** Drops the least recently used guilds (never [keep]) until the bound holds. */
    private fun evict(keep: Long) {
        val it = guilds.entries.iterator()
        while (total > maxObjects && it.hasNext()) {
            val (id, g) = it.next()
            if (id == keep) continue
            total -= g.size
            it.remove()
        }
    }

    /** Replaces everything known of the guild with a fresh `GUILD_CREATE`. */
    fun seed(guild: Long, s: ServerSeed) = synchronized(lock) {
        guilds.remove(guild)?.let { total -= it.size }
        edit(guild) { g ->
            g.name = s.name
            g.roles.putAll(s.roles)
            g.channels.putAll(s.channels)
            g.emojis = s.emojis.toMap(LinkedHashMap())
            g.stickers = s.stickers.toMap(LinkedHashMap())
        }
    }

    /** Remembers the role (`null` forgets it) and returns the previous state. */
    fun swapRole(guild: Long, id: Long, now: RoleState?): RoleState? = edit(guild) { g -> if (now == null) g.roles.remove(id) else g.roles.put(id, now) }

    fun swapChannel(guild: Long, id: Long, now: ChannelState?): ChannelState? =
        edit(guild) { g -> if (now == null) g.channels.remove(id) else g.channels.put(id, now) }

    fun swapName(guild: Long, now: String): String? = edit(guild) { g -> g.name.also { g.name = now } }

    fun swapEmojis(guild: Long, now: List<Pair<Long, String>>): Map<Long, String>? =
        edit(guild) { g -> g.emojis.also { g.emojis = now.toMap(LinkedHashMap()) } }

    fun swapStickers(guild: Long, now: List<Pair<Long, String>>): Map<Long, String>? =
        edit(guild) { g -> g.stickers.also { g.stickers = now.toMap(LinkedHashMap()) } }

    fun removeGuild(guild: Long) = synchronized(lock) { guilds.remove(guild)?.let { total -= it.size } }

    val objectCount: Int get() = synchronized(lock) { total }
    val guildCount: Int get() = synchronized(lock) { guilds.size }
}


/** Most member and voice entries remembered each, least recently updated evicted first (a JVM-side bound; Rust's cache was bounded by the guilds' sizes). */
const val GATEWAY_STATE_MAX = 50_000

private data class GuildUser(val guild: Long, val user: Long)

/** A bounded map; the least recently updated entry is evicted first. */
private class BoundedStore<V>(private val max: Int) {
    private val lock = Any()
    private val map = object : LinkedHashMap<GuildUser, V>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<GuildUser, V>) = size > max
    }

    /** Replaces the value and returns the previous one; a stored key becomes the newest (least recently updated goes first). */
    fun swap(k: GuildUser, v: V?): V? = synchronized(lock) {
        val old = map.remove(k)
        if (v != null) map[k] = v
        old
    }
    fun get(k: GuildUser): V? = synchronized(lock) { map[k] }
    fun removeGuild(guild: Long) = synchronized(lock) { map.keys.removeIf { it.guild == guild } }
    val size: Int get() = synchronized(lock) { map.size }
}

/**
 * The member and voice "before" snapshots (R4-2: twilight's cache gave Rust these; JDA has none under
 * `MemberCachePolicy.NONE`). Filled from the raw `GUILD_MEMBER_UPDATE`, join, `VOICE_STATE_UPDATE` and `GUILD_CREATE`
 * events; a user the bot has not seen yet has no "before", so their first member update logs nothing, as in Rust.
 */
class GatewayState(max: Int = GATEWAY_STATE_MAX) {
    private val members = BoundedStore<MemberState>(max)
    private val voice = BoundedStore<VoiceState>(max)

    /** Roles, channels, guild names, emojis and stickers (level 7). */
    val server = ServerState()

    /** Remembers the member's new state and returns the previous one. */
    fun swapMember(guild: Long, user: Long, now: MemberState?): MemberState? = members.swap(GuildUser(guild, user), now)

    /** Remembers the voice state (`null` = in no channel) and returns the previous one. */
    fun swapVoice(guild: Long, user: Long, now: VoiceState?): VoiceState? = voice.swap(GuildUser(guild, user), now)

    /** Forgets the guild's voice states only (before `GUILD_CREATE` seeds them anew). */
    fun clearVoice(guild: Long) = voice.removeGuild(guild)

    fun removeGuild(guild: Long) {
        members.removeGuild(guild)
        voice.removeGuild(guild)
        server.removeGuild(guild)
    }

    val memberCount: Int get() = members.size
    val voiceCount: Int get() = voice.size
}
