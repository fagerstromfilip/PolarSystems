package net.polarsystems.web.db

import java.sql.Connection

/** One live session joined to its sign-in and account. */
class SessionRow(
    val signinId: ByteArray,
    val accountId: ByteArray,
    val signinCreatedAt: Long,
    val sessionLastSeenAt: Long,
    val stepUpAt: Long?,
    val isOwner: Boolean,
    val stepUpStrong: Boolean = false,
)

/** One row of the device list. */
class SigninRow(
    val id: ByteArray,
    val deviceLabel: String,
    val ipDisplay: String,
    val createdAt: Long,
    val lastSeenAt: Long,
    val stepUpAt: Long?,
)

/** Sign-ins (`signins`), per-site session tokens (`sessions`) and handoff codes. All token arguments are SHA-256 hashes. */
class Sessions(private val store: Store) {
    fun insertSignin(id: ByteArray, accountId: ByteArray, now: Long, label: String, ip: String, site: String, tokenHash: ByteArray) {
        store.tx { c ->
            c.prepareStatement(
                "INSERT INTO signins (id, account_id, created_at, last_seen_at, device_label, ip_display) VALUES (?, ?, ?, ?, ?, ?)",
            ).use {
                it.setBytes(1, id); it.setBytes(2, accountId); it.setLong(3, now); it.setLong(4, now)
                it.setString(5, label); it.setString(6, ip)
                it.executeUpdate()
            }
            insertSession(c, tokenHash, id, site, now)
        }
    }

    private fun insertSession(c: Connection, hash: ByteArray, signinId: ByteArray, site: String, now: Long) {
        c.prepareStatement("INSERT INTO sessions (token_hash, signin_id, site, created_at, last_seen_at) VALUES (?, ?, ?, ?, ?)").use {
            it.setBytes(1, hash); it.setBytes(2, signinId); it.setString(3, site); it.setLong(4, now); it.setLong(5, now)
            it.executeUpdate()
        }
    }

    private fun signinActive(c: Connection, signinId: ByteArray): Boolean =
        c.prepareStatement(
            "SELECT 1 FROM signins s JOIN accounts a ON a.id = s.account_id WHERE s.id = ? AND s.ended_at IS NULL AND a.deleted_at IS NULL",
        ).use { it.setBytes(1, signinId); it.executeQuery().use { rs -> rs.next() } }

    /** Adds a session for [site] to a sign-in that is still active, replacing any earlier one for that site. False if the sign-in has ended. */
    fun attachSession(signinId: ByteArray, site: String, tokenHash: ByteArray, now: Long): Boolean = store.tx { c ->
        if (!signinActive(c, signinId)) return@tx false
        deleteSite(c, signinId, site)
        insertSession(c, tokenHash, signinId, site, now)
        true
    }

    private fun deleteSite(c: Connection, signinId: ByteArray, site: String) {
        c.prepareStatement("DELETE FROM sessions WHERE signin_id = ? AND site = ?").use {
            it.setBytes(1, signinId); it.setString(2, site); it.executeUpdate()
        }
    }

    fun find(tokenHash: ByteArray, site: String): SessionRow? = store.read { c ->
        c.prepareStatement(
            """SELECT s.signin_id, g.account_id, g.created_at, s.last_seen_at, g.step_up_at, a.is_owner, g.step_up_strong
               FROM sessions s JOIN signins g ON g.id = s.signin_id JOIN accounts a ON a.id = g.account_id
               WHERE s.token_hash = ? AND s.site = ? AND g.ended_at IS NULL AND a.deleted_at IS NULL""",
        ).use {
            it.setBytes(1, tokenHash); it.setString(2, site)
            it.executeQuery().use { rs ->
                if (!rs.next()) null
                else SessionRow(rs.getBytes(1), rs.getBytes(2), rs.getLong(3), rs.getLong(4), rs.getLong(5).takeUnless { rs.wasNull() }, rs.getInt(6) == 1, rs.getInt(7) == 1)
            }
        }
    }

    fun touch(tokenHash: ByteArray, signinId: ByteArray, now: Long) {
        store.tx { c ->
            c.prepareStatement("UPDATE sessions SET last_seen_at = ? WHERE token_hash = ?").use { it.setLong(1, now); it.setBytes(2, tokenHash); it.executeUpdate() }
            c.prepareStatement("UPDATE signins SET last_seen_at = ? WHERE id = ?").use { it.setLong(1, now); it.setBytes(2, signinId); it.executeUpdate() }
        }
    }

