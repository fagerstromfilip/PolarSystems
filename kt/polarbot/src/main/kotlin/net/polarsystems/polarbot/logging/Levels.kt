package net.polarsystems.polarbot.logging

import net.polarsystems.polarbot.db.MAX_LOG_LEVEL

/*
 * Log events and the level table (Rust `logging/levels.rs`). [LogEvent] is the contract between the JDA event mapping
 * and the dispatcher (what happened) and `Format.kt` (how it looks).
 *
 * | Level | Adds |
 * |---|---|
 * | 0 | nothing |
 * | 1 | scanner punishments ([LogEvent.ScannerAction]) |
 * | 2 | moderation done through the bot ([LogEvent.BotModeration]) |
 * | 3 | flagged messages, score >= log threshold ([LogEvent.MessageFlagged]) |
 * | 4 | Discord-native moderation: ban add/remove, timeouts and kicks from the audit log, AutoMod |
 * | 5 | member join/leave, invite create/delete/use |
 * | 6 | message delete (incl. bulk) and edit, before/after from the cache |
 * | 7 | role/channel/guild/emoji/sticker/webhook changes |
 * | 8 | nickname, avatar, username, voice join/leave/move/mute/deafen |
 * | 9 | reactions, threads, pins, every scan score with reasons |
 * | 10 | every message, presence, typing, every interaction, every other gateway event |
 *
 * User-provided text (`content`, `reason`, names, ...) is raw; `toEmbed` puts it in code blocks and truncates.
 */

/** Log level of a guild without a stored one (same value as `db.DEFAULT_LOG_LEVEL`, Rust `DEFAULT_LOG_LEVEL`). */
const val DEFAULT_LOG_LEVEL = net.polarsystems.polarbot.db.DEFAULT_LOG_LEVEL

/** Valid levels, 0 to 10 inclusive. */
val LOG_LEVEL_RANGE: IntRange = 0..MAX_LOG_LEVEL

/** Fluent key of the one-line description of what [level] adds. Levels above 10 get the level-10 key (Rust `level_description_key`). */
fun levelDescriptionKey(level: Int): String = when {
    level <= 0 -> "log-level-0"
    level >= 10 -> "log-level-10"
    else -> "log-level-$level"
}

/** Minimum level at which moderation done through the bot is posted (`LogEvent.BotModeration`, see [minLevel]). */
const val MOD_ACTION_MIN_LEVEL = 2

/** Rust `is_logged(level, BotModeration)`. */
fun isModActionLogged(level: Int): Boolean = level >= MOD_ACTION_MIN_LEVEL

private val ACTION_WORD = Regex("[a-z_]{1,32}")

/** Scanner punishments (level 1). */
enum class ScannerPunishment { DELETE, TIMEOUT, KICK, BAN, HACKED }

enum class ChangeKind { CREATE, UPDATE, DELETE }

/** What changed at level 7. */
enum class GuildObject { ROLE, CHANNEL, GUILD, EMOJI, STICKER, WEBHOOK }

enum class VoiceChange { JOIN, LEAVE, MOVE, MUTE, UNMUTE, DEAFEN, UNDEAFEN }

/**
 * One loggable thing. Same variants and fields as Rust `LogEvent` (snowflakes as [Long], Rust `Option` as nullable);
 * declaration order is the Rust enum order (the golden level table lists them in it).
 */
sealed interface LogEvent {
    // --- 1 ---
    data class ScannerAction(
        val channelId: Long,
        val userId: Long,
        val action: ScannerPunishment,
        val score: Int,
        /** Translated reasons. */
        val reasons: List<String>,
        /** Set when the action failed. */
        val error: String?,
    ) : LogEvent

    // --- 2 ---
    data class BotModeration(
        val moderatorId: Long,
        val targetId: Long,
        /**
         * `ModActionKind.asStr()`. It goes into the embed title unescaped, so it must be a short lower-case word
         * (checked), never user text.
         */
        val action: String,
        val reason: String?,
        val durationSecs: Long?,
    ) : LogEvent {
        init {
            require(ACTION_WORD.matches(action)) { "BotModeration.action must be a short lower-case word" }
        }
    }

