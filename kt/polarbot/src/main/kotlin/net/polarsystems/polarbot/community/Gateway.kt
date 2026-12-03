package net.polarsystems.polarbot.community

import net.polarsystems.polarbot.db.RoleMenu

/** A guild's name and member count as the welcome message needs them. */
data class GuildInfo(val name: String, val memberCount: Int)

/**
 * Every Discord call the welcome message and role menus make. [JdaCommunityGateway] is the real one; tests use a fake.
 * Implementations throw [net.polarsystems.polarbot.moderation.ModException] (already mapped); cancellation is not mapped.
 */
interface CommunityGateway {
    val botUserId: Long

    /** `null` when the guild is not available. */
    fun guildInfo(guild: Long): GuildInfo?

    /** The roles and the bot's role ids: from the cache, or with [fresh] over HTTP. `null` when the guild is not available. */
    suspend fun rolesView(guild: Long, fresh: Boolean): RolesView?

    /** The RAW role ids of [user] over HTTP; `null` when they are not in the guild. */
    suspend fun memberRoleIds(guild: Long, user: Long): List<Long>?

    suspend fun addRole(guild: Long, user: Long, role: Long, reason: String)

    suspend fun removeRole(guild: Long, user: Long, role: Long, reason: String)

    /** Whether the bot can view [channel] and post messages and embeds in it (a channel of [guild]). */
    suspend fun canPost(guild: Long, channel: Long): Boolean

    /** Posts [text] in [channel]; no mention pings, except [mention] (one user) when given. */
    suspend fun postWelcome(channel: Long, text: String, mention: Long?)

    /** Posts the menu (embed, and its select menu when it has roles) and returns the message id. */
    suspend fun postMenu(channel: Long, menu: RoleMenu): Long

    /** Re-renders the menu's message; `false` when the message no longer exists. */
    suspend fun editMenu(menu: RoleMenu): Boolean
}
