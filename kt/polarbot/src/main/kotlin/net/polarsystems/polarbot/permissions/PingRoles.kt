package net.polarsystems.polarbot.permissions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo

/** At most this many roles are pinged by one ticket or card. */
const val PING_ROLES_MAX = 3

/**
 * The roles tickets, raid alerts and scanner cards ping. The role chosen with `/scanner mod-role` wins; without one, the
 * roles `/perms` maps to Mod or Admin (those that still exist in the guild), at most [PING_ROLES_MAX]. Empty means nobody is pinged.
 */
class PingRoles(
    private val roles: RolesRepo,
    private val scanRepo: ScanRepo,
    private val exists: (guild: Long, role: Long) -> Boolean = { _, _ -> true },
) {
    suspend fun pingRoles(guild: Long): List<Long> {
        val (explicit, mapped) = withContext(Dispatchers.IO) { scanRepo.scanSettings(guild).modRoleId to roles.roleLevels(guild) }
        return resolvePingRoles(explicit, mapped) { exists(guild, it) }
    }
}

/** The rule of [PingRoles.pingRoles] on already loaded data. */
fun resolvePingRoles(explicit: Long?, mapped: List<Pair<Long, Level>>, exists: (Long) -> Boolean): List<Long> {
    if (explicit != null) return listOf(explicit)
    return mapped.filter { (_, level) -> level == Level.MOD || level == Level.ADMIN }
        .map { it.first }.distinct().filter(exists).take(PING_ROLES_MAX)
}
