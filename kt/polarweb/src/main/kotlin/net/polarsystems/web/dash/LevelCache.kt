package net.polarsystems.web.dash

import net.polarsystems.botapi.ApplyAnswer
import net.polarsystems.botapi.BotApiClient
import net.polarsystems.botapi.Change
import net.polarsystems.botapi.DirectoryAnswer
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.botapi.LevelAnswer
import net.polarsystems.botapi.SettingDto
import java.util.concurrent.ConcurrentHashMap

/** What the dashboard asks PolarBot. [BotApiClient] in production, a fake in tests. */
interface BotGateway {
    suspend fun level(guild: Long, user: Long): LevelAnswer
    suspend fun guilds(user: Long): List<GuildSummary>
    suspend fun settings(guild: Long, actor: Long): List<SettingDto>
    suspend fun applySettings(guild: Long, actor: Long, changes: List<Change>): ApplyAnswer
    suspend fun directory(guild: Long, actor: Long): DirectoryAnswer
    /** Everything PolarBot stores about [user], as the bot's own JSON. */
    suspend fun myData(user: Long): kotlinx.serialization.json.JsonObject
}

fun BotApiClient.gateway(): BotGateway = object : BotGateway {
    override suspend fun level(guild: Long, user: Long) = this@gateway.level(guild, user)
    override suspend fun guilds(user: Long) = this@gateway.guilds(user)
    override suspend fun settings(guild: Long, actor: Long) = this@gateway.settings(guild, actor)
    override suspend fun applySettings(guild: Long, actor: Long, changes: List<Change>) = this@gateway.applySettings(guild, actor, changes)
    override suspend fun directory(guild: Long, actor: Long) = this@gateway.directory(guild, actor)
    override suspend fun myData(user: Long) = this@gateway.myData(user)
}

private const val MAX_ENTRIES = 10_000

/**
 * The Discord servers where an account is ADMIN or more, kept for [ttlMs] per account and Discord ID so the server list
 * does not cost a round of bot calls on every visit. Only the list page uses it: the page of one server and every POST ask the
 * bot afresh, and the bot decides again on a change.
 */
class LevelCache(private val clock: () -> Long = System::currentTimeMillis, private val ttlMs: Long = 60_000) {
    private class Entry(val at: Long, val guilds: List<GuildSummary>)

    private val entries = ConcurrentHashMap<String, Entry>()

    suspend fun adminGuilds(accountId: ByteArray, discordId: Long, load: suspend () -> List<GuildSummary>): List<GuildSummary> {
        val key = key(accountId, discordId)
        val now = clock()
        entries[key]?.takeIf { now - it.at in 0 until ttlMs }?.let { return it.guilds }
        val fresh = load()
        if (entries.size >= MAX_ENTRIES) entries.clear()
        entries[key] = Entry(now, fresh)
        return fresh
    }

    fun invalidate(accountId: ByteArray) {
        val prefix = accountId.joinToString("") { "%02x".format(it) } + ":"
        entries.keys.removeIf { it.startsWith(prefix) }
    }

    private fun key(accountId: ByteArray, discordId: Long) = accountId.joinToString("") { "%02x".format(it) } + ":$discordId"
}
