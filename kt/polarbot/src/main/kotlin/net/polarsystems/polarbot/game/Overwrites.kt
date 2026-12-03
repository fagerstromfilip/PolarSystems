package net.polarsystems.polarbot.game

import net.dv8tion.jda.api.Permission

enum class ChannelKind(val slug: String) { CONSOLE("console"), LOGS("logs"), CHAT("chat"), STATUS("status") }

/** One permission overwrite on a game channel: [id] is a role, or the bot's member when [role] is false. */
data class Overwrite(val id: Long, val role: Boolean, val allow: Set<Permission>, val deny: Set<Permission>)

private val VIEW = Permission.VIEW_CHANNEL
private val READ = setOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY)
private val WRITE = READ + Permission.MESSAGE_SEND

/**
 * The overwrites a game channel gets. [mods] are the roles at level Mod or above, [admins] those at Admin or above (`/perms`).
 * - console: only Admin roles (and the bot) see it; nobody else, so nothing is run for them and they can't read the output;
 * - logs: Mod roles read, nobody writes (the bot does);
 * - chat: [public] everyone reads and writes, else Mod roles only;
 * - status: [public] everyone reads, else Mod roles only; nobody writes.
 * Roles are looked up when the setup runs: change `/perms` later and run `/server setup` again to repair the channels.
 */
fun overwrites(kind: ChannelKind, public: Boolean, everyone: Long, bot: Long, mods: Collection<Long>, admins: Collection<Long>): List<Overwrite> {
    val self = Overwrite(bot, false, WRITE, emptySet())
    val roles = when (kind) {
        ChannelKind.CONSOLE -> listOf(Overwrite(everyone, true, emptySet(), setOf(VIEW, Permission.MESSAGE_SEND))) +
            admins.map { Overwrite(it, true, WRITE, emptySet()) }
        ChannelKind.LOGS -> listOf(Overwrite(everyone, true, emptySet(), setOf(VIEW, Permission.MESSAGE_SEND))) +
            mods.map { Overwrite(it, true, READ, setOf(Permission.MESSAGE_SEND)) }
        ChannelKind.CHAT ->
            if (public) listOf(Overwrite(everyone, true, WRITE, emptySet()))
            else listOf(Overwrite(everyone, true, emptySet(), setOf(VIEW, Permission.MESSAGE_SEND))) + mods.map { Overwrite(it, true, WRITE, emptySet()) }
        ChannelKind.STATUS ->
            if (public) listOf(Overwrite(everyone, true, READ, setOf(Permission.MESSAGE_SEND)))
            else listOf(Overwrite(everyone, true, emptySet(), setOf(VIEW, Permission.MESSAGE_SEND))) + mods.map { Overwrite(it, true, READ, setOf(Permission.MESSAGE_SEND)) }
    }
    return (roles + self).distinctBy { it.id }
}