    /** Swaps the session of [site] for a new token, in one transaction. */
    fun replaceSession(signinId: ByteArray, site: String, newHash: ByteArray, now: Long): Boolean = attachSession(signinId, site, newHash, now)

    /** [strong]: made with a passkey, authenticator app or recovery code rather than the password. */
    fun markStepUp(signinId: ByteArray, now: Long, strong: Boolean) {
        store.tx { c ->
            c.prepareStatement("UPDATE signins SET step_up_at = ?, step_up_strong = ? WHERE id = ? AND ended_at IS NULL").use {
                it.setLong(1, now); it.setInt(2, if (strong) 1 else 0); it.setBytes(3, signinId); it.executeUpdate()
            }
        }
    }

    /** Marks the sign-in ended and deletes its sessions and unused handoff codes. */
    fun end(signinId: ByteArray, now: Long) {
        store.tx { c -> endIn(c, signinId, now) }
    }

    private fun endIn(c: Connection, signinId: ByteArray, now: Long) {
        c.prepareStatement("UPDATE signins SET ended_at = ? WHERE id = ? AND ended_at IS NULL").use { it.setLong(1, now); it.setBytes(2, signinId); it.executeUpdate() }
        c.prepareStatement("DELETE FROM sessions WHERE signin_id = ?").use { it.setBytes(1, signinId); it.executeUpdate() }
        c.prepareStatement("DELETE FROM handoff_codes WHERE signin_id = ?").use { it.setBytes(1, signinId); it.executeUpdate() }
    }

    fun endAllExcept(accountId: ByteArray, keep: ByteArray?, now: Long) {
        store.tx { c ->
            val ids = c.prepareStatement("SELECT id FROM signins WHERE account_id = ? AND ended_at IS NULL").use {
                it.setBytes(1, accountId)
                it.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getBytes(1) else null }.toList() }
            }
            for (id in ids) if (keep == null || !id.contentEquals(keep)) endIn(c, id, now)
        }
    }

    fun list(accountId: ByteArray): List<SigninRow> = store.read { c ->
        c.prepareStatement(
            "SELECT id, device_label, ip_display, created_at, last_seen_at, step_up_at FROM signins WHERE account_id = ? AND ended_at IS NULL ORDER BY created_at DESC",
        ).use {
            it.setBytes(1, accountId)
            it.executeQuery().use { rs ->
                generateSequence {
                    if (rs.next()) SigninRow(rs.getBytes(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6).takeUnless { rs.wasNull() }) else null
                }.toList()
            }
        }
    }

    fun insertHandoff(codeHash: ByteArray, signinId: ByteArray, nonceHash: ByteArray, expiresAt: Long) {
        store.tx { c ->
            c.prepareStatement("INSERT INTO handoff_codes (code_hash, signin_id, expires_at) VALUES (?, ?, ?)").use {
                it.setBytes(1, codeHash); it.setBytes(2, signinId); it.setLong(3, expiresAt); it.executeUpdate()
            }
            c.prepareStatement("INSERT INTO handoff_nonce (code_hash, nonce_hash) VALUES (?, ?)").use {
                it.setBytes(1, codeHash); it.setBytes(2, nonceHash); it.executeUpdate()
            }
        }
    }

    /**
     * Single use: one UPDATE that only matches an unused, unexpired code made for this browser's [nonceHash] (a wrong
     * nonce does not use the code up); the sign-in must still be active.
     */
    fun redeemHandoff(codeHash: ByteArray, nonceHash: ByteArray, now: Long): ByteArray? = store.tx { c ->
        val changed = c.prepareStatement(
            "UPDATE handoff_codes SET used_at = ? WHERE code_hash = ? AND used_at IS NULL AND expires_at > ? " +
                "AND EXISTS (SELECT 1 FROM handoff_nonce n WHERE n.code_hash = handoff_codes.code_hash AND n.nonce_hash = ?)",
        ).use {
            it.setLong(1, now); it.setBytes(2, codeHash); it.setLong(3, now); it.setBytes(4, nonceHash); it.executeUpdate()
        }
        if (changed != 1) return@tx null
        val id = c.prepareStatement("SELECT signin_id FROM handoff_codes WHERE code_hash = ?").use {
            it.setBytes(1, codeHash); it.executeQuery().use { rs -> if (rs.next()) rs.getBytes(1) else null }
        } ?: return@tx null
        id.takeIf { signinActive(c, it) }
    }
}
