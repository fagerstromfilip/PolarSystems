package net.polarsystems.polarbot.logging

import net.dv8tion.jda.api.utils.data.DataObject

/* Raw gateway payloads => the inputs of GatewayLog.kt. Malformed payloads are ignored, never thrown on. */

// --- raw gateway payloads (JDA has no member or voice cache here, so these two are read from the raw events) ---

private fun DataObject.optStr(key: String): String? = if (isNull(key)) null else getString(key, null)

/** `GUILD_MEMBER_UPDATE`'s `d`; `null` if it lacks the fields (a malformed payload is ignored, never thrown on). */
internal fun parseMemberUpdate(d: DataObject): MemberUpdateInput? = try {
    val user = d.getObject("user")
    val roles = d.optArray("roles").map { arr -> (0 until arr.length()).map { arr.getUnsignedLong(it) } }.orElse(emptyList())
    MemberUpdateInput(
        d.getUnsignedLong("guild_id"),
        user.getUnsignedLong("id"),
        MemberState(d.optStr("nick"), d.optStr("avatar"), roles, user.getString("username"), user.optStr("avatar")),
    )
} catch (e: RuntimeException) {
    null
}

/** A voice state object (`VOICE_STATE_UPDATE`'s `d`, or an entry of `GUILD_CREATE.voice_states`, which has no `guild_id`). */
internal fun parseVoiceState(d: DataObject, guildId: Long? = null): VoiceUpdateInput? = try {
    val channel = if (d.isNull("channel_id")) null else d.getUnsignedLong("channel_id")
    val state = channel?.let {
        VoiceState(
            it,
            d.getBoolean("mute", false) || d.getBoolean("self_mute", false),
            d.getBoolean("deaf", false) || d.getBoolean("self_deaf", false),
        )
    }
    VoiceUpdateInput(guildId ?: d.getUnsignedLong("guild_id"), d.getUnsignedLong("user_id"), state)
} catch (e: RuntimeException) {
    null
}

// --- level 4, 7, 9 and 10 payloads ---

private fun DataObject.optLong(key: String): Long? = if (isNull(key)) null else getUnsignedLong(key)

private fun DataObject.optInt(key: String): Int? = if (isNull(key)) null else getInt(key)

/** `[{id, name}]` => (id, name) in order; entries without an id are skipped. */
private fun idNames(d: DataObject, key: String): List<Pair<Long, String>> =
    d.optArray(key).map { arr -> (0 until arr.length()).map { arr.getObject(it) }.map { it.getUnsignedLong("id") to it.getString("name", "") } }
        .orElse(emptyList())

internal fun parseRoleState(r: DataObject): RoleState {
    val colors = r.optObject("colors").map { "${it.optInt("primary_color") ?: 0}/${it.optInt("secondary_color")}/${it.optInt("tertiary_color")}" }
        .orElseGet { "${r.optInt("color") ?: 0}/null/null" }
    return RoleState(
        r.getString("name", ""), colors, r.getString("permissions", "0"), r.getBoolean("hoist", false),
        r.getBoolean("mentionable", false), r.optStr("icon"), r.optStr("unicode_emoji"),
    )
}

internal fun parseChannelState(c: DataObject): ChannelState {
    val overwrites = c.optArray("permission_overwrites").map { arr ->
        (0 until arr.length()).joinToString(",") {
            val o = arr.getObject(it)
            "${o.getString("id", "")}:${o.getInt("type", 0)}:${o.getString("allow", "0")}:${o.getString("deny", "0")}"
        }
    }.orElse("")
    return ChannelState(
        c.optStr("name"), c.optStr("topic"), c.getBoolean("nsfw", false), c.optInt("rate_limit_per_user") ?: 0, overwrites,
        c.optLong("parent_id"), "${c.optInt("bitrate")}/${c.optInt("user_limit")}",
    )
}

/** `GUILD_CREATE`'s roles, channels, name, emojis and stickers. */
internal fun parseServerSeed(d: DataObject): ServerSeed {
    fun objects(key: String) = d.optArray(key).map { arr -> (0 until arr.length()).map { arr.getObject(it) } }.orElse(emptyList())
    return ServerSeed(
        d.optStr("name"),
        objects("roles").associate { it.getUnsignedLong("id") to parseRoleState(it) },
        objects("channels").associate { it.getUnsignedLong("id") to parseChannelState(it) },
        idNames(d, "emojis"),
        idNames(d, "stickers"),
    )
}

