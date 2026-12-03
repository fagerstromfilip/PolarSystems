package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.polarbot.db.HackedAction
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NewModAction
import net.polarsystems.polarbot.db.PunishAction
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.moderation.AUDIT_REASON_MAX
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.truncateChars
import net.dv8tion.jda.api.Permission
import net.polarsystems.polarbot.moderation.HierarchyCheck
import net.polarsystems.polarbot.moderation.callerLevelFor
import net.polarsystems.polarbot.moderation.permissionsOf
import net.polarsystems.polarbot.moderation.planAction
import net.polarsystems.polarbot.moderation.rankCheck
import net.polarsystems.polarbot.moderation.resolveRoleTops
import net.polarsystems.polarbot.permissions.effectiveLevel
import net.polarsystems.polarbot.permissions.HierarchyError
import net.polarsystems.polarbot.permissions.topRolePosition
import org.slf4j.LoggerFactory
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.scanner.Actions")

/** What the scanner did; [code] is the `custom_id` form. */
enum class ScanAction(val code: String) {
    LOG("log"),
    DELETE("del"),
    TIMEOUT("to"),
    KICK("kick"),
    BAN("ban"),
    HACKED("hack"),
    ;

    /** Punish or hacked: the card pings the mod role. */
    val isPunishment: Boolean get() = this == TIMEOUT || this == KICK || this == BAN || this == HACKED

    /** Whether the author's message is deleted. */
    val deletes: Boolean get() = this != LOG

    companion object {
        val ALL: List<ScanAction> = entries

        fun parseCode(s: String): ScanAction? = entries.firstOrNull { it.code == s }
    }
}

/**
 * Highest applicable action: hacked, then punish, then delete, then log; `null` below the log threshold. In log-only
 * mode (`actionsEnabled == false`) always log.
 */
fun decideAction(score: Int, hacked: Boolean, settings: ScanSettings): ScanAction? {
    if (score < settings.logThreshold) return null
    if (!settings.actionsEnabled) return ScanAction.LOG
    if (hacked && settings.hackedAction != HackedAction.NONE) return ScanAction.HACKED
    if (score >= settings.punishThreshold) {
        when (settings.punishAction) {
            PunishAction.TIMEOUT -> return ScanAction.TIMEOUT
            PunishAction.KICK -> return ScanAction.KICK
            PunishAction.BAN -> return ScanAction.BAN
            PunishAction.NONE -> {}
        }
    }
    return if (score >= settings.deleteThreshold) ScanAction.DELETE else ScanAction.LOG
}

/** `PolarBot scanner: score {n}`. */
fun scannerAuditReason(score: Int): String = "PolarBot scanner: score $score"

/** Audit reason for an action a moderator took from a card (Task 9's buttons). */
fun modAuditReason(moderatorName: String, what: String): String = truncateChars("$moderatorName: $what", AUDIT_REASON_MAX)

/** What [executeScanAction] did. */
data class Executed(
    /** The flagged message is gone (deleted now or already). */
    val messageDeleted: Boolean,
    /** A timeout or ban is in place that the card's Undo can lift. */
    val undoable: Boolean,
    /** The first failure; shown on the card. */
    val error: ModException?,
)

/** The flagged message and its author. */
data class Flagged(
    val guild: Long,
    val channel: Long,
    val message: Long,
    val author: Long,
    val score: Int,
)

/** What [executeScanAction] needs. */
class ActionDeps(val gateway: ScanGateway, val modLog: ModLogRepo, val scanner: ScannerService)

/**
 * Runs [action] (never fails; failures end up in [Executed.error] and the log). [burst] holds the `(channel, message)`
 * ids of a hacked-account burst. Every Discord call carries the audit reason `PolarBot scanner: score {n}`. Timeouts,
 * kicks and bans are recorded in `mod_actions` with the bot as moderator, so they count as punishment history. A plain
 * message delete is not recorded: `mod_actions.action` has no `delete` kind, and a delete is not a punishment.
 */