    // --- 3 ---
    data class MessageFlagged(
        val channelId: Long,
        val messageId: Long,
        val userId: Long,
        val score: Int,
        val reasons: List<String>,
    ) : LogEvent

    // --- 4 ---
    data class BanAdd(val userId: Long, val moderatorId: Long?, val reason: String?) : LogEvent

    data class BanRemove(val userId: Long, val moderatorId: Long?) : LogEvent

    /** Timeout set or cleared outside the bot (`until == null` means removed). */
    data class NativeTimeout(val userId: Long, val moderatorId: Long?, val until: Long?, val reason: String?) : LogEvent

    data class NativeKick(val userId: Long, val moderatorId: Long?, val reason: String?) : LogEvent

    data class AutoModExecution(
        val userId: Long,
        val channelId: Long?,
        val ruleId: Long,
        /** E.g. `block_message`, `timeout`. */
        val action: String,
        val matchedContent: String?,
    ) : LogEvent

    // --- 5 ---
    data class MemberJoin(
        val userId: Long,
        /** Unix seconds (from the snowflake). */
        val accountCreatedAt: Long,
    ) : LogEvent

    data class MemberLeave(val userId: Long) : LogEvent

    data class InviteCreate(
        val code: String,
        val channelId: Long,
        val inviterId: Long?,
        val maxUses: Long,
        /** Seconds; 0 = never expires. */
        val maxAgeSecs: Long,
    ) : LogEvent

    data class InviteDelete(val code: String, val channelId: Long) : LogEvent

    /** Join attributed to an invite (by use-count diff); `code == null` when unknown. */
    data class InviteUse(val code: String?, val userId: Long) : LogEvent

    // --- 6 ---
    data class MessageDelete(
        val channelId: Long,
        val messageId: Long,
        /** From the cache, when present. */
        val authorId: Long?,
        val content: String?,
    ) : LogEvent

    data class MessageBulkDelete(val channelId: Long, val count: Long) : LogEvent

    data class MessageEdit(
        val channelId: Long,
        val messageId: Long,
        val authorId: Long?,
        /** From the cache, when present. */
        val before: String?,
        val after: String,
    ) : LogEvent

    // --- 7 ---
    data class GuildObjectChange(
        val objectKind: GuildObject,
        val change: ChangeKind,
        /** Role/channel/emoji/sticker/webhook id; `null` for the guild itself. */
        val id: Long?,
        val name: String?,
        /** Short human summary of what changed (e.g. "name, color"). */
        val detail: String?,
    ) : LogEvent

    // --- 8 ---
    data class NicknameChange(val userId: Long, val before: String?, val after: String?) : LogEvent

    data class AvatarChange(val userId: Long) : LogEvent

    /** A member's roles added/removed (level 8, with the other member updates). */
    data class MemberRoles(val userId: Long, val added: List<Long>, val removed: List<Long>) : LogEvent

    data class UsernameChange(val userId: Long, val before: String?, val after: String) : LogEvent

    data class Voice(
        val userId: Long,
        val change: VoiceChange,
        val channelId: Long?,
        /** Previous channel for `MOVE`. */
        val fromChannelId: Long?,
    ) : LogEvent

    // --- 9 ---
    data class Reaction(
        val channelId: Long,
        val messageId: Long,
        val userId: Long,
        /** Unicode emoji or custom emoji name. */
        val emoji: String,
        val emojiId: Long?,
        val added: Boolean,
    ) : LogEvent

    data class ThreadChange(val threadId: Long, val parentId: Long?, val change: ChangeKind, val name: String?) : LogEvent

    data class PinsUpdate(val channelId: Long) : LogEvent

    /** Every scan result, including low scores. */
    data class ScanScore(
        val channelId: Long,
        val messageId: Long,
        val userId: Long,
        val score: Int,
        val reasons: List<String>,
    ) : LogEvent

    // --- 10 ---
    data class MessageCreate(
        val channelId: Long,
        val messageId: Long,
        val authorId: Long,
        val content: String,
        val attachmentUrls: List<String>,
    ) : LogEvent

