package net.polarsystems.web.metrics

import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallFailed
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.RoutingRoot
import io.ktor.util.AttributeKey
import net.polarsystems.web.config.Hosts
import net.polarsystems.web.db.Store
import net.polarsystems.web.http.requestHost
import kotlin.coroutines.cancellation.CancellationException

const val METRICS_HOUR_MS = 3_600_000L

private data class RouteKey(val hour: Long, val host: String, val route: String, val status: Int)
private data class ErrorKey(val hour: Long, val host: String, val cls: String)

class RouteStat(val host: String, val route: String, val count: Long, val totalMs: Long, val maxMs: Long, val client: Long, val server: Long)

/**
 * Anonymous per-hour aggregates: (hour, host kind, route template, status) with a count and latency, plus 500s by exception
 * class. Counted in memory and added to `metrics_hourly` by [flush]. Nothing about a person ever reaches [record].
 */
class Metrics(private val store: Store, private val clock: () -> Long) {
    private var routes = HashMap<RouteKey, LongArray>() // count, total ms, max ms
    private var errors = HashMap<ErrorKey, Long>()

    @Synchronized fun record(host: String, route: String, status: Int, ms: Long, errorClass: String?) {
        val hour = clock() / METRICS_HOUR_MS
        routes.getOrPut(RouteKey(hour, host, route, status)) { LongArray(3) }.let { it[0]++; it[1] += ms; it[2] = maxOf(it[2], ms) }
        if (errorClass != null) errors.merge(ErrorKey(hour, host, errorClass), 1L, Long::plus)
    }

    @Synchronized private fun drain() = (routes to errors).also { routes = HashMap(); errors = HashMap() }

    /** Adds what was counted since the last call to the table. Safe to call at any time and more than once. */
    fun flush() {
        val (r, e) = drain()
        if (r.isEmpty() && e.isEmpty()) return
        store.tx { c ->
            c.prepareStatement(
                "INSERT INTO metrics_hourly (hour, host_kind, route, status, count, total_ms, max_ms) VALUES (?, ?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT (hour, host_kind, route, status) DO UPDATE SET count = count + excluded.count, " +
                    "total_ms = total_ms + excluded.total_ms, max_ms = max(max_ms, excluded.max_ms)",
            ).use { st ->
                for ((k, v) in r) {
                    st.setLong(1, k.hour); st.setString(2, k.host); st.setString(3, k.route); st.setInt(4, k.status)
                    st.setLong(5, v[0]); st.setLong(6, v[1]); st.setLong(7, v[2])
                    st.executeUpdate()
                }
            }
            c.prepareStatement(
                "INSERT INTO metrics_errors_hourly (hour, host_kind, error_class, count) VALUES (?, ?, ?, ?) " +
                    "ON CONFLICT (hour, host_kind, error_class) DO UPDATE SET count = count + excluded.count",
            ).use { st ->
                for ((k, n) in e) {
                    st.setLong(1, k.hour); st.setString(2, k.host); st.setString(3, k.cls); st.setLong(4, n)
                    st.executeUpdate()
                }
            }
        }
    }

    /** Busiest routes of the last [hours] hours (this hour included), flushed rows only. */
    fun topRoutes(hours: Int, limit: Int = 20): List<RouteStat> = store.read { c ->
        c.prepareStatement(
            "SELECT host_kind, route, sum(count), sum(total_ms), max(max_ms), " +
                "sum(CASE WHEN status BETWEEN 400 AND 499 THEN count ELSE 0 END), sum(CASE WHEN status >= 500 THEN count ELSE 0 END) " +
                "FROM metrics_hourly WHERE hour > ? GROUP BY host_kind, route ORDER BY sum(count) DESC, host_kind, route LIMIT ?",
        ).use { st ->
            st.setLong(1, clock() / METRICS_HOUR_MS - hours); st.setInt(2, limit)
            st.executeQuery().use { rs ->
                buildList { while (rs.next()) add(RouteStat(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7))) }
            }
        }
    }

    fun topErrors(hours: Int, limit: Int = 10): List<Pair<String, Long>> = store.read { c ->
        c.prepareStatement("SELECT error_class, sum(count) FROM metrics_errors_hourly WHERE hour > ? GROUP BY error_class ORDER BY sum(count) DESC, error_class LIMIT ?").use { st ->
            st.setLong(1, clock() / METRICS_HOUR_MS - hours); st.setInt(2, limit)
            st.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1) to rs.getLong(2)) } }
        }
    }
}

private val started = AttributeKey<Long>("metricsStart")
private val failedWith = AttributeKey<String>("metricsFailedWith")
private val templateKey = AttributeKey<String>("metricsRoute")

/** Records one aggregate per answered request on the account, dash and docs hosts; any other host is not counted. */
fun requestMetrics(metrics: Metrics, hosts: Hosts) = createApplicationPlugin("RequestMetrics") {
    onCall { it.attributes.put(started, System.nanoTime()) }
    // The route is known only inside routing, and a failed call is answered outside it, so note the template on the way in.
    application.monitor.subscribe(RoutingRoot.RoutingCallStarted) { it.attributes.put(templateKey, it.template()) }
    on(CallFailed) { call, cause -> if (cause !is CancellationException) call.attributes.put(failedWith, cause.javaClass.name) }
    on(ResponseSent) { call ->
        val host = requestHost(call)
        val kind = when (host) { hosts.account -> "account"; hosts.dash -> "dash"; hosts.docs -> "docs"; else -> return@on }
        val status = call.response.status()?.value ?: return@on
        val ms = (System.nanoTime() - (call.attributes.getOrNull(started) ?: System.nanoTime())) / 1_000_000
        metrics.record(kind, call.attributes.getOrNull(templateKey) ?: "-", status, ms, call.attributes.getOrNull(failedWith).takeIf { status == 500 })
    }
}

/** The matched route template, as the request log prints it; `-` when no route matched. */
private fun RoutingCall.template(): String =
    route.toString().replace(Regex("/\\(method:[A-Z]+\\)$"), "").replace(Regex("/\\(host [^)]*\\)"), "").ifEmpty { "/" }