suspend fun executeScanAction(
    deps: ActionDeps,
    cfg: GuildScanConfig,
    action: ScanAction,
    flagged: Flagged,
    burst: List<Pair<Long, Long>>,
): Executed {
    val audit = scannerAuditReason(flagged.score)
    if (!action.deletes) return Executed(messageDeleted = false, undoable = false, error = null)
    var messageDeleted = false
    var error: ModException? = null

    // 1. Delete: the flagged message, plus every burst message for a hacked account.
    try {
        deleteMessage(deps.gateway, flagged.channel, flagged.message, audit)
        messageDeleted = true
    } catch (e: ModException) {
        error = e
    }
    if (action == ScanAction.HACKED) {
        for ((channel, message) in burst) {
            if (channel <= 0 || message <= 0) continue
            if (message == flagged.message) continue
            try {
                deleteMessage(deps.gateway, channel, message, audit)
            } catch (e: ModException) {
                if (error == null) error = e
            }
        }
    }

    // 2. Punish.
    val settings = cfg.settings
    val kind = when {
        action == ScanAction.TIMEOUT -> ModActionKind.TIMEOUT
        action == ScanAction.KICK -> ModActionKind.KICK
        action == ScanAction.BAN -> ModActionKind.BAN
        action == ScanAction.HACKED && settings.hackedAction == HackedAction.DELETE_TIMEOUT -> ModActionKind.TIMEOUT
        else -> return Executed(messageDeleted, undoable = false, error)
    }
    var undoable = false
    try {
        // The target's roles as Discord reports them now (raw ids), never JDA's cache-filtered copy.
        val targetRoles = deps.gateway.memberRoleIds(flagged.guild, flagged.author) ?: throw ModException.TargetNotMember()
        checkBotHierarchy(deps.gateway, flagged.guild, flagged.author, targetRoles)
        val duration = Duration.ofSeconds(settings.timeoutSecs.toLong())
        punish(deps.gateway, flagged.guild, flagged.author, kind, duration, audit)
        record(
            deps,
            NewModAction(
                flagged.guild, deps.gateway.botUserId, flagged.author, kind, audit,
                duration.takeIf { kind == ModActionKind.TIMEOUT },
            ),
        )
        undoable = kind != ModActionKind.KICK
    } catch (e: ModException) {
        log.warn("scanner punishment not applied guild={} target={} action={} key={} error={}", flagged.guild, flagged.author, kind.asStr(), e.key, e.message)
        if (error == null) error = e
    }
    return Executed(messageDeleted, undoable, error)
}

/** Deletes a message; one that is already gone counts as deleted (the gateway absorbs the 404). */
private suspend fun deleteMessage(gateway: ScanGateway, channel: Long, message: Long, audit: String) {
    try {
        gateway.deleteMessage(channel, message, audit)
    } catch (e: ModException) {
        log.warn("scanner could not delete a message channel={} message={} error={}", channel, message, e.message)
        throw e
    }
}

/** Rust `timeout_until`: `now + d` as an instant; out of range is a Discord error. */
fun timeoutUntil(now: Long, d: Duration): Instant {
    val secs = d.seconds
    if (secs < 0 || now > Long.MAX_VALUE - secs) throw ModException.Discord("timeout end out of range")
    return try {
        Instant.ofEpochSecond(now + secs)
    } catch (e: DateTimeException) {
        throw ModException.Discord(e.message ?: "timeout end out of range")
    }
}

/** Timeout, kick or ban on Discord. */
private suspend fun punish(gateway: ScanGateway, guild: Long, target: Long, kind: ModActionKind, duration: Duration, audit: String) {
    try {
        when (kind) {
            ModActionKind.TIMEOUT -> gateway.timeout(guild, target, timeoutUntil(nowUnix(), duration), audit)
            ModActionKind.KICK -> gateway.kick(guild, target, audit)
            ModActionKind.BAN -> gateway.ban(guild, target, audit)
            ModActionKind.UNBAN, ModActionKind.UNTIMEOUT, ModActionKind.WARN -> {}
        }
    } catch (e: ModException) {
        log.warn("scanner action failed guild={} target={} action={} error={}", guild, target, kind.asStr(), e.message)
        throw e
    }
}

