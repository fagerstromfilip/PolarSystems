package net.polarsystems.web.db

/** One sign-in as the account's owner may see it in an export or the device list; never a token or hash. */
class SigninExport(val createdAt: Long, val lastSeenAt: Long, val endedAt: Long?, val deviceLabel: String, val ipDisplay: String)

class RoleExport(val role: String, val game: String?, val grantedAt: Long)

/** One row of the owner's account list: factor kinds only, never a value. */
class AccountOverview(
    val rowid: Long, val emailDisplay: String, val createdAt: Long, val verifiedAt: Long?, val isOwner: Boolean,
    val passkeys: Boolean, val totp: Boolean, val recovery: Boolean, val grants: List<String>,
)

/** What the account was keyed by and has, for the export and the account-deletion code. */
class AccountData(private val store: Store) {
    fun signins(accountId: ByteArray): List<SigninExport> = store.read { c ->
        c.prepareStatement(
            "SELECT created_at, last_seen_at, ended_at, device_label, ip_display FROM signins WHERE account_id = ? ORDER BY created_at",
        ).use { st ->
            st.setBytes(1, accountId)
            st.executeQuery().use { rs ->
                generateSequence {
                    if (rs.next()) SigninExport(rs.getLong(1), rs.getLong(2), rs.getLong(3).takeUnless { rs.wasNull() }, rs.getString(4), rs.getString(5)) else null
                }.toList()
            }
        }
    }

    fun roles(accountId: ByteArray): List<RoleExport> = store.read { c ->
        c.prepareStatement("SELECT role, game, granted_at FROM role_grants WHERE account_id = ? ORDER BY granted_at").use { st ->
            st.setBytes(1, accountId)
            st.executeQuery().use { rs -> generateSequence { if (rs.next()) RoleExport(rs.getString(1), rs.getString(2), rs.getLong(3)) else null }.toList() }
        }
    }

    /**
     * Deletes the account (every table that references it cascades) and rewrites its audit rows' `account_ref` to
     * [pseudonym], in one transaction. With [unverifiedOnly] the DELETE itself only matches an unverified, non-owner
     * account, so an account verified a moment ago survives. False (nothing changed) when no row was deleted.
     */
    fun deleteAccount(accountId: ByteArray, pseudonym: ByteArray, unverifiedOnly: Boolean = false): Boolean = store.tx { c ->
        val gone = c.prepareStatement("DELETE FROM accounts WHERE id = ?" + if (unverifiedOnly) " AND verified_at IS NULL AND is_owner = 0" else "").use {
            it.setBytes(1, accountId); it.executeUpdate() == 1
        }
        if (gone) c.prepareStatement("UPDATE audit SET account_ref = ? WHERE account_ref = ?").use {
            it.setBytes(1, pseudonym); it.setBytes(2, accountId); it.executeUpdate()
        }
        gone
    }

    /** A page of accounts for the owner, newest first: those with a rowid below [before]. */
    fun overview(before: Long?, limit: Int): List<AccountOverview> = store.read { c ->
        c.prepareStatement(
            """SELECT a.rowid, a.email_display, a.created_at, a.verified_at, a.is_owner,
                  EXISTS (SELECT 1 FROM passkeys p WHERE p.account_id = a.id),
                  EXISTS (SELECT 1 FROM totp t WHERE t.account_id = a.id),
                  EXISTS (SELECT 1 FROM recovery_codes r WHERE r.account_id = a.id AND r.used_at IS NULL),
                  (SELECT group_concat(ifnull(g.game, '*'), ',') FROM role_grants g WHERE g.account_id = a.id AND g.role = 'game_admin')
               FROM accounts a WHERE a.rowid < ? ORDER BY a.rowid DESC LIMIT ?""",
        ).use { st ->
            st.setLong(1, before ?: Long.MAX_VALUE); st.setInt(2, limit)
            st.executeQuery().use { rs ->
                generateSequence {
                    if (!rs.next()) null else AccountOverview(
                        rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4).takeUnless { rs.wasNull() }, rs.getInt(5) == 1,
                        rs.getInt(6) == 1, rs.getInt(7) == 1, rs.getInt(8) == 1,
                        rs.getString(9)?.split(',').orEmpty(),
                    )
                }.toList()
            }
        }
    }
}
