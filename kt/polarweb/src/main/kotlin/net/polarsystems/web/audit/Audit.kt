package net.polarsystems.web.audit

import net.polarsystems.web.LogField
import net.polarsystems.web.WebLog
import net.polarsystems.web.db.Store
import java.io.PrintStream
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class AuditAction {
    SIGNUP, VERIFY_EMAIL, SIGNIN, SIGNIN_FAILED, SIGNOUT, STEP_UP, PASSWORD_CHANGE, PASSWORD_RESET, EMAIL_CHANGE,
    PASSKEY_ADD, PASSKEY_REMOVE, TOTP_ADD, TOTP_REPLACE, TOTP_REMOVE, RECOVERY_REGENERATE, RECOVERY_USED,
    SESSION_REVOKE, DISCORD_LINK, DISCORD_UNLINK, GAME_LINK, GAME_UNLINK, SETTINGS_CHANGE, GAME_START, GAME_STOP,
    GAME_RESTART, ROLE_GRANT, ROLE_REVOKE, ACCOUNT_DELETE, ACCOUNT_RECOVER, EXPORT,
}

enum class AuditResult { OK, DENIED, FAILED }

class AuditRow(
    val seq: Long, val at: Long, val accountRef: ByteArray?, val action: String, val target: String,
    val result: String, val ipDisplay: String, val deviceLabel: String, val prevHash: ByteArray, val hash: ByteArray,
)

class VerifyResult(val ok: Boolean, val firstBadSeq: Long?)

private val GENESIS = ByteArray(32)

/**
 * The keyed, hash-chained audit log (ruling R20). `hash = HMAC-SHA-256(key, prev_hash || canonical(row))`, where the
 * canonical form covers every column except `account_ref` and the hashes, so [pseudonymise] can rewrite `account_ref`
 * without breaking the chain (an accepted trade-off: `account_ref` is not tamper-evident). Appends run in one
 * [Store.tx] (a single writer), which reads the last hash and inserts together. [key] is the `audit_key` secret; it
 * also keys the deletion pseudonym, and without it nobody can recompute or forge the chain.
 */
class AuditLog(private val store: Store, private val clock: () -> Long, private val key: ByteArray) {
    fun record(
        accountRef: ByteArray?, action: AuditAction, target: String?, result: AuditResult,
        ipDisplay: String?, deviceLabel: String?,
    ) {
        val at = clock()
        var seq = 1L
        var hash = GENESIS
        store.tx { c ->
            seq = 1L
            var prev = GENESIS
            // The last row, or the checkpoint when retention deleted every row.
            c.prepareStatement(
                "SELECT seq, hash FROM (SELECT seq, hash FROM audit UNION ALL SELECT seq, hash FROM audit_checkpoint) ORDER BY seq DESC LIMIT 1",
            ).use { st ->
                st.executeQuery().use { if (it.next()) { seq = it.getLong(1) + 1; prev = it.getBytes(2) } }
            }
            val t = target ?: ""
            val ip = ipDisplay ?: ""
            val dev = deviceLabel ?: ""
            hash = chain(prev, seq, at, action.name, t, result.name, ip, dev)
            c.prepareStatement(
                "INSERT INTO audit (seq, at, account_ref, action, target, result, ip_display, device_label, prev_hash, hash) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?)",
            ).use {
                it.setLong(1, seq); it.setLong(2, at); it.setBytes(3, accountRef); it.setString(4, action.name)
                it.setString(5, t); it.setString(6, result.name); it.setString(7, ip); it.setString(8, dev)
                it.setBytes(9, prev); it.setBytes(10, hash)
                it.executeUpdate()
            }
            writeHead(c, seq, hash)
        }
        WebLog.event("audit", LogField.SEQ to seq, LogField.HASH to hash.take(4).joinToString("") { "%02x".format(it) })
    }

    fun forAccount(accountRef: ByteArray, limit: Int, beforeSeq: Long? = null): List<AuditRow> =
        query(accountRef, limit, beforeSeq)

    fun all(limit: Int, beforeSeq: Long? = null): List<AuditRow> = query(null, limit, beforeSeq)

    private fun query(accountRef: ByteArray?, limit: Int, beforeSeq: Long?): List<AuditRow> =
        store.read { c ->
            val where = if (accountRef != null) "account_ref = ? AND seq < ?" else "seq < ?"
            c.prepareStatement("SELECT * FROM audit WHERE $where ORDER BY seq DESC LIMIT ?").use { st ->
                var i = 0
                if (accountRef != null) st.setBytes(++i, accountRef)
                st.setLong(++i, beforeSeq ?: Long.MAX_VALUE)
                st.setInt(++i, limit)
                st.executeQuery().use { rs -> generateSequence { if (rs.next()) row(rs) else null }.toList() }
            }
        }