/** Records a punishment-history row; a failure is only logged (Discord already acted). */
private suspend fun record(deps: ActionDeps, action: NewModAction) {
    try {
        val id = withContext(Dispatchers.IO) { deps.modLog.insertModAction(action) }
        log.info(
            "scanner action recorded guild={} target={} moderator={} action={} id={}",
            action.guild, action.target, action.moderator, action.kind.asStr(), id,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.error(
            "scanner action applied on Discord but not saved to the database guild={} target={} action={}",
            action.guild, action.target, action.kind.asStr(), e,
        )
    }
    deps.scanner.forgetPunishments(action.guild, action.target)
}

/** The bot's own rank against [target]: never the owner or the bot, and the target's top role must sit below the bot's. */
fun botRankCheck(owner: Long, bot: Long, target: Long, targetTop: Long, botTop: Long): HierarchyError? = when {
    target == owner -> HierarchyError.TARGET_IS_OWNER
    target == bot -> HierarchyError.TARGET_IS_BOT
    targetTop >= botTop -> HierarchyError.TARGET_OUTRANKS_BOT
    else -> null
}

/**
 * [botRankCheck] with live data: owner and roles from the cache (HTTP when a role is unknown; still unknown => refused),
 * the bot's member over HTTP.
 */
suspend fun checkBotHierarchy(gateway: ScanGateway, guild: Long, target: Long, targetRoles: List<Long>) {
    val owner = gateway.guildOwnerId(guild) ?: throw ModException.Discord("guild $guild is not cached")
    val bot = gateway.botUserId
    if (target == owner || target == bot) {
        botRankCheck(owner, bot, target, 0, 0)?.let { throw ModException.Hierarchy(it) }
    }
    val botRoles = gateway.memberRoleIds(guild, bot) ?: throw ModException.Discord("the bot is not a member of guild $guild")
    fun tops(positions: Map<Long, Long>): Pair<Long, Long>? {
        val t = topRolePosition(targetRoles, positions) ?: return null
        val b = topRolePosition(botRoles, positions) ?: return null
        return t to b
    }
    val cached = gateway.roles(guild, false).mapValues { it.value.position }
    val (targetTop, botTop) = tops(cached)
        ?: tops(gateway.roles(guild, true).mapValues { it.value.position })
        ?: throw ModException.Discord("unknown role ids in guild $guild after refresh")
    botRankCheck(owner, bot, target, targetTop, botTop)?.let { throw ModException.Hierarchy(it) }
}

// ---- Card button actions (port of the rest of actions.rs and `check_card_timeout` of moderation/flow.rs) ----

/** What [lift] did. */
enum class Lifted {
    TIMEOUT,
    BAN,

    /** No timeout or ban in place (already lifted, expired, member left, kick, ...). */
    NOTHING,
}

private const val UNDO_REASON = "PolarBot scanner undo"

private fun undoRow(guild: Long, moderator: Long, target: Long, kind: ModActionKind) =
    NewModAction(guild, moderator, target, kind, UNDO_REASON, null)

/**
 * Undoes the timeout (timeout, hacked) or ban of a card, recorded with the pressing moderator. Re-checks the bot's
 * hierarchy for a timeout.
 */
suspend fun lift(deps: ActionDeps, guild: Long, target: Long, action: ScanAction, moderator: Long, moderatorName: String): Lifted {
    val audit = modAuditReason(moderatorName, UNDO_REASON)
    val gateway = deps.gateway
    return when (action) {
        ScanAction.BAN -> {
            if (!gateway.unban(guild, target, audit)) return Lifted.NOTHING
            record(deps, undoRow(guild, moderator, target, ModActionKind.UNBAN))
            Lifted.BAN
        }
        ScanAction.TIMEOUT, ScanAction.HACKED -> {
            val member = gateway.member(guild, target) ?: return Lifted.NOTHING
            if (member.timedOutUntil?.let { it > nowUnix() } != true) return Lifted.NOTHING
            checkBotHierarchy(gateway, guild, target, member.roles)
            gateway.untimeout(guild, target, audit)
            record(deps, undoRow(guild, moderator, target, ModActionKind.UNTIMEOUT))
            Lifted.TIMEOUT
        }
        ScanAction.LOG, ScanAction.DELETE, ScanAction.KICK -> Lifted.NOTHING
    }
}

/** The moderator pressing a card button; [roles] are RAW ids. */
data class Presser(val id: Long, val name: String, val roles: List<Long>, val permissions: Set<Permission>)

/**
 * The moderator's checks for a card button that times [target] out: Mod level, then the same hierarchy as `/timeout`
 * against the target's current roles ([targetRoles], raw). Errors are the ones `/timeout` gives.
 */
suspend fun checkCardTimeout(gateway: ScanGateway, rolesRepo: RolesRepo, guild: Long, actor: Presser, target: Long, targetRoles: List<Long>) {
    val (level, mapped) = callerLevelFor(rolesRepo, guild, actor.permissions, actor.roles)
    planAction(ModActionKind.TIMEOUT, level, null)
    val owner = gateway.guildOwnerId(guild) ?: throw ModException.Discord("guild $guild is not cached")
    val bot = gateway.botUserId
    val botRoles = gateway.memberRoleIds(guild, bot) ?: throw ModException.Discord("unknown role ids in guild $guild after refreshing roles")
    val resolved = resolveRoleTops({ fresh -> gateway.roles(guild, fresh) }, guild, actor.roles, targetRoles, botRoles)
    val targetLevel = effectiveLevel(permissionsOf(guild, targetRoles, resolved.roles), targetRoles, mapped)
    val t = resolved.tops
    val error = rankCheck(actor.id, t[0], level, target, t[1], targetLevel, bot, t[2], owner)
    planAction(ModActionKind.TIMEOUT, level, HierarchyCheck(error))
}

/**
 * The "Delete & time out?" follow-up after a log-only card was confirmed: checks the presser against the target's
 * current roles and level exactly like `/timeout` (and the bot's rank) before anything happens, then deletes the message
 * (if still there) and times the author out for the guild's `timeout_secs`, recorded with the pressing moderator.
 */
suspend fun deleteAndTimeout(
    deps: ActionDeps,
    rolesRepo: RolesRepo,
    settings: ScanSettings,
    message: Pair<Long, Long>?,
    target: Long,
    score: Int,
    presser: Presser,
) {
    val guild = settings.guildId
    val audit = modAuditReason(presser.name, scannerAuditReason(score))
    val member = deps.gateway.member(guild, target) ?: throw ModException.TargetNotMember()
    checkCardTimeout(deps.gateway, rolesRepo, guild, presser, target, member.roles)
    if (message != null) deleteMessage(deps.gateway, message.first, message.second, audit)
    val duration = Duration.ofSeconds(settings.timeoutSecs.toLong())
    punish(deps.gateway, guild, target, ModActionKind.TIMEOUT, duration, audit)
    record(deps, NewModAction(guild, presser.id, target, ModActionKind.TIMEOUT, scannerAuditReason(score), duration))
}
