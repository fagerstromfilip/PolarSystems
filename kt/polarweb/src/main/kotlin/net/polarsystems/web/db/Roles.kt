package net.polarsystems.web.db

enum class GrantResult { GRANTED, ALREADY, NEEDS_FACTOR }

/** The game ids the dash serves; a grant for any other id would never match a game. */
val GAME_ID = Regex("[a-z0-9_-]{1,32}")

/** Roles and links: `role_grants` and `discord_links`. Later tasks add the methods. */
class Roles(private val store: Store) {
    /**
     * Grants `game_admin` (for one [game], or for all when null). With [requireFactor] (the default) the account must have
     * a passkey or an authenticator app, checked in the same transaction as the insert.
     */
    fun grantGameAdmin(accountId: ByteArray, game: String?, now: Long, requireFactor: Boolean = true): GrantResult = store.tx { c ->
        if (requireFactor) {
            val has = c.prepareStatement("SELECT EXISTS (SELECT 1 FROM totp WHERE account_id = ?) OR EXISTS (SELECT 1 FROM passkeys WHERE account_id = ?)").use {
                it.setBytes(1, accountId); it.setBytes(2, accountId)
                it.executeQuery().use { rs -> rs.next(); rs.getInt(1) == 1 }
            }
            if (!has) return@tx GrantResult.NEEDS_FACTOR
        }
        c.prepareStatement("INSERT OR IGNORE INTO role_grants (account_id, role, game, granted_at) VALUES (?, 'game_admin', ?, ?)").use {
            it.setBytes(1, accountId); it.setString(2, game); it.setLong(3, now)
            if (it.executeUpdate() == 1) GrantResult.GRANTED else GrantResult.ALREADY
        }
    }

    /** False when there was no such grant. */
    fun revokeGameAdmin(accountId: ByteArray, game: String?): Boolean = store.tx { c ->
        c.prepareStatement("DELETE FROM role_grants WHERE account_id = ? AND role = 'game_admin' AND ifnull(game, '') = ifnull(?, '')").use {
            it.setBytes(1, accountId); it.setString(2, game); it.executeUpdate() == 1
        }
    }
}
