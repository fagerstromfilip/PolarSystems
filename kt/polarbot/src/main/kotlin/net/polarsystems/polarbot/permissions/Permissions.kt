package net.polarsystems.polarbot.permissions

import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.polarsystems.polarbot.App
import java.util.EnumSet

/**
 * ADMINISTRATOR => OWNER (Discord grants the guild owner every permission). Otherwise the highest mapped level
 * among [memberRoles], default USER. Port of Rust `effective_level`.
 */
fun effectiveLevel(
    memberPermissions: Collection<Permission>,
    memberRoles: Collection<Long>,
    mapped: List<Pair<Long, Level>>,
): Level {
    if (Permission.ADMINISTRATOR in memberPermissions) return Level.OWNER
    return mapped.filter { (role, _) -> role in memberRoles }.maxOfOrNull { it.second } ?: Level.USER
}

/** The member's permissions; the guild owner always includes ADMINISTRATOR (Discord gives owners everything). */
fun effectivePermissions(member: Member): Set<Permission> =
    if (member.isOwner) EnumSet.copyOf(member.permissions + Permission.ADMINISTRATOR) else member.permissions

data class HierarchyMember(
    val userId: Long,
    /** Highest position among the member's roles; 0 with no roles. */
    val topRolePosition: Long,
)

enum class HierarchyError { SELF_TARGET, TARGET_IS_OWNER, TARGET_IS_BOT, TARGET_OUTRANKS_ACTOR, TARGET_OUTRANKS_BOT }

/** Order: self, owner, bot, actor rank (skipped when the actor is the owner), bot rank. `null`: allowed. */
fun checkHierarchy(actor: HierarchyMember, target: HierarchyMember, bot: HierarchyMember, guildOwner: Long): HierarchyError? = when {
    target.userId == actor.userId -> HierarchyError.SELF_TARGET
    target.userId == guildOwner -> HierarchyError.TARGET_IS_OWNER
    target.userId == bot.userId -> HierarchyError.TARGET_IS_BOT
    actor.userId != guildOwner && target.topRolePosition >= actor.topRolePosition -> HierarchyError.TARGET_OUTRANKS_ACTOR
    target.topRolePosition >= bot.topRolePosition -> HierarchyError.TARGET_OUTRANKS_BOT
    else -> null
}

/**
 * Highest position among [roles]; 0 with no roles. `null` when any role is missing from [positions] (stale data):
 * callers must refresh or refuse, never guess (fail closed).
 */
fun topRolePosition(roles: Collection<Long>, positions: Map<Long, Long>): Long? {
    var top = 0L
    for (role in roles) top = maxOf(top, positions[role] ?: return null)
    return top
}

/**
 * Bot-level rank: the target's effective level must be below the actor's, unless the actor owns the guild.
 * Stops e.g. a Mod-mapped role from acting on an Admin-mapped member whose Discord roles sit lower.
 */
fun checkLevelRank(actor: Level, target: Level, actorIsOwner: Boolean): HierarchyError? =
    if (!actorIsOwner && target >= actor) HierarchyError.TARGET_OUTRANKS_ACTOR else null
