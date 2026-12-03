package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.commands.GuildCx
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.db.ModAction
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NewModAction
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.logging.isModActionLogged
import net.polarsystems.polarbot.permissions.HierarchyError
import net.polarsystems.polarbot.permissions.HierarchyMember
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.permissions.checkHierarchy
import net.polarsystems.polarbot.permissions.checkLevelRank
import net.polarsystems.polarbot.permissions.effectiveLevel
import net.polarsystems.polarbot.permissions.effectivePermissions
import net.polarsystems.polarbot.permissions.topRolePosition
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import net.dv8tion.jda.api.Permission

/**
 * The shared moderation pipeline behind `/ban`, `/unban`, `/kick`, `/timeout`, `/untimeout` and `/warn`:
 * level -> hierarchy -> Discord call -> DB -> modlog post (port of Rust `moderation/flow.rs`).
 *
 * Hierarchy = Discord role positions (actor, target, bot; refused if a role is unknown) plus the bot-level rank
 * (the target's level must be below the actor's unless the actor owns the guild).
 */
private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.moderation.Flow")

/** Level every moderation command requires. */
val REQUIRED_LEVEL: Level = Level.MOD

/** What [runAction] did. */
data class ActionOutcome(
    val action: ModAction,
    /** `false` when the Discord action succeeded but the DB insert failed (already logged). */
    val logged: Boolean,
)

/** A hierarchy verdict that was evaluated (Rust `Some(Result<(), HierarchyError>)`); `error == null` is `Ok`. */
data class HierarchyCheck(val error: HierarchyError?)

internal fun checkLevel(level: Level) {
    if (level < REQUIRED_LEVEL) throw ModException.InsufficientLevel(REQUIRED_LEVEL)
}

/**
 * Level (Mod) first, then hierarchy; unban skips hierarchy. `/warn` makes no Discord call, so only the bot's own rank
 * (`TARGET_OUTRANKS_BOT`) is skipped for it. [hierarchy] is `null` when it was not evaluated (unban, or a ban of a
 * non-member).
 */
fun planAction(kind: ModActionKind, level: Level, hierarchy: HierarchyCheck?) {
    checkLevel(level)
    if (kind == ModActionKind.UNBAN) return
    val error = hierarchy?.error ?: return
    if (error == HierarchyError.TARGET_OUTRANKS_BOT && kind == ModActionKind.WARN) return
    throw ModException.Hierarchy(error)
}

/**
 * Combines the role hierarchy with the bot-level rank: identity checks (self, owner, bot) first, then the level rank,
 * then the role-rank errors.
 */
fun mergeHierarchy(roles: HierarchyError?, levels: HierarchyError?): HierarchyError? = when (roles) {
    HierarchyError.SELF_TARGET, HierarchyError.TARGET_IS_OWNER, HierarchyError.TARGET_IS_BOT -> roles
    else -> levels ?: roles
}

/** Top role positions of actor, target and bot; `null` if any of their roles is unknown. */
fun roleTops(positions: Map<Long, Long>, actor: List<Long>, target: List<Long>, bot: List<Long>): LongArray? {
    val a = topRolePosition(actor, positions) ?: return null
    val t = topRolePosition(target, positions) ?: return null
    val b = topRolePosition(bot, positions) ?: return null
    return longArrayOf(a, t, b)
}

/** Actions that only make sense against a current guild member. */
fun requiresMember(kind: ModActionKind): Boolean = when (kind) {
    ModActionKind.BAN, ModActionKind.UNBAN -> false
    ModActionKind.KICK, ModActionKind.TIMEOUT, ModActionKind.UNTIMEOUT, ModActionKind.WARN -> true
}

/** Role positions plus the bot-level rank (pure): what the hierarchy step decides once it has the data. */
fun rankCheck(
    actor: Long, actorTop: Long, actorLevel: Level,
    target: Long, targetTop: Long, targetLevel: Level,
    bot: Long, botTop: Long, owner: Long,
): HierarchyError? {
    val roles = checkHierarchy(
        HierarchyMember(actor, actorTop), HierarchyMember(target, targetTop), HierarchyMember(bot, botTop), owner,
    )
    val levels = checkLevelRank(actorLevel, targetLevel, actor == owner)
    return mergeHierarchy(roles, levels)
}

/**
 * The invoker's level in the guild (fresh from the DB) and the guild's role mapping. The mapping is read first, even for
 * Administrators, so a database failure is `err-internal` whoever asks (Rust `caller_level` / `actor_level_and_mapping`).
 */
