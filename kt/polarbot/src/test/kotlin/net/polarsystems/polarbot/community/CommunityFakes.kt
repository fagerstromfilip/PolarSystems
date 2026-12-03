package net.polarsystems.polarbot.community

import net.dv8tion.jda.api.Permission
import net.polarsystems.polarbot.db.RoleMenu
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.RoleInfo

const val GUILD = 10L
const val BOT = 500L
const val CHANNEL = 20L

/** A guild whose roles are: @everyone (id = guild, position 0), plus the ones a test adds. The bot has role [BOT_ROLE] (position 10, Manage Roles). */
const val BOT_ROLE = 900L

fun rolesView(
    vararg extra: Pair<Long, RoleInfo>,
    botPermissions: Long = Permission.MANAGE_ROLES.rawValue,
    botPosition: Long = 10,
): RolesView = RolesView(
    listOf(BOT_ROLE),
    mapOf(GUILD to RoleInfo(0, 0), BOT_ROLE to RoleInfo(botPosition, botPermissions)) + extra,
)

/** A role below the bot with no permission. */
fun plain(position: Long = 3) = RoleInfo(position, 0)

class FakeCommunity(var view: RolesView? = rolesView()) : CommunityGateway {
    override val botUserId: Long = BOT
    var guild: GuildInfo? = GuildInfo("Polar <Lounge>", 42)
    val memberRoles = HashMap<Long, List<Long>?>()
    val canPost = HashMap<Long, Boolean>().withDefault { true }
    val welcomes = ArrayList<Triple<Long, String, Long?>>()
    val added = ArrayList<Triple<Long, Long, String>>()
    val removed = ArrayList<Triple<Long, Long, String>>()
    val posted = ArrayList<RoleMenu>()
    val edited = ArrayList<RoleMenu>()
    val freshRequests = ArrayList<Boolean>()
    var nextMessageId = 700L
    var editResult = true
    var failAddFor = HashSet<Long>()
    var failRemoveFor = HashSet<Long>()
    var failPost: Throwable? = null
    var failAddAll: Throwable? = null

    override fun guildInfo(guild: Long): GuildInfo? = this.guild

    override suspend fun rolesView(guild: Long, fresh: Boolean): RolesView? {
        freshRequests += fresh
        return view
    }

    override suspend fun memberRoleIds(guild: Long, user: Long): List<Long>? = memberRoles[user]

    override suspend fun addRole(guild: Long, user: Long, role: Long, reason: String) {
        failAddAll?.let { throw it }
        if (role in failAddFor) throw ModException.BotMissingPermission()
        added += Triple(user, role, reason)
        memberRoles[user] = (memberRoles[user] ?: emptyList()) + role
    }

    override suspend fun removeRole(guild: Long, user: Long, role: Long, reason: String) {
        if (role in failRemoveFor) throw ModException.BotMissingPermission()
        removed += Triple(user, role, reason)
        memberRoles[user] = (memberRoles[user] ?: emptyList()) - role
    }

    override suspend fun canPost(guild: Long, channel: Long): Boolean = canPost.getValue(channel)

    override suspend fun postWelcome(channel: Long, text: String, mention: Long?) {
        failPost?.let { throw it }
        welcomes += Triple(channel, text, mention)
    }

    override suspend fun postMenu(channel: Long, menu: RoleMenu): Long {
        posted += menu
        return nextMessageId++
    }

    override suspend fun editMenu(menu: RoleMenu): Boolean {
        edited += menu
        return editResult
    }
}

class FakePress(
    override val customId: String = roleMenuCustomId(GUILD, 301),
    override val guildId: Long? = GUILD,
    override val channelId: Long = CHANNEL,
    override val messageId: Long = 700,
    override val messageAuthorId: Long = BOT,
    override val userId: Long? = 1,
    override val userName: String = "member",
    private val ackOk: Boolean = true,
) : SimplePress {
    val events = ArrayList<String>()
    val followups = ArrayList<String>()

    override suspend fun acknowledge(): Boolean {
        events += "ack"
        return ackOk
    }

    override suspend fun followup(text: String) {
        events += "followup"
        followups += text
    }
}