    /**
     * Walks the chain in order, from the checkpoint if retention left one; [VerifyResult.firstBadSeq] is the first row
     * whose link or hash does not match.
     */
    fun verify(): VerifyResult = store.read { c ->
        var prev = GENESIS
        var lastSeq = 0L
        var expectSeq: Long? = null // the first remaining row must follow the checkpoint directly
        c.prepareStatement("SELECT seq, hash, mac FROM audit_checkpoint").use { st ->
            st.executeQuery().use {
                if (it.next()) {
                    val seq = it.getLong(1)
                    prev = it.getBytes(2)
                    if (!checkpointMac(seq, prev).contentEquals(it.getBytes(3))) return@read VerifyResult(false, seq)
                    expectSeq = seq + 1
                    lastSeq = seq
                }
            }
        }
        c.prepareStatement("SELECT * FROM audit ORDER BY seq").use { st ->
            st.executeQuery().use { rs ->
                while (rs.next()) {
                    val r = row(rs)
                    if (expectSeq != null && r.seq != expectSeq) return@read VerifyResult(false, r.seq)
                    expectSeq = null
                    val expected = chain(r.prevHash, r.seq, r.at, r.action, r.target, r.result, r.ipDisplay, r.deviceLabel)
                    if (!r.prevHash.contentEquals(prev) || !r.hash.contentEquals(expected)) return@read VerifyResult(false, r.seq)
                    prev = r.hash
                    lastSeq = r.seq
                }
            }
        }
        // The MACed head names the newest row ever written: rows cut off the end, or the whole log wiped, show here. A log
        // from before the head existed has none until its next append.
        c.prepareStatement("SELECT seq, hash, mac FROM audit_head").use { st ->
            st.executeQuery().use {
                if (it.next()) {
                    val seq = it.getLong(1)
                    val hash = it.getBytes(2)
                    if (!headMac(seq, hash).contentEquals(it.getBytes(3))) return@read VerifyResult(false, seq)
                    if (seq != lastSeq || !hash.contentEquals(prev)) return@read VerifyResult(false, minOf(seq, lastSeq) + 1)
                }
            }
        }
        VerifyResult(true, null)
    }

    /**
     * Retention: deletes the leading rows older than [cutoff] (unix ms) and stores the hash of the last one deleted as
     * the checkpoint, in one transaction. Stops at the first row that is not older, so what stays is one unbroken
     * chain. Returns how many rows went.
     */
    fun pruneBefore(cutoff: Long): Int = store.tx { c ->
        val keepFrom = c.prepareStatement("SELECT min(seq) FROM audit WHERE at >= ?").use {
            it.setLong(1, cutoff)
            it.executeQuery().use { rs -> rs.next(); rs.getLong(1).takeUnless { _ -> rs.wasNull() } }
        } ?: Long.MAX_VALUE
        val last = c.prepareStatement("SELECT seq, hash FROM audit WHERE seq < ? ORDER BY seq DESC LIMIT 1").use {
            it.setLong(1, keepFrom)
            it.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) to rs.getBytes(2) else null }
        } ?: return@tx 0
        c.prepareStatement("INSERT OR REPLACE INTO audit_checkpoint (id, seq, hash, mac) VALUES (1, ?, ?, ?)").use {
            it.setLong(1, last.first); it.setBytes(2, last.second); it.setBytes(3, checkpointMac(last.first, last.second)); it.executeUpdate()
        }
        val deleted = c.prepareStatement("DELETE FROM audit WHERE seq <= ?").use { it.setLong(1, last.first); it.executeUpdate() }
        // The newest row is what it was, or the checkpoint when every row went.
        c.prepareStatement(
            "SELECT seq, hash FROM (SELECT seq, hash FROM audit UNION ALL SELECT seq, hash FROM audit_checkpoint) ORDER BY seq DESC LIMIT 1",
        ).use { st -> st.executeQuery().use { if (it.next()) writeHead(c, it.getLong(1), it.getBytes(2)) } }
        deleted
    }

    /** Account deletion: replaces the account id in `account_ref` by an HMAC pseudonym. Touches nothing else. */
    fun pseudonymise(accountId: ByteArray) {
        store.tx { c ->
            c.prepareStatement("UPDATE audit SET account_ref = ? WHERE account_ref = ?").use {
                it.setBytes(1, pseudonym(accountId)); it.setBytes(2, accountId); it.executeUpdate()
            }
        }
    }

    /** First 16 bytes of HMAC-SHA-256(audit key, "audit:" || accountId). */
    fun pseudonym(accountId: ByteArray): ByteArray = mac().doFinal("audit:".toByteArray() + accountId).copyOf(16)

    private fun writeHead(c: java.sql.Connection, seq: Long, hash: ByteArray) {
        c.prepareStatement("INSERT OR REPLACE INTO audit_head (id, seq, hash, mac) VALUES (1, ?, ?, ?)").use {
            it.setLong(1, seq); it.setBytes(2, hash); it.setBytes(3, headMac(seq, hash)); it.executeUpdate()
        }
    }

    private fun headMac(seq: Long, hash: ByteArray): ByteArray =
        mac().doFinal("head".toByteArray() + ByteBuffer.allocate(8).putLong(seq).array() + hash)

    private fun checkpointMac(seq: Long, hash: ByteArray): ByteArray =
        mac().doFinal("ckpt".toByteArray() + ByteBuffer.allocate(8).putLong(seq).array() + hash)

    private fun mac(): Mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }

    private fun row(rs: java.sql.ResultSet) = AuditRow(
        rs.getLong("seq"), rs.getLong("at"), rs.getBytes("account_ref"), rs.getString("action"), rs.getString("target"),
        rs.getString("result"), rs.getString("ip_display"), rs.getString("device_label"),
        rs.getBytes("prev_hash"), rs.getBytes("hash"),
    )

    private fun chain(prev: ByteArray, seq: Long, at: Long, vararg text: String): ByteArray {
        val md = mac()
        md.update(prev)
        md.update(ByteBuffer.allocate(16).putLong(seq).putLong(at).array())
        for (s in text) {
            val b = s.toByteArray()
            md.update(ByteBuffer.allocate(4).putInt(b.size).array()) // length prefix: no field can run into the next
            md.update(b)
        }
        return md.doFinal()
    }
}

/** `polarweb audit verify`: prints the result and returns the exit code (0 ok, 1 bad chain). */
fun auditVerifyExitCode(audit: AuditLog, out: PrintStream): Int {
    val r = audit.verify()
    return if (r.ok) { out.println("audit chain ok"); 0 } else { out.println("audit chain BROKEN at seq ${r.firstBadSeq}"); 1 }
}