/** The `communication_disabled_until` change of an audit entry's `changes`, if it has one (`new_value` absent or null = removed). */
private fun timeoutChange(d: DataObject): TimeoutChange? {
    val changes = d.optArray("changes").orElse(null) ?: return null
    for (i in 0 until changes.length()) {
        val c = changes.getObject(i)
        if (c.getString("key", "") != "communication_disabled_until") continue
        return TimeoutChange(c.optStr("new_value")?.let { java.time.OffsetDateTime.parse(it).toEpochSecond() })
    }
    return null
}

/** `GUILD_AUDIT_LOG_ENTRY_CREATE`: the guild and the entry. */
internal fun parseAudit(d: DataObject): Pair<Long, AuditEntryInput>? = try {
    d.getUnsignedLong("guild_id") to
        AuditEntryInput(d.getInt("action_type"), d.optLong("target_id"), d.optLong("user_id"), d.optStr("reason"), timeoutChange(d))
} catch (e: RuntimeException) {
    null
}


/** Runs [block] on a payload, ignoring (never throwing on) a malformed one. */
private inline fun lenient(block: () -> Unit) {
    try {
        block()
    } catch (e: RuntimeException) {
        // malformed payload: ignored
    }
}

/** A role or channel id of a custom-emoji reaction is optional; a Unicode emoji needs its name. */
private fun reactionEmoji(d: DataObject): Pair<String, Long?>? {
    val emoji = d.getObject("emoji")
    val id = emoji.optLong("id")
    val label = emojiLabel(id, emoji.optStr("name")) ?: return null
    return label to id
}

private fun userId(d: DataObject): Long? = d.optObject("user").map { it.getUnsignedLong("id") }.orElse(null)

/**
 * Raw gateway event => the handler. The type decides the mapping (Rust `map_event`); events of a guild that cannot post
 * them are not even parsed ([GatewayLogHandler.cannotLog]); a malformed payload is ignored.
 */
