package net.polarsystems.polarbot.internalapi

import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.polarsystems.polarbot.commands.botCanPost
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.permissions.effectiveLevel
import net.polarsystems.polarbot.permissions.effectivePermissions
import net.polarsystems.polarbot.settings.GuildInfo
import net.polarsystems.polarbot.settings.LevelOf

/** [Directory] over JDA's caches: a member is someone in the guild's member cache, the level comes from their live roles. */
class JdaDirectory(private val jda: JDA, private val roles: RolesRepo) : Directory {
    override fun level(guild: Long, user: Long): Level? = resolver(guild, user)?.invoke(roles.roleLevels(guild).toMap())

    override fun resolver(guild: Long, user: Long): LevelOf? {
        val m = jda.getGuildById(guild)?.getMemberById(user) ?: return null
        val perms = effectivePermissions(m)
        val memberRoles = m.roles.map { it.idLong }
        return { mapped -> effectiveLevel(perms, memberRoles, mapped.toList()) }
    }

    override fun guildExists(guild: Long) = jda.getGuildById(guild) != null

    override fun guilds(user: Long): List<GuildSummary> =
        jda.guilds.filter { it.getMemberById(user) != null }.map { GuildSummary(it.idLong, it.name, it.iconId) }

    override fun guildName(guild: Long) = jda.getGuildById(guild)?.name
}

/** [GuildInfo] over JDA's caches, for the settings registry. Only text and announcement channels count, as in the slash options. */
class JdaGuildInfo(private val jda: JDA) : GuildInfo {
    private fun channel(guild: Long, id: Long): GuildMessageChannel? =
        jda.getGuildById(guild)?.let { it.getTextChannelById(id) ?: it.getNewsChannelById(id) }

    override fun channelExists(guild: Long, id: Long) = channel(guild, id) != null
    override fun canPost(guild: Long, id: Long): Boolean {
        val c = channel(guild, id) ?: return false
        return botCanPost(c.guild.selfMember.getPermissions(c))
    }
    override fun roleExists(guild: Long, id: Long) = jda.getGuildById(guild)?.getRoleById(id) != null
    override fun channels(guild: Long) =
        jda.getGuildById(guild)?.let { g -> (g.textChannels + g.newsChannels).map { it.idLong to it.name } }.orEmpty()
    override fun roles(guild: Long) = jda.getGuildById(guild)?.roles?.map { it.idLong to it.name }.orEmpty()
}
