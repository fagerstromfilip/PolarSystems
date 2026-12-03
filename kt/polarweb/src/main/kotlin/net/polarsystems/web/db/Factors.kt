package net.polarsystems.web.db

/** What a TOTP row holds: the sealed secret and the last step that was used. */
class TotpRow(val sealed: ByteArray, val lastStep: Long?, val createdAt: Long)

enum class RemoveTotp { REMOVED, NONE, LAST_FACTOR }

enum class RemovePasskey { REMOVED, NONE, LAST_FACTOR }

/** A passkey as the settings page shows it. */
class PasskeyRow(val id: ByteArray, val name: String, val createdAt: Long, val lastUsedAt: Long, val credentialId: ByteArray)

/** A passkey as a sign-in needs it: whose it is, its COSE public key (CBOR) and its last sign count. */
class StoredPasskey(val id: ByteArray, val accountId: ByteArray, val credentialId: ByteArray, val publicKey: ByteArray, val signCount: Long, val aaguid: ByteArray)

const val MAX_PASSKEYS = 20

const val TOTP_PENDING_MS = 15 * 60_000L

/** Second factors and recovery: `passkeys`, `totp`, `totp_pending`, `recovery_codes`. Secrets arrive here already sealed. */
class Factors(private val store: Store) {
    fun totp(accountId: ByteArray): TotpRow? = store.read { c ->
        c.prepareStatement("SELECT secret_enc, last_step, created_at FROM totp WHERE account_id = ?").use {
            it.setBytes(1, accountId)
            it.executeQuery().use { rs -> if (rs.next()) TotpRow(rs.getBytes(1), rs.getLong(2).takeUnless { rs.wasNull() }, rs.getLong(3)) else null }
        }
    }