suspend fun callerLevelFor(
    roles: RolesRepo,
    guildId: Long,
    permissions: Collection<Permission>,
    memberRoles: Collection<Long>,
): Pair<Level, List<Pair<Long, Level>>> {
    val mapped = try {
        withContext(Dispatchers.IO) { roles.roleLevels(guildId) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModException.Db(e)
    }
    return effectiveLevel(permissions, memberRoles, mapped) to mapped
}

/** [callerLevelFor] for the member who ran the command. */
suspend fun callerLevel(app: App, cx: GuildCx): Pair<Level, List<Pair<Long, Level>>> {
    val actor = cx.member
    return callerLevelFor(app.roles, cx.guildId, effectivePermissions(actor), actor.roles.map { it.idLong })
}

private fun unknownRoles(guild: Long) =
    ModException.Discord("unknown role ids in guild $guild after refreshing roles")

/** Rust `timeout_until`: `now + d` as an instant; an overflow is an invalid duration. */
internal fun timeoutUntil(now: Long, d: Duration): Instant {
    val secs = d.seconds
    if (secs < 0 || now > Long.MAX_VALUE - secs) throw ModException.InvalidDuration(DurationError.Invalid)
    return try {
        Instant.ofEpochSecond(now + secs)
    } catch (e: java.time.DateTimeException) {
        throw ModException.Discord(e.message ?: "bad timestamp")
    }
}

/** Top role positions of actor, target and bot plus the role data they were resolved from. */
class ResolvedRoles(val tops: LongArray, val roles: Map<Long, RoleInfo>)

/**
 * Resolves actor, target and bot top positions from RAW role ids: from the cached roles first; if any id is unknown there
 * (a role created or moved before the cache heard of it) re-reads the roles over HTTP; still unknown => refuses with
 * `err-internal` (fail closed, as Rust).
 */
suspend fun resolveRoleTops(gateway: ModGateway, guildId: Long, actor: List<Long>, target: List<Long>, bot: List<Long>): ResolvedRoles =
    resolveRoleTops({ fresh -> gateway.roles(fresh) }, guildId, actor, target, bot)

/** [resolveRoleTops] over any role source (`fresh` = re-read over HTTP). */
suspend fun resolveRoleTops(
    roles: suspend (fresh: Boolean) -> Map<Long, RoleInfo>, guildId: Long, actor: List<Long>, target: List<Long>, bot: List<Long>,
): ResolvedRoles {
    val cached = roles(false)
    roleTops(cached.mapValues { it.value.position }, actor, target, bot)?.let { return ResolvedRoles(it, cached) }
    val fresh = roles(true)
    val tops = roleTops(fresh.mapValues { it.value.position }, actor, target, bot) ?: throw unknownRoles(guildId)
    return ResolvedRoles(tops, fresh)
}

/** Guild permissions of [roles] plus `@everyone` (its id is the guild id). The owner's implicit permissions are not included. */
fun permissionsOf(guildId: Long, roles: List<Long>, known: Map<Long, RoleInfo>): Set<Permission> {
    val bits = (roles + guildId).distinct().fold(0L) { acc, r -> acc or (known[r]?.permissions ?: 0L) }
    return Permission.getPermissions(bits)
}

private suspend fun hierarchy(
    gateway: ModGateway, guildId: Long, actorLevel: Level, mapped: List<Pair<Long, Level>>, target: Long, targetRoles: List<Long>,
): HierarchyCheck {
    val actor = gateway.actor
    val owner = gateway.guildOwnerId()
    val botRoles = gateway.memberRoleIds(gateway.botUserId) ?: throw unknownRoles(guildId)
    val resolved = resolveRoleTops(gateway, guildId, actor.roles, targetRoles, botRoles)
    val targetLevel = effectiveLevel(permissionsOf(guildId, targetRoles, resolved.roles), targetRoles, mapped)
    val t = resolved.tops
    return HierarchyCheck(rankCheck(actor.userId, t[0], actorLevel, target, t[1], targetLevel, gateway.botUserId, t[2], owner))
}

private suspend fun discordCall(
    gateway: ModGateway, kind: ModActionKind, target: Long, audit: String, duration: Duration?, deleteMessageSeconds: Int,
) {
    when (kind) {
        ModActionKind.BAN -> gateway.ban(target, deleteMessageSeconds, audit)
        ModActionKind.UNBAN -> gateway.unban(target, audit)
        ModActionKind.KICK -> gateway.kick(target, audit)
        ModActionKind.TIMEOUT -> {
            val d = duration ?: throw ModException.InvalidDuration(DurationError.Empty)
            gateway.timeout(target, timeoutUntil(nowUnix(), d), audit)
        }
        ModActionKind.UNTIMEOUT -> gateway.untimeout(target, audit)
        ModActionKind.WARN -> Unit
    }
}

/** Posts the modlog embed; failures (deleted channel, no access) are only logged. */
private suspend fun postModlog(gateway: ModGateway, tr: Translator, settings: GuildSettings, action: ModAction) {
    val channel = settings.logChannelId ?: return
    try {
        gateway.postModlog(channel, modActionEmbed(action, settings.locale, tr))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("failed to post modlog entry guild={} channel={}", settings.guildId, channel, e)
    }
}

/** The Discord-independent inputs of [executeAction] that come from the app. */
/** [background] runs the modlog post fire-and-forget (Rust `tokio::spawn`). */
class ModDeps(val roles: RolesRepo, val modLog: ModLogRepo, val tr: Translator, val background: CoroutineScope)

/**
 * [runAction] with its dependencies spelled out (this is what tests drive with a fake [ModGateway]).
 * Level -> hierarchy -> Discord call (with audit reason) -> DB insert -> modlog post.
 */
suspend fun executeAction(
    deps: ModDeps,
    gateway: ModGateway,
    guildId: Long,
    settings: GuildSettings,
    kind: ModActionKind,
    target: Long,
    reason: String?,
    duration: Duration?,
    deleteMessageSeconds: Int = 0,
): ActionOutcome {
    val actor = gateway.actor

    // 1. Level, before anything touches Discord. (Denials are logged at info by the router.)
    val (level, mapped) = callerLevelFor(deps.roles, guildId, actor.permissions, actor.roles)
    planAction(kind, level, null)

    // 2. Hierarchy (not for unban; a ban of a non-member has no hierarchy to check).
    val checked = if (kind == ModActionKind.UNBAN) {
        null
    } else {
        when (val targetRoles = gateway.memberRoleIds(target)) {
            null -> if (requiresMember(kind)) throw ModException.TargetNotMember() else null
            else -> hierarchy(gateway, guildId, level, mapped, target, targetRoles)
        }
    }
    planAction(kind, level, checked)

    // 3. Discord.
    val trimmed = reason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }
    val audit = auditReason(actor.name, trimmed)
    discordCall(gateway, kind, target, audit, duration, deleteMessageSeconds)

    // 4. Only after Discord succeeded.
    val saved = duration?.takeIf { kind == ModActionKind.TIMEOUT }
    val new = NewModAction(guildId, actor.userId, target, kind, trimmed, saved)
    val (id, logged) = if (kind == ModActionKind.WARN) {
        // No Discord call happened, so a failure here is a plain error.
        val ids = try {
            withContext(Dispatchers.IO) { deps.modLog.recordWarning(new) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ModException.Db(e)
        }
        ids.first to true
    } else {
        try {
            withContext(Dispatchers.IO) { deps.modLog.insertModAction(new) } to true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Discord already applied the action; record everything for manual repair.
            log.error(
                "moderation action applied on Discord but not saved to the database guild={} moderator={} target={} action={} reason={} duration_secs={}",
                guildId, actor.userId, target, kind.asStr(), new.reason, new.duration?.seconds, e,
            )
            0L to false
        }
    }
    log.info(
        "moderation action guild={} user={} target={} action={} id={} logged={}",
        guildId, actor.userId, target, kind.asStr(), id, logged,
    )
    val action = ModAction(id, guildId, actor.userId, target, kind, trimmed, saved, nowUnix())

    // 5. Modlog channel (log level 2: moderation done through the bot). The embed (with the case id) is the log entry.
    if (settings.logChannelId != null && isModActionLogged(settings.effectiveLogLevel)) {
        // Without delaying the reply; the scope outlives the handler and is cancelled at shutdown.
        deps.background.launch { postModlog(gateway, deps.tr, settings, action) }
    }
    return ActionOutcome(action, logged)
}

/**
 * Level -> hierarchy -> Discord call (with audit reason) -> DB insert -> modlog post, for the member who ran [cx].
 * Throws [ModException]s the router answers (the level and hierarchy refusals happen before any Discord call).
 * [target] is a user id (a member for everything but `/ban` and `/unban`); [deleteMessageSeconds] is `/ban` only
 * (0..=604800).
 */
suspend fun runAction(
    app: App,
    cx: GuildCx,
    kind: ModActionKind,
    target: Long,
    reason: String?,
    duration: Duration?,
    deleteMessageSeconds: Int = 0,
    gateway: ModGateway = JdaModGateway(app.jda, cx.guild, cx.member),
): ActionOutcome = executeAction(
    ModDeps(app.roles, app.modLog, app.tr, app.background), gateway, cx.guildId, cx.settings, kind, target, reason, duration, deleteMessageSeconds,
)

/** Translated `mod-done-<kind>` confirmation for the moderator. */
fun doneMessage(tr: Translator, loc: Locale, action: ModAction): String {
    val user = "<@${action.target}>"
    val duration = action.duration?.let { formatDuration(it, loc, tr) } ?: ""
    return tr.t(loc, "mod-done-${action.kind.asStr()}", mapOf("user" to user, "duration" to duration))
}