internal fun routeRaw(h: GatewayLogHandler, type: String, d: DataObject) = lenient {
    // Member updates and voice states are tracked whatever the level (Task 4); the rest is cheap to skip first.
    when (type) {
        "GUILD_MEMBER_UPDATE" -> parseMemberUpdate(d)?.let(h::onMemberUpdate)
        "VOICE_STATE_UPDATE" -> parseVoiceState(d)?.let(h::onVoiceUpdate)
        "GUILD_CREATE" -> {
            val guild = d.getUnsignedLong("id")
            val states = d.optArray("voice_states").map { arr ->
                (0 until arr.length()).mapNotNull { parseVoiceState(arr.getObject(it), guild) }
            }.orElse(emptyList())
            h.seedVoice(guild, states)
            h.seedServer(guild, parseServerSeed(d))
        }
        "GUILD_AUDIT_LOG_ENTRY_CREATE" -> parseAudit(d)?.let { (guild, entry) -> if (!h.cannotLog(guild, GatewayHint.MODERATION)) h.onAudit(guild, entry) }
        "AUTO_MODERATION_ACTION_EXECUTION" -> {
            val guild = d.getUnsignedLong("guild_id")
            if (!h.cannotLog(guild, GatewayHint.MODERATION)) {
                h.onAutoMod(
                    guild, d.getUnsignedLong("user_id"), d.optLong("channel_id"), d.getUnsignedLong("rule_id"),
                    d.getObject("action").getInt("type"), d.optStr("matched_content"),
                )
            }
        }
        "GUILD_ROLE_CREATE" -> d.getObject("role").let { h.onRoleCreate(d.getUnsignedLong("guild_id"), it.getUnsignedLong("id"), parseRoleState(it)) }
        "GUILD_ROLE_UPDATE" -> d.getObject("role").let { h.onRoleUpdate(d.getUnsignedLong("guild_id"), it.getUnsignedLong("id"), parseRoleState(it)) }
        "GUILD_ROLE_DELETE" -> h.onRoleDelete(d.getUnsignedLong("guild_id"), d.getUnsignedLong("role_id"))
        "CHANNEL_CREATE" -> d.optLong("guild_id")?.let { h.onChannelCreated(it, d.getUnsignedLong("id"), parseChannelState(d)) }
        "CHANNEL_UPDATE" -> d.optLong("guild_id")?.let { h.onChannelUpdated(it, d.getUnsignedLong("id"), parseChannelState(d)) }
        "CHANNEL_DELETE" -> d.optLong("guild_id")?.let { h.onChannelDeleted(it, d.getUnsignedLong("id"), parseChannelState(d)) }
        "GUILD_UPDATE" -> h.onGuildUpdate(d.getUnsignedLong("id"), d.getString("name"))
        "GUILD_EMOJIS_UPDATE" -> h.onEmojisUpdate(d.getUnsignedLong("guild_id"), idNames(d, "emojis"))
        "GUILD_STICKERS_UPDATE" -> h.onStickersUpdate(d.getUnsignedLong("guild_id"), idNames(d, "stickers"))
        "WEBHOOKS_UPDATE" -> h.onWebhooksUpdate(d.getUnsignedLong("guild_id"), d.getUnsignedLong("channel_id"))
        "MESSAGE_REACTION_ADD", "MESSAGE_REACTION_REMOVE" -> d.optLong("guild_id")?.let { guild ->
            if (h.cannotLog(guild, GatewayHint.ACTIVITY)) return@let
            val (emoji, emojiId) = reactionEmoji(d) ?: return@let
            h.onReaction(
                guild, d.getUnsignedLong("channel_id"), d.getUnsignedLong("message_id"), d.getUnsignedLong("user_id"),
                emoji, emojiId, type == "MESSAGE_REACTION_ADD",
            )
        }
        "THREAD_CREATE", "THREAD_UPDATE" -> d.optLong("guild_id")?.let { guild ->
            if (h.cannotLog(guild, GatewayHint.ACTIVITY)) return@let
            h.onThread(
                guild, d.getUnsignedLong("id"), d.optLong("parent_id"),
                if (type == "THREAD_CREATE") ChangeKind.CREATE else ChangeKind.UPDATE, d.optStr("name"),
            )
        }
        "THREAD_DELETE" -> d.getUnsignedLong("guild_id").let { guild ->
            if (!h.cannotLog(guild, GatewayHint.ACTIVITY)) h.onThread(guild, d.getUnsignedLong("id"), d.getUnsignedLong("parent_id"), ChangeKind.DELETE, null)
        }
        "CHANNEL_PINS_UPDATE" -> d.optLong("guild_id")?.let { guild ->
            if (!h.cannotLog(guild, GatewayHint.ACTIVITY)) h.onPins(guild, d.getUnsignedLong("channel_id"))
        }
        "PRESENCE_UPDATE" -> d.optLong("guild_id")?.let { guild ->
            if (h.cannotLog(guild, GatewayHint.EVERYTHING)) return@let
            val status = d.getString("status")
            if (status !in PRESENCE_STATUSES) return@let
            val first = d.optArray("activities").filter { it.length() > 0 }.map { it.getObject(0) }.orElse(null)
            // A custom status (type 4) keeps its text in `state`.
            val activity = first?.let { a -> if (a.getInt("type", 0) == 4 && !a.isNull("state")) a.getString("state") else a.getString("name") }
            h.onPresence(guild, userId(d) ?: return@let, status, activity)
        }
        "TYPING_START" -> d.optLong("guild_id")?.let { guild ->
            if (!h.cannotLog(guild, GatewayHint.EVERYTHING)) h.onTyping(guild, d.getUnsignedLong("channel_id"), d.getUnsignedLong("user_id"))
        }
        "INTERACTION_CREATE" -> d.optLong("guild_id")?.let { guild ->
            if (h.cannotLog(guild, GatewayHint.EVERYTHING)) return@let
            val data = d.optObject("data").orElse(null) ?: return@let
            // Commands (and their autocomplete): the name; components and modals: the custom_id prefix, never its state.
            val name = when (d.getInt("type")) {
                2, 4 -> "/" + data.getString("name")
                3, 5 -> customIdPrefix(data.getString("custom_id"))
                else -> return@let
            }
            val user = d.optObject("member").map { userId(it) }.orElse(null) ?: d.optObject("user").map { it.getUnsignedLong("id") }.orElse(null) ?: return@let
            val channel = d.optObject("channel").map { it.getUnsignedLong("id") }.orElse(null) ?: d.optLong("channel_id")
            h.onInteraction(guild, user, channel, name)
        }
        else -> d.optLong("guild_id")?.let { guild ->
            if (type in RAW_NEVER_EXTRA) return@let
            // Log everything: every other guild event, as name + channel + ids. Otherwise only the known "other" events (level 10).
            if (h.mayLogEverything(guild)) h.onEverythingGateway(guild, type, d.optLong("channel_id"), rawIds(d))
            else if (type in OTHER_GATEWAY_EVENTS && !h.cannotLog(guild, GatewayHint.EVERYTHING)) h.onOtherGateway(guild, type, d.optLong("channel_id"))
        }
    }
}