    data class Presence(val userId: Long, val status: String, val activity: String?) : LogEvent

    data class Typing(val channelId: Long, val userId: Long) : LogEvent

    data class Interaction(
        val userId: Long,
        val channelId: Long?,
        /** Command name or component `custom_id` prefix. */
        val name: String,
    ) : LogEvent

    /** Any other gateway event ("event X"). */
    data class Gateway(val kind: String) : LogEvent

    // --- log everything (`/config log-everything`): only ever posted while that mode is on ---

    /**
     * A message created ([edited] false) or edited, in full: its whole text (split over several embeds by `toEmbeds`),
     * attachments, embeds, stickers and poll. [before] is the cached text of an edit.
     */
    data class FullMessage(
        val edited: Boolean,
        val channelId: Long,
        val messageId: Long,
        val authorId: Long,
        val content: String,
        val before: String?,
        val extras: MessageExtras,
    ) : LogEvent

    /** A gateway event nothing else maps: its name, channel and ids (`*_id` fields) only, never the payload. */
    data class EverythingGateway(val kind: String, val channelId: Long?, val ids: List<Pair<String, Long>>) : LogEvent {
        init {
            require(ids.all { ID_KEY.matches(it.first) }) { "EverythingGateway id keys must be short snake_case words" }
        }
    }

    /** [inner] was done by the bot itself; normally dropped by actor, posted (marked as the bot's own) in log-everything mode. */
    data class Own(val inner: LogEvent) : LogEvent {
        init {
            require(inner !is Own)
        }
    }
}

private val ID_KEY = Regex("[a-z_]{1,32}")

/** Attachment of a [LogEvent.FullMessage]. */
data class AttachmentInfo(val name: String, val size: Long, val url: String)

/** The parts of a message beyond its text that log-everything shows. */
data class MessageExtras(
    val attachments: List<AttachmentInfo> = emptyList(),
    /** One entry per embed (null: no title). */
    val embedTitles: List<String?> = emptyList(),
    val stickers: List<String> = emptyList(),
    val pollQuestion: String? = null,
    val pollOptions: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = attachments.isEmpty() && embedTitles.isEmpty() && stickers.isEmpty() && pollQuestion == null
}

/** True for events only posted in log-everything mode (they are dropped at flush when it is off). */
val LogEvent.requiresEverything: Boolean
    get() = this is LogEvent.FullMessage || this is LogEvent.EverythingGateway || this is LogEvent.Own

/**
 * The channel the event happened in, if any (the dispatcher never logs its own log channel).
 *
 * A thread reports the thread itself; [LogEvent.ThreadChange] also has its parent, which the dispatcher checks
 * separately. [LogEvent.GuildObjectChange] has none: a change *to* a channel (e.g. its permissions) did not happen
 * *in* it.
 */
val LogEvent.channelId: Long?
    get() = when (val e = this) {
        is LogEvent.ScannerAction -> e.channelId
        is LogEvent.MessageFlagged -> e.channelId
        is LogEvent.InviteCreate -> e.channelId
        is LogEvent.InviteDelete -> e.channelId
        is LogEvent.MessageDelete -> e.channelId
        is LogEvent.MessageBulkDelete -> e.channelId
        is LogEvent.MessageEdit -> e.channelId
        is LogEvent.Reaction -> e.channelId
        is LogEvent.PinsUpdate -> e.channelId
        is LogEvent.ScanScore -> e.channelId
        is LogEvent.MessageCreate -> e.channelId
        is LogEvent.Typing -> e.channelId
        is LogEvent.ThreadChange -> e.threadId
        is LogEvent.AutoModExecution -> e.channelId
        is LogEvent.Voice -> e.channelId
        is LogEvent.Interaction -> e.channelId
        is LogEvent.FullMessage -> e.channelId
        is LogEvent.EverythingGateway -> e.channelId
        is LogEvent.Own -> e.inner.channelId
        is LogEvent.BotModeration, is LogEvent.BanAdd, is LogEvent.BanRemove, is LogEvent.NativeTimeout,
        is LogEvent.NativeKick, is LogEvent.MemberJoin, is LogEvent.MemberLeave, is LogEvent.InviteUse,
        is LogEvent.GuildObjectChange, is LogEvent.NicknameChange, is LogEvent.AvatarChange, is LogEvent.MemberRoles,
        is LogEvent.UsernameChange, is LogEvent.Presence, is LogEvent.Gateway -> null
    }

