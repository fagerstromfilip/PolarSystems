package net.polarsystems.polarbot.settings

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import java.sql.Connection

/** Wrong type, unknown key or a value Discord would never send: the key the slash commands use for a forged value. */
internal const val ERR_BAD_VALUE = "err-internal"

/**
 * The body of [SettingsRegistry.apply], inside the caller's write transaction. The current state is read here, under the write
 * lock, so nothing can change it between the read and the write. Returns without writing when any change is refused.
 */
internal fun applyChanges(
    repos: Repos,
    info: GuildInfo,
    guild: Long,
    actorOf: LevelOf,
    changes: List<Change>,
    c: Connection,
): ApplyResult {
    val errors = LinkedHashMap<String, String>()
    val byKey = DEFINITIONS.associateBy { it.key }
    val d = Draft.load(repos, guild, info)
    val actorLevel = actorOf(d.orig.roleLevels)
    val wanted = ArrayList<Pair<Setting, Change>>()
    for (ch in changes) {
        val s = byKey[ch.key]
        when {
            s == null || s.write == null -> errors[ch.key] = ERR_BAD_VALUE
            actorLevel < s.level -> errors[ch.key] = ModException.InsufficientLevel(s.level).key
            else -> wanted += s to ch
        }
    }
    val before = wanted.associate { (s, _) -> s.key to diffText(s.read(d)) }
    for ((s, ch) in wanted) {
        try {
            d.touched += s.key
            s.write!!(d, ch.value)
        } catch (e: ModException) {
            errors[s.key] = e.key
        }
    }
    errors.putAll(d.finish())
    if (errors.isNotEmpty()) return ApplyResult.Rejected(errors)
    d.persist(repos, c)
    val diff = wanted.map { it.first }.distinctBy { it.key }.mapNotNull { s ->
        val old = before.getValue(s.key)
        val new = diffText(s.read(d))
        if (old == new) null else Diff(s.key, old, new)
    }
    return ApplyResult.Applied(diff)
}

/** Every ID (a channel, a role) mentioned anywhere in [e]: values, array items and object keys. */
private fun ids(e: JsonElement, out: MutableSet<Long>) {
    when (e) {
        is JsonObject -> e.forEach { (k, v) -> k.toLongOrNull()?.let(out::add); ids(v, out) }
        is JsonArray -> e.forEach { ids(it, out) }
        is JsonPrimitive -> e.longOrNull?.let(out::add)
    }
}

/**
 * What [GuildInfo] says about every ID in [changes] (and the stored welcome channel), asked now and frozen, so the answers do
 * not change in the middle of the transaction and nothing in it calls Discord.
 */
internal fun snapshotInfo(guild: Long, changes: List<Change>, stored: Long?, real: GuildInfo): GuildInfo {
    val all = HashSet<Long>().also { s -> changes.forEach { ids(it.value, s) }; stored?.let(s::add) }
    val channel = all.associateWith { real.channelExists(guild, it) }
    val role = all.associateWith { real.roleExists(guild, it) }
    val post = all.associateWith { real.canPost(guild, it) }
    return object : GuildInfo {
        override fun channelExists(guild: Long, id: Long) = channel[id] ?: false
        override fun canPost(guild: Long, id: Long) = post[id] ?: false
        override fun roleExists(guild: Long, id: Long) = role[id] ?: false
        override fun channels(guild: Long) = real.channels(guild)
        override fun roles(guild: Long) = real.roles(guild)
    }
}
