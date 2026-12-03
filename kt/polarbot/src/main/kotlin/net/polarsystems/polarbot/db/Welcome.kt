package net.polarsystems.polarbot.db

import java.sql.Connection

/** Longest welcome message, in Unicode code points. */
const val WELCOME_MESSAGE_MAX_CHARS = 1000

/** The message as `/welcome set` stores it (trimmed); `null` when it is empty or longer than [WELCOME_MESSAGE_MAX_CHARS] code points. */
fun checkedWelcomeMessage(message: String): String? {
    val m = message.trim()
    return m.takeUnless { it.isEmpty() || it.codePointCount(0, it.length) > WELCOME_MESSAGE_MAX_CHARS }
}

/** `/welcome` as stored (`welcome_settings`, migration 0010). Defaults for a guild without a row: nothing configured. */
data class WelcomeSettings(
    /** `null` until `/welcome set`. */
    val channelId: Long? = null,
    val message: String? = null,
    /** The role every new (non-bot) member gets; independent of [enabled]. */
    val autoroleId: Long? = null,
    /** The welcome message is posted (needs [channelId] and [message]). */
    val enabled: Boolean = false,
) {
    /** The message and channel to post, when the welcome message is on. */
    val postTarget: Pair<Long, String>? get() = if (enabled && channelId != null && message != null) channelId to message else null
}

/** `/welcome` (`welcome_settings`, migration 0010): server settings, not personal data. */
class WelcomeRepo(private val db: Db) {
    /** Missing row => defaults; writes nothing. */
    fun settings(guild: Long): WelcomeSettings = db.read { c ->
        c.queryOne("SELECT channel_id, message, autorole_id, enabled FROM welcome_settings WHERE guild_id = ?", guild) {
            WelcomeSettings(
                it.longOrNull(1)?.let { v -> idFromDb(v, "welcome_settings.channel_id") },
                it.getString(2),
                it.longOrNull(3)?.let { v -> idFromDb(v, "welcome_settings.autorole_id") },
                it.getLong(4) != 0L,
            )
        }
    } ?: WelcomeSettings()

    /** `/welcome set`: stores [channel] and [message] (trimmed, 1..[WELCOME_MESSAGE_MAX_CHARS] characters) and turns the message on. */
    fun set(guild: Long, channel: Long, message: String) {
        val m = message.trim()
        require(m.isNotEmpty()) { "the welcome message cannot be empty" }
        require(m.codePointCount(0, m.length) <= WELCOME_MESSAGE_MAX_CHARS) { "the welcome message is at most $WELCOME_MESSAGE_MAX_CHARS characters" }
        db.tx { c ->
            c.execute(
                """INSERT INTO welcome_settings (guild_id, channel_id, message, enabled) VALUES (?, ?, ?, 1)
                   ON CONFLICT(guild_id) DO UPDATE SET channel_id = excluded.channel_id, message = excluded.message, enabled = 1""",
                guild, channel, m,
            )
        }
    }

    /** `/welcome off`: stops posting (the text stays). Returns whether it was on. */
    fun disable(guild: Long): Boolean = db.tx { c ->
        c.execute("UPDATE welcome_settings SET enabled = 0 WHERE guild_id = ? AND enabled = 1", guild) > 0
    }

    /** Replaces the whole row in the caller's transaction (the settings registry applies several changes in one). */
    internal fun write(c: Connection, guild: Long, s: WelcomeSettings) {
        c.execute(
            """INSERT INTO welcome_settings (guild_id, channel_id, message, autorole_id, enabled) VALUES (?, ?, ?, ?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET channel_id = excluded.channel_id, message = excluded.message,
                 autorole_id = excluded.autorole_id, enabled = excluded.enabled""",
            guild, s.channelId, s.message, s.autoroleId, if (s.enabled) 1 else 0,
        )
    }

    /** `/welcome autorole` (a role) or `autorole-off` (`null`); upserts the row. */
    fun setAutorole(guild: Long, role: Long?) {
        db.tx { setAutorole(it, guild, role) }
    }

    /** [setAutorole] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun setAutorole(c: Connection, guild: Long, role: Long?) {
        c.execute(
            """INSERT INTO welcome_settings (guild_id, autorole_id) VALUES (?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET autorole_id = excluded.autorole_id""",
            guild, role,
        )
    }

    /** A deleted role stops being the auto-role; true when it was. */
    fun clearAutoroleIf(guild: Long, role: Long): Boolean = db.tx { c ->
        c.execute("UPDATE welcome_settings SET autorole_id = NULL WHERE guild_id = ? AND autorole_id = ?", guild, role) > 0
    }

    /** A deleted channel stops being the welcome channel (the message is switched off); true when it was. */
    fun clearChannelIf(guild: Long, channel: Long): Boolean = db.tx { c ->
        c.execute("UPDATE welcome_settings SET channel_id = NULL, enabled = 0 WHERE guild_id = ? AND channel_id = ?", guild, channel) > 0
    }
}
