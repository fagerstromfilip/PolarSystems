package net.polarsystems.web.db

import net.polarsystems.web.config.WEB_TUNING

val UNTRUSTED_FREE_FAILS: Int get() = WEB_TUNING["signin.untrusted_free_fails"].toInt()
val DEVICE_FREE_FAILS: Int get() = WEB_TUNING["signin.device_free_fails"].toInt()
val DEVICE_LOCK_MS: Long get() = WEB_TUNING["signin.device_lock_minutes"] * 60_000
const val UNTRUSTED_STALE_MS = 24 * 3_600_000L
const val DEVICE_STALE_MS = 24 * 3_600_000L
val MAX_DEVICES: Int get() = WEB_TUNING["signin.max_devices"].toInt()
val DEVICE_TTL_MS: Long get() = WEB_TUNING["signin.device_days"] * 86_400_000
val LOCK_MAIL_EVERY_MS: Long get() = WEB_TUNING["signin.lock_mail_minutes"] * 60_000

/**
 * Sign-in throttling: `devices` and `account_limits`. Every counter change is one SQL statement, never a read in
 * Kotlin followed by a write, so concurrent failures cannot undercount.
 *
 * `devices.locked_until` likewise doubles as the time of the last failure on that device (below [DEVICE_FREE_FAILS]
 * failures it locks nothing), so a device's failures decay after [DEVICE_STALE_MS] without a new one.
 *
 * `untrusted_locked_until` doubles as the time of the last untrusted failure: below [UNTRUSTED_FREE_FAILS] failures it
 * holds that time and locks nothing; from then on it holds the end of the backoff.
 */
class Limits(private val store: Store) {
    /** `locked_until` of a device that exists for [account] and was used within [DEVICE_TTL_MS], else null. */
    fun deviceLockedUntil(device: ByteArray, account: ByteArray, now: Long): Long? = store.read { c ->
        c.prepareStatement("SELECT locked_until FROM devices WHERE id = ? AND account_id = ? AND last_used_at > ?").use {
            it.setBytes(1, device); it.setBytes(2, account); it.setLong(3, now - DEVICE_TTL_MS)
            it.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
        }
    }

    /** End of the untrusted lockout, or 0 when there is none (including a counter idle for 24 h). */
    fun untrustedLockedUntil(account: ByteArray, now: Long): Long = store.read { c ->
        c.prepareStatement(
            "SELECT untrusted_locked_until FROM account_limits WHERE account_id = ? AND untrusted_fails >= ? " +
                "AND untrusted_locked_until > ?",
        ).use {
            it.setBytes(1, account); it.setInt(2, UNTRUSTED_FREE_FAILS); it.setLong(3, now)
            it.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else 0L }
        }
    }

    /** Counts one failure without a trusted device: 5 free, then 60 s, doubling, capped at 3600 s. */
    fun failUntrusted(account: ByteArray, now: Long) = store.tx { c ->
        c.prepareStatement("INSERT OR IGNORE INTO account_limits (account_id) VALUES (?)").use {
            it.setBytes(1, account); it.executeUpdate()
        }
        c.prepareStatement("UPDATE account_limits SET untrusted_fails = 0 WHERE account_id = ? AND untrusted_locked_until < ?").use {
            it.setBytes(1, account); it.setLong(2, now - UNTRUSTED_STALE_MS); it.executeUpdate()
        }
        c.prepareStatement(
            "UPDATE account_limits SET untrusted_fails = untrusted_fails + 1, untrusted_locked_until = " +
                "CASE WHEN untrusted_fails + 1 >= ?1 THEN ?2 + 1000 * min(3600, 60 * (1 << min(untrusted_fails + 1 - ?1, 20))) " +
                "ELSE ?2 END WHERE account_id = ?3",
        ).use {
            it.setInt(1, UNTRUSTED_FREE_FAILS); it.setLong(2, now); it.setBytes(3, account); it.executeUpdate()
        }
    }

    /**
     * Counts one failure on a trusted device; from the 10th on, that device is locked for 15 minutes. Failures older
     * than [DEVICE_STALE_MS] (counted from the last one) are forgotten first.
     */
    fun failDevice(device: ByteArray, account: ByteArray, now: Long) = store.tx { c ->
        c.prepareStatement("UPDATE devices SET fail_count = 0 WHERE id = ? AND account_id = ? AND locked_until < ?").use {
            it.setBytes(1, device); it.setBytes(2, account); it.setLong(3, now - DEVICE_STALE_MS); it.executeUpdate()
        }
        c.prepareStatement(
            "UPDATE devices SET fail_count = fail_count + 1, " +
                "locked_until = CASE WHEN fail_count + 1 >= ? THEN ? ELSE ? END WHERE id = ? AND account_id = ?",
        ).use {
            it.setInt(1, DEVICE_FREE_FAILS); it.setLong(2, now + DEVICE_LOCK_MS); it.setLong(3, now)
            it.setBytes(4, device); it.setBytes(5, account)
            it.executeUpdate()
        }
    }

    /** A sign-in with a trusted device: clears that device's failures and the untrusted counter. */
    fun succeedTrusted(device: ByteArray, account: ByteArray, now: Long) = store.tx { c ->
        c.prepareStatement("UPDATE devices SET last_used_at = ?, fail_count = 0, locked_until = 0 WHERE id = ? AND account_id = ?").use {
            it.setLong(1, now); it.setBytes(2, device); it.setBytes(3, account); it.executeUpdate()
        }
        c.prepareStatement("UPDATE account_limits SET untrusted_fails = 0, untrusted_locked_until = 0 WHERE account_id = ?").use {
            it.setBytes(1, account); it.executeUpdate()
        }
    }

    /** Registers a new trusted device, drops this account's devices unused for 400 days, and keeps at most [MAX_DEVICES] (oldest use goes first). */
    fun addDevice(device: ByteArray, account: ByteArray, now: Long) = store.tx { c ->
        c.prepareStatement("DELETE FROM devices WHERE account_id = ? AND last_used_at <= ?").use {
            it.setBytes(1, account); it.setLong(2, now - DEVICE_TTL_MS); it.executeUpdate()
        }
        c.prepareStatement(
            "DELETE FROM devices WHERE id IN (SELECT id FROM devices WHERE account_id = ? ORDER BY last_used_at DESC, created_at DESC LIMIT -1 OFFSET ?)",
        ).use {
            it.setBytes(1, account); it.setInt(2, MAX_DEVICES - 1); it.executeUpdate()
        }
        c.prepareStatement("INSERT INTO devices (id, account_id, created_at, last_used_at) VALUES (?, ?, ?, ?)").use {
            it.setBytes(1, device); it.setBytes(2, account); it.setLong(3, now); it.setLong(4, now); it.executeUpdate()
        }
    }

    /** True at most once per hour per account; the check and the update are one statement. */
    fun lockMailDue(account: ByteArray, now: Long): Boolean = store.tx { c ->
        c.prepareStatement("INSERT OR IGNORE INTO account_limits (account_id) VALUES (?)").use {
            it.setBytes(1, account); it.executeUpdate()
        }
        c.prepareStatement(
            "UPDATE account_limits SET last_lock_mail_at = ? WHERE account_id = ? AND (last_lock_mail_at = 0 OR last_lock_mail_at <= ?)",
        ).use {
            it.setLong(1, now); it.setBytes(2, account); it.setLong(3, now - LOCK_MAIL_EVERY_MS)
            it.executeUpdate() == 1
        }
    }
}
