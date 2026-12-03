package net.polarsystems.polarbot.db

import org.slf4j.LoggerFactory

/**
 * A guild's OAuth authorization (`guild_oauth`, `migrations/0004_oauth.sql`; Rust `db/oauth.rs`).
 * The refresh token is only ever stored encrypted (see `web/OAuth.kt`).
 */
class GuildOAuth(
    val guildId: Long,
    /** AES-256-GCM ciphertext (with tag) of the refresh token. */
    val encryptedRefreshToken: ByteArray,
    val nonce: ByteArray,
    val authorizedBy: Long,
    val scope: String,
    /** Unix seconds. */
    val updatedAt: Long,
) {
    override fun equals(other: Any?): Boolean = other is GuildOAuth &&
        guildId == other.guildId && encryptedRefreshToken.contentEquals(other.encryptedRefreshToken) &&
        nonce.contentEquals(other.nonce) && authorizedBy == other.authorizedBy && scope == other.scope &&
        updatedAt == other.updatedAt

    override fun hashCode(): Int = guildId.hashCode() * 31 + encryptedRefreshToken.contentHashCode()

    // The ciphertext is not secret without the key, but keep it out of logs anyway.
    override fun toString(): String =
        "GuildOAuth(guildId=$guildId, authorizedBy=$authorizedBy, scope=$scope, updatedAt=$updatedAt, ..)"
}

class OAuthRepo(private val db: Db) {
    private val log = LoggerFactory.getLogger(OAuthRepo::class.java)

    fun guildOAuth(guild: Long): GuildOAuth? = db.read { c ->
        c.queryOne(
            """SELECT guild_id, encrypted_refresh_token, nonce, authorized_by, scope, updated_at
               FROM guild_oauth WHERE guild_id = ?""",
            guild,
        ) { rs ->
            GuildOAuth(
                guildId = idFromDb(rs.getLong(1), "guild_oauth.guild_id"),
                encryptedRefreshToken = rs.getBytes(2) ?: ByteArray(0),
                nonce = rs.getBytes(3) ?: ByteArray(0),
                authorizedBy = idFromDb(rs.getLong(4), "guild_oauth.authorized_by"),
                scope = rs.getString(5),
                updatedAt = rs.getLong(6),
            )
        }
    }

    fun upsertGuildOAuth(row: GuildOAuth) {
        db.tx { c ->
            c.execute(
                """INSERT INTO guild_oauth
                     (guild_id, encrypted_refresh_token, nonce, authorized_by, scope, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?)
                   ON CONFLICT(guild_id) DO UPDATE SET
                     encrypted_refresh_token = excluded.encrypted_refresh_token,
                     nonce = excluded.nonce,
                     authorized_by = excluded.authorized_by,
                     scope = excluded.scope,
                     updated_at = excluded.updated_at""",
                row.guildId, row.encryptedRefreshToken, row.nonce, row.authorizedBy, row.scope, row.updatedAt,
            )
        }
    }

    /**
     * Replaces the stored refresh token only if it is still [oldCiphertext] (compare and swap), so a refresh racing
     * a new authorization never overwrites the newer token. Returns whether the row was updated.
     */
    fun replaceGuildOAuthToken(
        guild: Long,
        oldCiphertext: ByteArray,
        newCiphertext: ByteArray,
        newNonce: ByteArray,
        updatedAt: Long,
    ): Boolean = db.tx { c ->
        c.execute(
            """UPDATE guild_oauth SET encrypted_refresh_token = ?, nonce = ?, updated_at = ?
               WHERE guild_id = ? AND encrypted_refresh_token = ?""",
            newCiphertext, newNonce, updatedAt, guild, oldCiphertext,
        ) > 0
    }

    /** Returns whether a row was deleted (tests; the bot deletes with [deleteGuildOAuthIfToken] or `deleteGuild`). */
    internal fun deleteGuildOAuth(guild: Long): Boolean =
        db.tx { c -> c.execute("DELETE FROM guild_oauth WHERE guild_id = ?", guild) > 0 }

    /**
     * Deletes the row only if it still holds [ciphertext]: a token found invalid must not delete a newer
     * authorization stored in the meantime. Returns whether a row was deleted.
     */
    fun deleteGuildOAuthIfToken(guild: Long, ciphertext: ByteArray): Boolean = db.tx { c ->
        c.execute("DELETE FROM guild_oauth WHERE guild_id = ? AND encrypted_refresh_token = ?", guild, ciphertext) > 0
    }

    /** Guilds with a stored authorization (for the startup sync); invalid rows are skipped (logged). */
    fun authorizedGuilds(): List<Long> {
        val rows = db.read { c -> c.queryList("SELECT guild_id FROM guild_oauth ORDER BY guild_id") { it.getLong(1) } }
        return rows.mapNotNull { g ->
            try {
                idFromDb(g, "guild_oauth.guild_id")
            } catch (e: CorruptRowException) {
                log.warn("skipping invalid guild_oauth row error={}", e.message)
                null
            }
        }
    }
}
