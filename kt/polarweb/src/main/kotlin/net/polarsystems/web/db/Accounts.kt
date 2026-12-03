package net.polarsystems.web.db

import java.sql.ResultSet

/** One row of `accounts`. [passwordHash] is a PHC string; [verifiedAt] is null until the email is confirmed. */
class AccountRow(
    val id: ByteArray,
    val emailNorm: String,
    val emailDisplay: String,
    val displayName: String,
    val createdAt: Long,
    val passwordHash: String? = null,
    val verifiedAt: Long? = null,
    val deletedAt: Long? = null,
) {
    /** Only a verified, not deleted account with a password can sign in. */
    val canSignIn: Boolean get() = verifiedAt != null && deletedAt == null && passwordHash != null
}

class Accounts(private val store: Store) {
    fun insert(id: ByteArray, emailNorm: String, emailDisplay: String, displayName: String, now: Long, passwordHash: String? = null) {
        store.tx { c ->
            c.prepareStatement(
                "INSERT INTO accounts (id, email_norm, email_display, display_name, created_at, password_hash) VALUES (?, ?, ?, ?, ?, ?)",
            ).use {
                it.setBytes(1, id)
                it.setString(2, emailNorm)
                it.setString(3, emailDisplay)
                it.setString(4, displayName)
                it.setLong(5, now)
                it.setString(6, passwordHash)
                it.executeUpdate()
            }
        }
    }

    /** Inserts an unverified account without a password; false (and no row) when [emailNorm] is taken, also when two sign-ups race. */
    fun insertIfNew(id: ByteArray, emailNorm: String, emailDisplay: String, displayName: String, now: Long): Boolean =
        store.tx { c ->
            c.prepareStatement(
                "INSERT INTO accounts (id, email_norm, email_display, display_name, created_at, password_hash) VALUES (?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT (email_norm) DO NOTHING",
            ).use {
                it.setBytes(1, id); it.setString(2, emailNorm); it.setString(3, emailDisplay)
                it.setString(4, displayName); it.setLong(5, now); it.setString(6, null)
                it.executeUpdate() == 1
            }
        }

    fun markVerified(id: ByteArray, now: Long) {
        store.tx { c ->
            c.prepareStatement("UPDATE accounts SET verified_at = ? WHERE id = ? AND verified_at IS NULL").use {
                it.setLong(1, now); it.setBytes(2, id); it.executeUpdate()
            }
        }
    }

    /** Sets the first password and marks the account verified, in one update that only matches an unverified, not deleted account. */
    fun verifyWithPassword(id: ByteArray, passwordHash: String, now: Long): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE accounts SET password_hash = ?, verified_at = ? WHERE id = ? AND verified_at IS NULL AND deleted_at IS NULL").use {
            it.setString(1, passwordHash); it.setLong(2, now); it.setBytes(3, id)
            it.executeUpdate() == 1
        }
    }

    /** Sets a new password on a not deleted account (password change). */
    fun setPassword(id: ByteArray, passwordHash: String): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE accounts SET password_hash = ? WHERE id = ? AND deleted_at IS NULL").use {
            it.setString(1, passwordHash); it.setBytes(2, id); it.executeUpdate() == 1
        }
    }

    /** A password reset: the new password, and the address counts as verified (the link or code came from it). */
    fun resetPassword(id: ByteArray, passwordHash: String, now: Long): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE accounts SET password_hash = ?, verified_at = coalesce(verified_at, ?) WHERE id = ? AND deleted_at IS NULL").use {
            it.setString(1, passwordHash); it.setLong(2, now); it.setBytes(3, id); it.executeUpdate() == 1
        }
    }

    /** Changes the address; false (nothing changed) when [emailNorm] belongs to another account. */
    fun changeEmail(id: ByteArray, emailNorm: String, emailDisplay: String): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE OR IGNORE accounts SET email_norm = ?, email_display = ? WHERE id = ? AND deleted_at IS NULL").use {
            it.setString(1, emailNorm); it.setString(2, emailDisplay); it.setBytes(3, id); it.executeUpdate() == 1
        }
    }

    fun setOwner(id: ByteArray): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE accounts SET is_owner = 1 WHERE id = ? AND deleted_at IS NULL").use { it.setBytes(1, id); it.executeUpdate() == 1 }
    }

    /** False when the account was no owner. */
    fun clearOwner(id: ByteArray): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE accounts SET is_owner = 0 WHERE id = ? AND is_owner = 1").use { it.setBytes(1, id); it.executeUpdate() == 1 }
    }

    /** Account recovery (owner command): drops the password and every second factor in one transaction. */
    fun clearCredentials(id: ByteArray) {
        store.tx { c ->
            for (table in listOf("passkeys", "totp", "totp_pending", "recovery_codes")) {
                c.prepareStatement("DELETE FROM $table WHERE account_id = ?").use { it.setBytes(1, id); it.executeUpdate() }
            }
            c.prepareStatement("UPDATE accounts SET password_hash = NULL WHERE id = ?").use { it.setBytes(1, id); it.executeUpdate() }
        }
    }

    /** Records that the account accepted [version] now (replaces an older acceptance). */
    fun acceptTerms(id: ByteArray, version: String, now: Long) {
        store.tx { c ->
            c.prepareStatement(
                "INSERT INTO terms_acceptance (account_id, version, accepted_at) VALUES (?, ?, ?) " +
                    "ON CONFLICT (account_id) DO UPDATE SET version = excluded.version, accepted_at = excluded.accepted_at",
            ).use { it.setBytes(1, id); it.setString(2, version); it.setLong(3, now); it.executeUpdate() }
        }
    }

    /** The terms version the account last accepted; null when it never did. */
    fun termsVersion(id: ByteArray): String? = store.read { c ->
        c.prepareStatement("SELECT version FROM terms_acceptance WHERE account_id = ?").use {
            it.setBytes(1, id)
            it.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
    }

    fun findByEmail(emailNorm: String): AccountRow? = find("email_norm = ?") { it.setString(1, emailNorm) }

    fun findById(id: ByteArray): AccountRow? = find("id = ?") { it.setBytes(1, id) }

    private fun find(where: String, bind: (java.sql.PreparedStatement) -> Unit): AccountRow? = store.read { c ->
        c.prepareStatement(
            "SELECT id, email_norm, email_display, display_name, created_at, password_hash, verified_at, deleted_at FROM accounts WHERE $where",
        ).use {
            bind(it)
            it.executeQuery().use { rs -> if (rs.next()) row(rs) else null }
        }
    }

    private fun row(rs: ResultSet) = AccountRow(
        rs.getBytes(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6),
        rs.getLong(7).takeUnless { rs.wasNull() }, rs.getLong(8).takeUnless { rs.wasNull() },
    )
}
