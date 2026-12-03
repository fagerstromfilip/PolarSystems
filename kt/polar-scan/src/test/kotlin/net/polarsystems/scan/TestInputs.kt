package net.polarsystems.scan

internal val NO_LISTS = GuildLists(emptySet(), emptySet(), false)

internal fun lists(allow: Set<String> = emptySet(), block: Set<String> = emptySet(), allowInvites: Boolean = false) =
    GuildLists(allow, block, allowInvites)

internal fun msg(
    content: String,
    guild: Long = 1,
    author: Long = 42,
    channel: Long = 1,
    id: Long = 1,
    files: List<String> = emptyList(),
    accountCreatedAt: Long = 0,
    joinedAt: Long? = null,
) = MessageInput(
    guildId = guild, channelId = channel, messageId = id, authorId = author, content = content,
    attachmentNames = files, accountCreatedAt = accountCreatedAt, joinedAt = joinedAt,
    mentionCount = 0, roleMentionCount = 0, isEdit = false, priorPunishments = 0,
)
