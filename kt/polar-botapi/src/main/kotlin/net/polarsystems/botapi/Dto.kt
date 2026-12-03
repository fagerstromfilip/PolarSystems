package net.polarsystems.botapi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** [level] is 1..4 (user, mod, admin, owner) or null when [member] is false. */
@Serializable
data class LevelAnswer(val level: Int? = null, val member: Boolean)

@Serializable
data class GuildSummary(val id: Long, val name: String, @SerialName("icon_hash") val iconHash: String? = null)

/** One setting with its current [value]. [allowed] is a list, `{min,max}` or null, as the bot's registry defines it. */
@Serializable
data class SettingDto(
    val key: String,
    val group: String,
    val type: String,
    val value: JsonElement = JsonNull,
    val allowed: JsonElement = JsonNull,
    @SerialName("required_level") val requiredLevel: Int,
    val label: String,
    val help: String,
)

@Serializable
data class Change(val key: String, val value: JsonElement)

@Serializable
data class Diff(val key: String, val old: String, val new: String)

/** [errors]: setting key to the i18n key of its error; empty when [applied]. */
@Serializable
data class ApplyAnswer(
    val applied: Boolean,
    val errors: Map<String, String> = emptyMap(),
    val diffs: List<Diff> = emptyList(),
    /** True when the bot really posted the change to the log channel. */
    @SerialName("log_posted") val logPosted: Boolean = false,
)

@Serializable
data class NamedId(val id: Long, val name: String)

/** Text and news channels, and the roles a setting can point at (no @everyone, no managed roles). */
@Serializable
data class DirectoryAnswer(val channels: List<NamedId>, val roles: List<NamedId>)

/** The request body of `POST /v1/settings`. The request carries no level: the bot computes the actor's itself. */
@Serializable
data class ApplyRequest(@SerialName("actor_user") val actorUser: Long, val changes: List<Change>)