    /** Atomic compare-and-set of the used step: of any number of concurrent callers with one step, exactly one gets true. */
    fun claimStep(accountId: ByteArray, step: Long): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE totp SET last_step = ? WHERE account_id = ? AND (last_step IS NULL OR last_step < ?)").use {
            it.setLong(1, step); it.setBytes(2, accountId); it.setLong(3, step)
            it.executeUpdate() == 1
        }
    }

    /** Stores a not yet confirmed secret, replacing an earlier one. */
    fun putPending(accountId: ByteArray, sealed: ByteArray, now: Long) {
        store.tx { c ->
            c.prepareStatement(
                "INSERT INTO totp_pending (account_id, secret_enc, created_at) VALUES (?, ?, ?) " +
                    "ON CONFLICT (account_id) DO UPDATE SET secret_enc = excluded.secret_enc, created_at = excluded.created_at",
            ).use {
                it.setBytes(1, accountId); it.setBytes(2, sealed); it.setLong(3, now)
                it.executeUpdate()
            }
        }
    }

    fun pending(accountId: ByteArray, now: Long): ByteArray? = store.read { c ->
        c.prepareStatement("SELECT secret_enc FROM totp_pending WHERE account_id = ? AND created_at > ?").use {
            it.setBytes(1, accountId); it.setLong(2, now - TOTP_PENDING_MS)
            it.executeQuery().use { rs -> if (rs.next()) rs.getBytes(1) else null }
        }
    }

    /** Drops the pending secret [sealed] (a wrong confirm code ends the setup), unless a newer one has replaced it. */
    fun deletePending(accountId: ByteArray, sealed: ByteArray) {
        store.tx { c ->
            c.prepareStatement("DELETE FROM totp_pending WHERE account_id = ? AND secret_enc = ?").use {
                it.setBytes(1, accountId); it.setBytes(2, sealed); it.executeUpdate()
            }
        }
    }

    /**
     * Moves the pending secret [sealed] to `totp` (replacing the old one) and records [step] as used, all in one
     * transaction; with [recovery] hashes, the account's first recovery codes are stored in that same transaction. Null
     * when that pending secret is gone or was replaced meanwhile; else whether an old one was replaced.
     */
    fun confirmPending(accountId: ByteArray, sealed: ByteArray, step: Long, now: Long, recovery: List<ByteArray>? = null): Boolean? = store.tx { c ->
        val deleted = c.prepareStatement("DELETE FROM totp_pending WHERE account_id = ? AND secret_enc = ? AND created_at > ?").use {
            it.setBytes(1, accountId); it.setBytes(2, sealed); it.setLong(3, now - TOTP_PENDING_MS)
            it.executeUpdate()
        }
        if (deleted != 1) return@tx null
        val replaced = c.prepareStatement("DELETE FROM totp WHERE account_id = ?").use { it.setBytes(1, accountId); it.executeUpdate() } == 1
        c.prepareStatement("INSERT INTO totp (account_id, secret_enc, last_step, created_at) VALUES (?, ?, ?, ?)").use {
            it.setBytes(1, accountId); it.setBytes(2, sealed); it.setLong(3, step); it.setLong(4, now)
            it.executeUpdate()
        }
        if (recovery != null) replaceRecoveryIn(c, accountId, recovery)
        replaced
    }

    /**
     * Deletes the TOTP secret. Refused for an owner or a game admin whose only second factor it is. When no passkey is
     * left either, the recovery codes go too, since they only exist beside a factor.
     */
    fun removeTotp(accountId: ByteArray): RemoveTotp = store.tx { c ->
        val passkeys = c.prepareStatement("SELECT count(*) FROM passkeys WHERE account_id = ?").use {
            it.setBytes(1, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
        val privileged = isPrivileged(c, accountId)
        val has = c.prepareStatement("SELECT count(*) FROM totp WHERE account_id = ?").use {
            it.setBytes(1, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        } > 0
        if (!has) return@tx RemoveTotp.NONE
        if (privileged && passkeys == 0) return@tx RemoveTotp.LAST_FACTOR
        c.prepareStatement("DELETE FROM totp WHERE account_id = ?").use { it.setBytes(1, accountId); it.executeUpdate() }
        c.prepareStatement("DELETE FROM totp_pending WHERE account_id = ?").use { it.setBytes(1, accountId); it.executeUpdate() }
        if (passkeys == 0) c.prepareStatement("DELETE FROM recovery_codes WHERE account_id = ?").use { it.setBytes(1, accountId); it.executeUpdate() }
        RemoveTotp.REMOVED
    }

    /** An owner or a game admin: the accounts that may not drop their last second factor. */
    private fun isPrivileged(c: java.sql.Connection, accountId: ByteArray): Boolean = c.prepareStatement(
        "SELECT (SELECT count(*) FROM accounts WHERE id = ? AND is_owner = 1) + (SELECT count(*) FROM role_grants WHERE account_id = ?)",
    ).use {
        it.setBytes(1, accountId); it.setBytes(2, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
    } > 0

    fun passkeys(accountId: ByteArray): List<PasskeyRow> = store.read { c ->
        c.prepareStatement("SELECT id, name, created_at, last_used_at, credential_id FROM passkeys WHERE account_id = ? ORDER BY created_at, id").use {
            it.setBytes(1, accountId)
            it.executeQuery().use { rs ->
                buildList { while (rs.next()) add(PasskeyRow(rs.getBytes(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getBytes(5))) }
            }
        }
    }

    fun passkeyByCredential(credentialId: ByteArray): StoredPasskey? = store.read { c ->
        c.prepareStatement("SELECT id, account_id, credential_id, public_key, sign_count, aaguid FROM passkeys WHERE credential_id = ?").use {
            it.setBytes(1, credentialId)
            it.executeQuery().use { rs ->
                if (rs.next()) StoredPasskey(rs.getBytes(1), rs.getBytes(2), rs.getBytes(3), rs.getBytes(4), rs.getLong(5), rs.getBytes(6)) else null
            }
        }
    }

    /** False when the credential id already exists (for any account) or the account has [MAX_PASSKEYS] already. */
    fun addPasskey(id: ByteArray, accountId: ByteArray, credentialId: ByteArray, publicKey: ByteArray, signCount: Long, aaguid: ByteArray, name: String, now: Long): Boolean =
        store.tx { c ->
            val count = c.prepareStatement("SELECT count(*) FROM passkeys WHERE account_id = ?").use {
                it.setBytes(1, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
            if (count >= MAX_PASSKEYS) return@tx false
            c.prepareStatement(
                "INSERT INTO passkeys (id, account_id, credential_id, public_key, sign_count, aaguid, name, created_at, last_used_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (credential_id) DO NOTHING",
            ).use {
                it.setBytes(1, id); it.setBytes(2, accountId); it.setBytes(3, credentialId); it.setBytes(4, publicKey)
                it.setLong(5, signCount); it.setBytes(6, aaguid); it.setString(7, name); it.setLong(8, now); it.setLong(9, now)
                it.executeUpdate() == 1
            }
        }

    /** Compare-and-set of the sign count: of any number of concurrent uses that saw [old], exactly one gets true. */
    fun claimSignCount(id: ByteArray, old: Long, new: Long, now: Long): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE passkeys SET sign_count = ?, last_used_at = ? WHERE id = ? AND sign_count = ?").use {
            it.setLong(1, new); it.setLong(2, now); it.setBytes(3, id); it.setLong(4, old)
            it.executeUpdate() == 1
        }
    }

    fun renamePasskey(accountId: ByteArray, id: ByteArray, name: String): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE passkeys SET name = ? WHERE id = ? AND account_id = ?").use {
            it.setString(1, name); it.setBytes(2, id); it.setBytes(3, accountId)
            it.executeUpdate() == 1
        }
    }

    /**
     * Deletes one passkey. Refused for an owner or a game admin when it is their only second factor (no other passkey,
     * no TOTP). When no second factor is left afterwards, the recovery codes go too.
     */
    fun removePasskey(accountId: ByteArray, id: ByteArray): RemovePasskey = store.tx { c ->
        val mine = c.prepareStatement("SELECT count(*) FROM passkeys WHERE id = ? AND account_id = ?").use {
            it.setBytes(1, id); it.setBytes(2, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        } > 0
        if (!mine) return@tx RemovePasskey.NONE
        val others = c.prepareStatement("SELECT count(*) FROM passkeys WHERE account_id = ? AND id <> ?").use {
            it.setBytes(1, accountId); it.setBytes(2, id); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
        val totp = c.prepareStatement("SELECT count(*) FROM totp WHERE account_id = ?").use {
            it.setBytes(1, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        } > 0
        val last = others == 0 && !totp
        if (last && isPrivileged(c, accountId)) return@tx RemovePasskey.LAST_FACTOR
        c.prepareStatement("DELETE FROM passkeys WHERE id = ? AND account_id = ?").use { it.setBytes(1, id); it.setBytes(2, accountId); it.executeUpdate() }
        if (last) c.prepareStatement("DELETE FROM recovery_codes WHERE account_id = ?").use { it.setBytes(1, accountId); it.executeUpdate() }
        RemovePasskey.REMOVED
    }

    fun passkeyCount(accountId: ByteArray): Int = store.read { c ->
        c.prepareStatement("SELECT count(*) FROM passkeys WHERE account_id = ?").use {
            it.setBytes(1, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
    }

    /** Replaces every recovery code of the account in one transaction. */
    fun replaceRecovery(accountId: ByteArray, hashes: List<ByteArray>) {
        store.tx { c -> replaceRecoveryIn(c, accountId, hashes) }
    }

    /**
     * Replaces the recovery codes only if the account still has a passkey or authenticator app, decided in the same
     * transaction as the write, so a factor removed at the same moment cannot leave recovery codes as the only way in.
     */
    fun replaceRecoveryIfFactor(accountId: ByteArray, hashes: List<ByteArray>): Boolean = store.tx { c ->
        val factors = c.prepareStatement("SELECT (SELECT count(*) FROM totp WHERE account_id = ?) + (SELECT count(*) FROM passkeys WHERE account_id = ?)").use {
            it.setBytes(1, accountId); it.setBytes(2, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
        if (factors == 0) return@tx false
        replaceRecoveryIn(c, accountId, hashes)
        true
    }

    private fun replaceRecoveryIn(c: java.sql.Connection, accountId: ByteArray, hashes: List<ByteArray>) {
        c.prepareStatement("DELETE FROM recovery_codes WHERE account_id = ?").use { it.setBytes(1, accountId); it.executeUpdate() }
        c.prepareStatement("INSERT INTO recovery_codes (account_id, code_hash, used_at) VALUES (?, ?, NULL)").use { st ->
            for (h in hashes) { st.setBytes(1, accountId); st.setBytes(2, h); st.executeUpdate() }
        }
    }

    /** One atomic `UPDATE ... WHERE used_at IS NULL`: of any number of concurrent calls with one code, exactly one gets true. */
    fun consumeRecovery(accountId: ByteArray, hash: ByteArray, now: Long): Boolean = store.tx { c ->
        c.prepareStatement("UPDATE recovery_codes SET used_at = ? WHERE account_id = ? AND code_hash = ? AND used_at IS NULL").use {
            it.setLong(1, now); it.setBytes(2, accountId); it.setBytes(3, hash)
            it.executeUpdate() == 1
        }
    }

    fun recoveryRemaining(accountId: ByteArray): Int = store.read { c ->
        c.prepareStatement("SELECT count(*) FROM recovery_codes WHERE account_id = ? AND used_at IS NULL").use {
            it.setBytes(1, accountId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
    }
}
