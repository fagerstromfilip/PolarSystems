package net.polarsystems.polarbot.moderation

import net.polarsystems.polarbot.permissions.HierarchyError
import net.polarsystems.polarbot.permissions.Level
import org.slf4j.event.Level as LogLevel

/**
 * A failure a command wants to show the user: the router answers with the translated message of [key]
 * (Fluent args [args]) as an ephemeral reply (Rust `ModError::i18n_key` / `i18n_args` through `reply_error`).
 *
 * The subclasses are the variants of Rust `ModError`; Rust's `ModError::Key(k)` (a handler-specific key such as
 * `err-log-channel-no-access`) is a plain `ModException(k)`.
 */
open class ModException(
    val key: String,
    val args: Map<String, String> = emptyMap(),
    cause: Throwable? = null,
) : Exception(key, cause) {
    /** How the router logs this failure (Rust `reply_error`): internal errors at error, denied level checks at info, the rest at debug. */
    open val logLevel: LogLevel
        get() = when (key) {
            "err-internal" -> LogLevel.ERROR
            "err-insufficient-level" -> LogLevel.INFO
            else -> LogLevel.DEBUG
        }

    /** The moderator lacks [required]. `required` is the raw lowercase level id; `err-insufficient-level` picks the translated name from it. */
    class InsufficientLevel(val required: Level) :
        ModException("err-insufficient-level", mapOf("required" to levelId(required)))

    /** Self, owner, bot or rank refusals. */
    class Hierarchy(val error: HierarchyError) : ModException(hierarchyKey(error))

    class BotMissingPermission : ModException("err-bot-missing-permission")

    class TargetNotMember : ModException("err-target-not-member")

    class UnknownUser : ModException("err-unknown-user")

    class InvalidDuration(val error: DurationError) : ModException(
        if (error is DurationError.TooLong) "err-duration-too-long" else "err-invalid-duration",
        if (error is DurationError.TooLong) mapOf("max_days" to error.maxDays.toString()) else emptyMap(),
    )

    /** Any other Discord failure: answered with `err-internal`, the details only logged. */
    class Discord(val detail: String, cause: Throwable? = null) : ModException("err-internal", emptyMap(), cause) {
        override val message: String get() = "discord error: $detail"
    }

    /** A database failure: answered with `err-internal`. */
    class Db(cause: Throwable) : ModException("err-internal", emptyMap(), cause) {
        override val message: String get() = "database error: ${cause?.message}"
    }

    companion object {
        /**
         * 403 or code 50013 => [BotMissingPermission]; 10007 => [TargetNotMember]; 10013 => [UnknownUser]; else [Discord]
         * (Rust `ModError::from_http_status`).
         */
        fun fromHttpStatus(status: Int, discordCode: Int?): ModException = when {
            discordCode == 50013 || status == 403 -> BotMissingPermission()
            discordCode == 10007 -> TargetNotMember()
            discordCode == 10013 -> UnknownUser()
            discordCode != null -> Discord("HTTP $status, code $discordCode")
            else -> Discord("HTTP $status")
        }
    }
}

/** Raw lowercase level id: "user", "mod", "admin", "owner". */
fun levelId(level: Level): String = level.name.lowercase()

private fun hierarchyKey(h: HierarchyError): String = when (h) {
    HierarchyError.SELF_TARGET -> "err-self-target"
    HierarchyError.TARGET_IS_OWNER -> "err-target-owner"
    HierarchyError.TARGET_IS_BOT -> "err-target-bot"
    HierarchyError.TARGET_OUTRANKS_ACTOR -> "err-target-outranks-you"
    HierarchyError.TARGET_OUTRANKS_BOT -> "err-target-outranks-bot"
}
