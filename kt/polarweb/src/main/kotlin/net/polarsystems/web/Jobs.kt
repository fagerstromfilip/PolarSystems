package net.polarsystems.web

import net.polarsystems.web.config.WEB_TUNING
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.polarsystems.web.audit.AuditLog
import net.polarsystems.web.db.Store

const val DAY_MS = 86_400_000L
val UNVERIFIED_DAYS: Long get() = WEB_TUNING["retention.unverified_days"]
val SIGNIN_DAYS: Long get() = WEB_TUNING["retention.signin_days"]
val AUDIT_DAYS: Long get() = WEB_TUNING["retention.audit_days"]
val DEVICE_DAYS: Long get() = WEB_TUNING["signin.device_days"]
val METRICS_DAYS: Long get() = WEB_TUNING["retention.metrics_days"]
private const val HOUR_MS = 3_600_000L

/** What one run removed, for the log. */
class JobCounts(val accounts: Int, val signins: Int, val audit: Int, val codes: Int, val devices: Int, val metrics: Int = 0)

/**
 * The retention jobs, run hourly by [start] and callable with a fake [clock] in tests. Everything is a plain `DELETE`
 * with a strict "older than" cut, so a row exactly on the limit stays until the next run.
 */
class Jobs(private val store: Store, private val clock: () -> Long, private val audit: AuditLog) {
    fun runOnce(): JobCounts {
        val now = clock()
        return JobCounts(
            accounts = deleteUnverified(now - UNVERIFIED_DAYS * DAY_MS),
            signins = deleteOld(
                "DELETE FROM signins WHERE (ended_at IS NOT NULL AND ended_at < ?) OR (ended_at IS NULL AND last_seen_at < ?)",
                now - SIGNIN_DAYS * DAY_MS, 2,
            ),
            audit = audit.pruneBefore(now - AUDIT_DAYS * DAY_MS),
            codes = listOf(
                "DELETE FROM email_codes WHERE expires_at < ? OR used_at IS NOT NULL",
                "DELETE FROM handoff_codes WHERE expires_at < ? OR used_at IS NOT NULL",
                "DELETE FROM oauth_states WHERE expires_at < ?",
            ).sumOf { deleteOld(it, now, 1) },
            devices = deleteOld("DELETE FROM devices WHERE last_used_at < ?", now - DEVICE_DAYS * DAY_MS, 1),
            metrics = listOf("DELETE FROM metrics_hourly WHERE hour < ?", "DELETE FROM metrics_errors_hourly WHERE hour < ?")
                .sumOf { deleteOld(it, (now - METRICS_DAYS * DAY_MS) / HOUR_MS, 1) },
        )
    }

    /** Unverified accounts with their audit rows pseudonymised, like a deletion the person asked for. */
    private fun deleteUnverified(cutoff: Long): Int {
        val ids = store.read { c ->
            c.prepareStatement("SELECT id FROM accounts WHERE verified_at IS NULL AND is_owner = 0 AND created_at < ?").use { st ->
                st.setLong(1, cutoff)
                st.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getBytes(1) else null }.toList() }
            }
        }
        return ids.count { id -> net.polarsystems.web.db.AccountData(store).deleteAccount(id, audit.pseudonym(id), unverifiedOnly = true) }
    }

    private fun deleteOld(sql: String, bound: Long, times: Int): Int = store.tx { c ->
        c.prepareStatement(sql).use { st ->
            for (i in 1..times) st.setLong(i, bound)
            st.executeUpdate()
        }
    }

    /** Runs once now and then every hour, until [scope] ends. A failing run is logged and the next one still happens. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        while (true) {
            try {
                val n = runOnce()
                WebLog.event("retention", LogField.COUNT to (n.accounts + n.signins + n.audit + n.codes + n.devices + n.metrics))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                WebLog.error("retention-failed")
            }
            delay(HOUR_MS)
        }
    }
}
