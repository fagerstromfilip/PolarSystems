package net.polarsystems.polarbot.community

import net.dv8tion.jda.api.Permission
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.RoleInfo

/**
 * Roles with any of these permissions are never handed out by PolarBot on its own (the welcome auto-role and role menus):
 * Administrator, Manage Server, Manage Roles, Manage Channels, Ban Members, Kick Members, Timeout Members (Moderate Members),
 * Manage Messages, Mention Everyone, Manage Threads, Manage Webhooks, View Audit Log, Manage Nicknames, Move/Mute/Deafen Members (voice),
 * Manage Expressions and Manage Events.
 */
val DANGEROUS_PERMISSIONS: Set<Permission> = setOf(
    Permission.ADMINISTRATOR, Permission.MANAGE_SERVER, Permission.MANAGE_ROLES, Permission.MANAGE_CHANNEL,
    Permission.BAN_MEMBERS, Permission.KICK_MEMBERS, Permission.MODERATE_MEMBERS,
    Permission.MESSAGE_MANAGE, Permission.MESSAGE_MENTION_EVERYONE,
    Permission.MANAGE_THREADS, Permission.MANAGE_WEBHOOKS, Permission.VIEW_AUDIT_LOGS, Permission.NICKNAME_MANAGE,
    Permission.VOICE_MOVE_OTHERS, Permission.VOICE_MUTE_OTHERS, Permission.VOICE_DEAF_OTHERS,
    Permission.MANAGE_GUILD_EXPRESSIONS, Permission.MANAGE_EVENTS,
)

private val DANGEROUS_BITS: Long = DANGEROUS_PERMISSIONS.fold(0L) { acc, p -> acc or p.rawValue }

/** Whether the permission bit set [permissions] contains a [DANGEROUS_PERMISSIONS] member. */
fun hasDangerousPermission(permissions: Long): Boolean = permissions and DANGEROUS_BITS != 0L

/** The guild's roles (position, permissions) and the bot's own role ids, as the hierarchy checks need them. `@everyone` is the role whose id is the guild id. */
class RolesView(val botRoles: List<Long>, val roles: Map<Long, RoleInfo>)

/** Why a role can't be handed out. */
enum class RoleProblem(val key: String) {
    MISSING("err-role-missing"),
    EVERYONE("err-role-everyone"),
    MANAGED("err-role-managed"),
    DANGEROUS("err-role-dangerous"),
    BOT_CANNOT_MANAGE("err-role-bot-cannot-manage"),
    ABOVE_BOT("err-role-above-bot"),
}

/**
 * Whether PolarBot may hand out [role] in [guild]: it exists, is not `@everyone` or an integration role, has no dangerous
 * permission, the bot has Manage Roles (or Administrator) and the role sits strictly below the bot's highest role. `null`: fine.
 * A bot role missing from [view] counts for nothing (fails closed).
 */
fun roleProblem(guild: Long, role: Long, view: RolesView): RoleProblem? {
    val info = view.roles[role] ?: return RoleProblem.MISSING
    if (role == guild) return RoleProblem.EVERYONE
    if (info.managed) return RoleProblem.MANAGED
    if (hasDangerousPermission(info.permissions)) return RoleProblem.DANGEROUS
    val botPermissions = (view.roles[guild]?.permissions ?: 0L) or view.botRoles.fold(0L) { acc, r -> acc or (view.roles[r]?.permissions ?: 0L) }
    val canManage = botPermissions and (Permission.ADMINISTRATOR.rawValue or Permission.MANAGE_ROLES.rawValue) != 0L
    if (!canManage) return RoleProblem.BOT_CANNOT_MANAGE
    val botTop = view.botRoles.maxOfOrNull { view.roles[it]?.position ?: 0L } ?: 0L
    if (info.position >= botTop) return RoleProblem.ABOVE_BOT
    return null
}

/** Throws the [ModException] for [problem] (the user sees its translated text); nothing when there is none. */
fun requireAssignable(guild: Long, role: Long, view: RolesView) {
    roleProblem(guild, role, view)?.let { throw ModException(it.key) }
}

/**
 * Whether [role] sits strictly below the highest of [invokerRoles] (raw role ids), so an admin cannot hand out a role they could not
 * give themselves. A role missing from [view] counts for nothing (the invoker's side) and fails closed for [role] itself.
 */
fun roleBelowInvoker(role: Long, invokerRoles: List<Long>, view: RolesView): Boolean {
    val position = view.roles[role]?.position ?: return false
    val top = invokerRoles.maxOfOrNull { view.roles[it]?.position ?: 0L } ?: 0L
    return position < top
}

/** Throws `err-role-above-you` unless [invokerIsOwner] or [role] is below the invoker's highest role (raw role ids over HTTP). */
suspend fun requireBelowInvoker(gateway: CommunityGateway, guild: Long, invoker: Long, invokerIsOwner: Boolean, role: Long) {
    if (invokerIsOwner) return
    val view = gateway.rolesView(guild, fresh = true) ?: throw ModException.Discord("guild $guild is not available")
    val roles = gateway.memberRoleIds(guild, invoker) ?: throw ModException("err-role-above-you")
    if (!roleBelowInvoker(role, roles, view)) throw ModException("err-role-above-you")
}
