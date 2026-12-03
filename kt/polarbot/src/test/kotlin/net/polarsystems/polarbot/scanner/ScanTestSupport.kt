package net.polarsystems.polarbot.scanner

import net.dv8tion.jda.api.Permission
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.RoleInfo
import java.time.Instant
import java.util.Collections

const val G = 10L
const val OWNER = 1L
const val BOT = 2L
const val BOT_ROLE = 200L
const val LOW_ROLE = 100L
const val HIGH_ROLE = 300L

/** The base guild message of the Rust pipeline tests. */
fun baseMessage(
    id: Long = 1_100_000_000_000_000_000,
    author: Long = 175_928_847_299_117_063,
    content: String = "hello <@1> <@&2> world",
    channel: Long = 20,
) = ScanMessage(
    id = id,
    channelId = channel,
    guildId = G,
    authorId = author,
    content = content,
    memberRoles = listOf(7),
    joinedAt = 1_792_490_400,
    mentionCount = 1,
    roleMentionCount = 1,
)

/** A scripted gateway recording every call. */
class FakeScanGateway : ScanGateway {
    override val botUserId = BOT
    var owner: Long? = OWNER
    val channels = mutableMapOf<Long, ChannelInfo>()
    val memberRoles = mutableMapOf<Long, List<Long>?>(BOT to listOf(BOT_ROLE))

    /** The raw roles of any member not listed in [memberRoles]. */
    var defaultMemberRoles: List<Long>? = emptyList()
    var cachedRoles = mapOf(7L to RoleInfo(1, 0), 8L to RoleInfo(1, 0), LOW_ROLE to RoleInfo(1, 0), BOT_ROLE to RoleInfo(9, 0), HIGH_ROLE to RoleInfo(12, 0))
    var freshRoles = cachedRoles
    var deleteFails: ModException? = null
    var punishFails: ModException? = null
    val permissionBits = mutableMapOf<Long, Long>()

    val calls = Collections.synchronizedList(mutableListOf<String>())
    val deleted = Collections.synchronizedList(mutableListOf<Triple<Long, Long, String>>())
    val timeouts = Collections.synchronizedList(mutableListOf<Triple<Long, Instant, String>>())
    val kicks = Collections.synchronizedList(mutableListOf<Pair<Long, String>>())
    val bans = Collections.synchronizedList(mutableListOf<Pair<Long, String>>())

    override fun guildOwnerId(guildId: Long) = owner

    override fun cachedPermissions(guildId: Long, roles: List<Long>): Set<Permission> =
        Permission.getPermissions(roles.fold(0L) { acc, r -> acc or (permissionBits[r] ?: 0L) })

    override fun cachedThreadParent(channelId: Long): Long? = channels[channelId]?.takeIf { it.isThread }?.parentId

    override suspend fun channelInfo(channelId: Long) = channels[channelId]

    override suspend fun memberRoleIds(guildId: Long, userId: Long): List<Long>? = (if (userId in memberRoles) memberRoles[userId] else defaultMemberRoles).also { calls += "member:$userId" }

    override suspend fun roles(guildId: Long, fresh: Boolean): Map<Long, RoleInfo> {
        calls += if (fresh) "rolesFresh" else "roles"
        return if (fresh) freshRoles else cachedRoles
    }

    /** Full member records, by user; a user not listed here is built from [memberRoles]/[defaultMemberRoles]. */
    val members = mutableMapOf<Long, MemberInfo?>()
    var userNameList: List<String> = emptyList()
    val unbans = Collections.synchronizedList(mutableListOf<Pair<Long, String>>())
    val untimeouts = Collections.synchronizedList(mutableListOf<Pair<Long, String>>())
    var banned = true

    /** The fresh buttons of a card by message id; absent = unreadable. Tests update it like Discord would. */
    val freshComponents = mutableMapOf<Long, List<ComponentRow>>()
    val posted = Collections.synchronizedList(mutableListOf<Pair<Long, Card>>())

    /** Runs before every Discord write of a button action (tests hold a press here). */
    var onWrite: suspend () -> Unit = {}

    override suspend fun member(guildId: Long, userId: Long): MemberInfo? =
        if (userId in members) members[userId] else memberRoleIds(guildId, userId)?.let { MemberInfo(it, null, emptyList()) }

    override suspend fun userNames(userId: Long) = userNameList

    override suspend fun unban(guildId: Long, target: Long, auditReason: String): Boolean {
        onWrite()
        punishFails?.let { throw it }
        if (!banned) return false
        unbans += target to auditReason
        return true
    }

    override suspend fun untimeout(guildId: Long, target: Long, auditReason: String) {
        onWrite()
        punishFails?.let { throw it }
        untimeouts += target to auditReason
    }

    override suspend fun cardComponents(channelId: Long, messageId: Long) = freshComponents[messageId]

    override suspend fun postCard(channelId: Long, card: Card) {
        posted += channelId to card
    }

    override suspend fun deleteMessage(channelId: Long, messageId: Long, auditReason: String) {
        deleteFails?.let { throw it }
        deleted += Triple(channelId, messageId, auditReason)
    }

    override suspend fun timeout(guildId: Long, target: Long, until: Instant, auditReason: String) {
        punishFails?.let { throw it }
        timeouts += Triple(target, until, auditReason)
    }

    override suspend fun kick(guildId: Long, target: Long, auditReason: String) {
        punishFails?.let { throw it }
        kicks += target to auditReason
    }

    override suspend fun ban(guildId: Long, target: Long, auditReason: String) {
        punishFails?.let { throw it }
        bans += target to auditReason
    }
}
