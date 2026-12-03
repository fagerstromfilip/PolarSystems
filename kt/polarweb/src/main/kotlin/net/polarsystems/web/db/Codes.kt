package net.polarsystems.web.db

/** What a successful [Codes.consume] returns. */
class ConsumedRow(val accountId: ByteArray, val newEmailNorm: String?, val newEmailDisplay: String? = null)

/** Emailed codes and link tokens (`email_codes`). Arguments named `hash` are HMAC values; nothing here sees a plain code. */
class Codes(private val store: Store) {
    /**
     * Stores one issue (a code row and a link row) and then marks used all but the newest [OPEN_ROWS] open rows of this
     * account and purpose, so at most 3 issues stay open and the oldest goes first. Rows are ordered by insertion (rowid),
     * and an issue's two rows are adjacent.
     */
    fun insertIssue(accountId: ByteArray, purpose: String, newEmailNorm: String?, codeHash: ByteArray, linkHash: ByteArray, now: Long, expiresAt: Long, newEmailDisplay: String? = null) {
        store.tx { c ->
            for (hash in listOf(codeHash, linkHash)) {
                c.prepareStatement(
                    "INSERT INTO email_codes (code_hash, account_id, purpose, new_email_norm, expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                ).use {
                    it.setBytes(1, hash); it.setBytes(2, accountId); it.setString(3, purpose)
                    it.setString(4, newEmailNorm); it.setLong(5, expiresAt); it.setLong(6, now)
                    it.executeUpdate()
                }
                if (newEmailDisplay != null) c.prepareStatement("INSERT INTO email_code_display (code_hash, display) VALUES (?, ?)").use {
                    it.setBytes(1, hash); it.setString(2, newEmailDisplay); it.executeUpdate()
                }
            }
            c.prepareStatement(
                """UPDATE email_codes SET used_at = ? WHERE account_id = ? AND purpose = ? AND used_at IS NULL AND rowid NOT IN (
                   SELECT rowid FROM email_codes WHERE account_id = ? AND purpose = ? AND used_at IS NULL ORDER BY rowid DESC LIMIT ?)""",
            ).use {
                it.setLong(1, now); it.setBytes(2, accountId); it.setString(3, purpose)
                it.setBytes(4, accountId); it.setString(5, purpose); it.setInt(6, OPEN_ROWS)
                it.executeUpdate()
            }
        }
    }

    /**
     * One atomic `UPDATE ... WHERE used_at IS NULL AND expires_at > now`: of any number of concurrent calls exactly one
     * gets a row. [accountId] null means a link token (any account). A success also closes every other open row of the
     * same account and purpose, so the code and the link of one issue cannot both be used.
     */
    fun consume(hash: ByteArray, accountId: ByteArray?, purpose: String, now: Long): ConsumedRow? = store.tx { c ->
        val row = c.prepareStatement(
            """UPDATE email_codes SET used_at = ? WHERE code_hash = ? AND purpose = ? AND used_at IS NULL AND expires_at > ?
               AND (? IS NULL OR account_id = ?) RETURNING account_id, new_email_norm""",
        ).use {
            it.setLong(1, now); it.setBytes(2, hash); it.setString(3, purpose); it.setLong(4, now)
            it.setBytes(5, accountId); it.setBytes(6, accountId)
            it.executeQuery().use { rs -> if (rs.next()) ConsumedRow(rs.getBytes(1), rs.getString(2)) else null }
        }?.let { r -> ConsumedRow(r.accountId, r.newEmailNorm, displayOf(c, hash)) } ?: return@tx null
        c.prepareStatement("UPDATE email_codes SET used_at = ? WHERE account_id = ? AND purpose = ? AND used_at IS NULL").use {
            it.setLong(1, now); it.setBytes(2, row.accountId); it.setString(3, purpose)
            it.executeUpdate()
        }
        row
    }

    /** Like [consume] but changes nothing: is this hash an open code or token right now? */
    fun peek(hash: ByteArray, accountId: ByteArray?, purpose: String, now: Long): ConsumedRow? = store.read { c ->
        c.prepareStatement(
            """SELECT account_id, new_email_norm FROM email_codes WHERE code_hash = ? AND purpose = ? AND used_at IS NULL
               AND expires_at > ? AND (? IS NULL OR account_id = ?)""",
        ).use {
            it.setBytes(1, hash); it.setString(2, purpose); it.setLong(3, now)
            it.setBytes(4, accountId); it.setBytes(5, accountId)
            it.executeQuery().use { rs -> if (rs.next()) ConsumedRow(rs.getBytes(1), rs.getString(2), displayOf(c, hash)) else null }
        }
    }

    private fun displayOf(c: java.sql.Connection, hash: ByteArray): String? =
        c.prepareStatement("SELECT display FROM email_code_display WHERE code_hash = ?").use {
            it.setBytes(1, hash); it.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }

    /** Marks every open code and link of the account, of every purpose, as used (the address or password they were mailed for changed). */
    fun invalidateAll(accountId: ByteArray, now: Long) {
        store.tx { c ->
            c.prepareStatement("UPDATE email_codes SET used_at = ? WHERE account_id = ? AND used_at IS NULL").use {
                it.setLong(1, now); it.setBytes(2, accountId); it.executeUpdate()
            }
        }
    }

    private companion object {
        const val OPEN_ROWS = 6 // 3 issues, a code and a link each
    }
}