/**
 * The user who caused the event, if any (the dispatcher never logs the bot itself).
 *
 * For audit-log moderation this is the moderator, so bans, kicks and timeouts the bot made itself are not logged
 * twice (they are already [LogEvent.BotModeration] or [LogEvent.ScannerAction]). For scanner events it is the flagged
 * author, never the bot, so they are always logged.
 */
val LogEvent.actorId: Long?
    get() = when (val e = this) {
        is LogEvent.ScannerAction -> e.userId
        is LogEvent.MessageFlagged -> e.userId
        is LogEvent.AutoModExecution -> e.userId
        is LogEvent.MemberJoin -> e.userId
        is LogEvent.MemberLeave -> e.userId
        is LogEvent.InviteUse -> e.userId
        is LogEvent.NicknameChange -> e.userId
        is LogEvent.AvatarChange -> e.userId
        is LogEvent.MemberRoles -> e.userId
        is LogEvent.UsernameChange -> e.userId
        is LogEvent.Voice -> e.userId
        is LogEvent.Reaction -> e.userId
        is LogEvent.ScanScore -> e.userId
        is LogEvent.Presence -> e.userId
        is LogEvent.Typing -> e.userId
        is LogEvent.Interaction -> e.userId
        is LogEvent.BotModeration -> e.moderatorId
        is LogEvent.MessageCreate -> e.authorId
        is LogEvent.BanAdd -> e.moderatorId
        is LogEvent.BanRemove -> e.moderatorId
        is LogEvent.NativeTimeout -> e.moderatorId
        is LogEvent.NativeKick -> e.moderatorId
        is LogEvent.InviteCreate -> e.inviterId
        is LogEvent.MessageDelete -> e.authorId
        is LogEvent.MessageEdit -> e.authorId
        is LogEvent.FullMessage -> e.authorId
        // Own is posted precisely because the bot is the actor; it never counts as one.
        is LogEvent.InviteDelete, is LogEvent.MessageBulkDelete, is LogEvent.GuildObjectChange,
        is LogEvent.ThreadChange, is LogEvent.PinsUpdate, is LogEvent.Gateway, is LogEvent.EverythingGateway,
        is LogEvent.Own -> null
    }

/** Lowest guild log level at which [e] is posted (1..=10). */
fun minLevel(e: LogEvent): Int = when (e) {
    is LogEvent.ScannerAction -> 1
    is LogEvent.BotModeration -> MOD_ACTION_MIN_LEVEL
    is LogEvent.MessageFlagged -> 3
    is LogEvent.BanAdd, is LogEvent.BanRemove, is LogEvent.NativeTimeout, is LogEvent.NativeKick,
    is LogEvent.AutoModExecution -> 4
    is LogEvent.MemberJoin, is LogEvent.MemberLeave, is LogEvent.InviteCreate, is LogEvent.InviteDelete,
    is LogEvent.InviteUse -> 5
    is LogEvent.MessageDelete, is LogEvent.MessageBulkDelete, is LogEvent.MessageEdit -> 6
    is LogEvent.GuildObjectChange -> 7
    is LogEvent.NicknameChange, is LogEvent.AvatarChange, is LogEvent.MemberRoles, is LogEvent.UsernameChange,
    is LogEvent.Voice -> 8
    is LogEvent.Reaction, is LogEvent.ThreadChange, is LogEvent.PinsUpdate, is LogEvent.ScanScore -> 9
    is LogEvent.MessageCreate, is LogEvent.Presence, is LogEvent.Typing, is LogEvent.Interaction,
    is LogEvent.Gateway, is LogEvent.FullMessage, is LogEvent.EverythingGateway -> 10
    is LogEvent.Own -> minLevel(e.inner)
}

/** True if a guild at [level] posts [e]. */
fun isLogged(level: Int, e: LogEvent): Boolean = level >= minLevel(e)
