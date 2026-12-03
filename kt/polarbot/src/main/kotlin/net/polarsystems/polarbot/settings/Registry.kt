package net.polarsystems.polarbot.settings

import kotlinx.serialization.json.JsonElement
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.permissions.Level

/**
 * The settings the dashboard may show and change, in one place. Each setting uses the level function and the validator its
 * slash command uses (see [Definitions.kt]), so the dashboard has no setting logic of its own. No HTTP code lives here.
 */
enum class SettingType { BOOL, INT_RANGE, ENUM, CHANNEL, ROLE, ROLE_LEVEL_MAP, TEXT, READ_ONLY }

/**
 * One setting with its current value. [value]: a boolean, a number, a string, `null` (not set), a channel or role as an ID string,
 * and for [SettingType.ROLE_LEVEL_MAP] an object of role ID to level. [allowed]: the list of choices for an ENUM, `{min,max}` for
 * an INT_RANGE, the list of levels for a ROLE_LEVEL_MAP, else `null`. [labelKey] and [helpKey] are keys for the caller's wording.
 */
data class SettingView(
    val key: String,
    val group: String,
    val type: SettingType,
    val value: JsonElement,
    val allowed: JsonElement?,
    val requiredLevel: Level,
    val labelKey: String,
    val helpKey: String,
)

/** The actor's level from the stored role-to-level map; evaluated inside the write transaction so a concurrent change is seen. */
typealias LevelOf = (Map<Long, Level>) -> Level

data class Change(val key: String, val value: JsonElement)

/** [old] and [new] as text for a log line (channels and roles as IDs). */
data class Diff(val key: String, val old: String, val new: String)

sealed interface ApplyResult {
    data class Applied(val diff: List<Diff>) : ApplyResult

    /** Nothing was changed. Key of the setting to the i18n key of the error. */
    data class Rejected(val errors: Map<String, String>) : ApplyResult
}

/** What the registry asks Discord about a server. JDA-backed in production, a fake in tests. */
interface GuildInfo {
    fun channelExists(guild: Long, id: Long): Boolean

    /** The channel belongs to the server and the bot can post embeds in it (View Channel, Send Messages, Embed Links). */
    fun canPost(guild: Long, id: Long): Boolean
    fun roleExists(guild: Long, id: Long): Boolean
    fun channels(guild: Long): List<Pair<Long, String>>
    fun roles(guild: Long): List<Pair<Long, String>>
}

/**
 * [onChanged] runs after a commit with the guild and the changed keys; the caller drops caches there (`scanner.invalidate`,
 * `logSettings.invalidate`, `raid.invalidate`, `visibility.requestSync`) as the slash commands do.
 */
class SettingsRegistry(
    private val db: Db,
    private val guildInfo: GuildInfo,
    private val onChanged: (guild: Long, keys: Set<String>) -> Unit = { _, _ -> },
) {
    private val repos = Repos(db)

    fun view(guildId: Long): List<SettingView> {
        val d = Draft.load(repos, guildId, guildInfo)
        return DEFINITIONS.map {
            SettingView(it.key, it.group, it.type, it.read(d), it.allowed, it.level, "dash-setting-${it.key}", "dash-setting-${it.key}-help")
        }
    }

    /**
     * Applies [changes] for an actor of [actorLevel] (the caller computes it) in one transaction: all of them or none. A
     * change needs [actorLevel] at least the setting's level and a value the slash command would accept; the errors are i18n keys.
     */
    fun apply(guildId: Long, actorLevel: Level, changes: List<Change>): ApplyResult = apply(guildId, { actorLevel }, changes)

    fun apply(guildId: Long, actorLevel: LevelOf, changes: List<Change>): ApplyResult {
        val dup = changes.groupBy { it.key }.filterValues { it.size > 1 }.keys
        if (dup.isNotEmpty()) return ApplyResult.Rejected(dup.associateWith { ERR_BAD_VALUE })
        // Discord (JDA) is asked here, before the write transaction, so the database lock is never held while waiting on it.
        val info = snapshotInfo(guildId, changes, repos.welcome.settings(guildId).channelId, guildInfo)
        val result = try {
            db.tx { applyChanges(repos, info, guildId, actorLevel, changes, it) }
        } catch (e: IllegalArgumentException) { // a repository refusing a value, as /raid settings does
            return ApplyResult.Rejected(changes.map { it.key }.associateWith { if (it.startsWith("raid.")) "err-raid-settings-range" else ERR_BAD_VALUE })
        }
        if (result is ApplyResult.Applied && result.diff.isNotEmpty()) onChanged(guildId, result.diff.map { it.key }.toSet())
        return result
    }
}
