package net.polarsystems.polarbot.db

/** The Discord side of one game server in one guild (`game_channels`, migration 0011); a `null` id is a channel that is missing. */
data class GameChannels(
    val guild: Long,
    val game: String,
    val category: Long? = null,
    val console: Long? = null,
    val logs: Long? = null,
    val chat: Long? = null,
    val status: Long? = null,
    val statusMessage: Long? = null,
    /** Chat and status are visible to everyone (else to staff only). */
    val public: Boolean = true,
    /** The webhook in [chat] that shows game chat as the player (its token is fetched from Discord, never stored). */
    val chatWebhook: Long? = null,
)

/** `/server setup`: which channels belong to which game. */
class GameChannelsRepo(private val db: Db) {
    private val cols = "guild_id, game_id, category_id, console_id, logs_id, chat_id, status_id, status_message_id, public, chat_webhook_id"

    private fun java.sql.ResultSet.row() = GameChannels(
        idFromDb(getLong(1), "game_channels.guild_id"), getString(2), longOrNull(3), longOrNull(4), longOrNull(5),
        longOrNull(6), longOrNull(7), longOrNull(8), getLong(9) != 0L, longOrNull(10),
    )

    fun get(guild: Long, game: String): GameChannels? =
        db.read { c -> c.queryOne("SELECT $cols FROM game_channels WHERE guild_id = ? AND game_id = ?", guild, game) { it.row() } }

    fun forGuild(guild: Long): List<GameChannels> =
        db.read { c -> c.queryList("SELECT $cols FROM game_channels WHERE guild_id = ? ORDER BY game_id", guild) { it.row() } }

    fun all(): List<GameChannels> =
        db.read { c -> c.queryList("SELECT $cols FROM game_channels") { it.row() } }

    /** Every guild that set [game] up. */
    fun forGame(game: String): List<GameChannels> =
        db.read { c -> c.queryList("SELECT $cols FROM game_channels WHERE game_id = ?", game) { it.row() } }

    fun put(g: GameChannels) {
        db.tx { c ->
            c.execute(
                """INSERT INTO game_channels ($cols) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                   ON CONFLICT(guild_id, game_id) DO UPDATE SET category_id = excluded.category_id, console_id = excluded.console_id,
                     logs_id = excluded.logs_id, chat_id = excluded.chat_id, status_id = excluded.status_id,
                     status_message_id = excluded.status_message_id, public = excluded.public, chat_webhook_id = excluded.chat_webhook_id""",
                g.guild, g.game, g.category, g.console, g.logs, g.chat, g.status, g.statusMessage, if (g.public) 1 else 0, g.chatWebhook,
            )
        }
    }

    /** A server got a new id (release channel switch): its row moves; if [new] already has one, the old row is just dropped. Idempotent. */
    fun rekey(guild: Long, old: String, new: String) {
        db.tx { c ->
            if (c.queryOne("SELECT 1 FROM game_channels WHERE guild_id = ? AND game_id = ?", guild, new) { 1 } != null) c.execute("DELETE FROM game_channels WHERE guild_id = ? AND game_id = ?", guild, old)
            else c.execute("UPDATE game_channels SET game_id = ? WHERE guild_id = ? AND game_id = ?", new, guild, old)
        }
    }

    /** `/server remove`: forgets the link; returns whether there was one. */
    fun remove(guild: Long, game: String): Boolean =
        db.tx { c -> c.execute("DELETE FROM game_channels WHERE guild_id = ? AND game_id = ?", guild, game) > 0 }
}

/** `/server icon`: a server's 64x64 PNG (`game_icons`, migration 0015), shown as the thumbnail of its status embed. */
class GameIconRepo(private val db: Db) {
    fun get(guild: Long, game: String): ByteArray? =
        db.read { c -> c.queryOne("SELECT png FROM game_icons WHERE guild_id = ? AND game_id = ?", guild, game) { it.getBytes(1) } }

    /** Moves the icon to [new] (a channel switch); an icon already there wins. */
    fun rekey(guild: Long, old: String, new: String) {
        db.tx { c ->
            if (c.queryOne("SELECT 1 FROM game_icons WHERE guild_id = ? AND game_id = ?", guild, new) { 1 } != null) c.execute("DELETE FROM game_icons WHERE guild_id = ? AND game_id = ?", guild, old)
            else c.execute("UPDATE game_icons SET game_id = ? WHERE guild_id = ? AND game_id = ?", new, guild, old)
        }
    }

    fun put(guild: Long, game: String, png: ByteArray) {
        db.tx { c -> c.execute("INSERT INTO game_icons (guild_id, game_id, png) VALUES (?, ?, ?) ON CONFLICT(guild_id, game_id) DO UPDATE SET png = excluded.png", guild, game, png) }
    }
}

/** What the game `#logs` channels of a guild show; a bit set over [GameLogType]. */
enum class GameLogType(val bit: Int, val id: String) {
    JOIN(1, "join"), LEAVE(2, "leave"), STATE(4, "state"), MODERATION(8, "moderation"), SCAN(16, "scan"), CHAT_JOINS(32, "chat-joins"),
    DEATHS(64, "deaths"), ADVANCEMENTS(128, "advancements"), COMMANDS(256, "commands"), WORLD(512, "world"),
    KICKS_BANS(1024, "kicks-bans"), LIFECYCLE(2048, "lifecycle"), CHAT_DEATHS(4096, "chat-deaths"), CHAT_ADVANCEMENTS(8192, "chat-advancements");

    companion object {
        /** What a guild without a row shows: everything except `commands`. */
        const val ALL = 16383 - 256
        fun of(id: String): GameLogType? = entries.firstOrNull { it.id == id }
    }
}

/** `/server logs` (`game_log_settings`, migrations 0014 and 0015). */
class GameLogRepo(private val db: Db) {
    /** The enabled events of [guild]; everything without a row. */
    fun events(guild: Long): Int = db.read { c -> c.queryOne("SELECT events FROM game_log_settings WHERE guild_id = ?", guild) { it.getInt(1) } } ?: GameLogType.ALL

    /** One statement, so two Admins switching different events at once don't lose one. */
    fun set(guild: Long, type: GameLogType, on: Boolean) {
        db.tx { c ->
            if (on) c.execute("INSERT INTO game_log_settings (guild_id, events) VALUES (?, ?) ON CONFLICT(guild_id) DO UPDATE SET events = events | ?", guild, GameLogType.ALL or type.bit, type.bit)
            else c.execute("INSERT INTO game_log_settings (guild_id, events) VALUES (?, ?) ON CONFLICT(guild_id) DO UPDATE SET events = events & ?", guild, GameLogType.ALL and type.bit.inv(), type.bit.inv())
        }
    }
}
