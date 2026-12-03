package net.polarsystems.web.metrics

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import net.polarsystems.web.DAY_MS
import net.polarsystems.web.Jobs
import net.polarsystems.web.audit.AuditLog
import net.polarsystems.web.dash.DASH_HOST
import net.polarsystems.web.dash.dashPerson
import net.polarsystems.web.db.Store
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.accountApp
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetricsTest {
    private val hour = METRICS_HOUR_MS

    private fun Store.rows(sql: String): List<List<String>> = read { c ->
        c.createStatement().use { s ->
            s.executeQuery(sql).use { rs -> buildList { while (rs.next()) add((1..rs.metaData.columnCount).map { rs.getString(it) }) } }
        }
    }

    @Test fun `the tables have counters and keys only, no field that could name a person`() {
        val store = Store.open(Files.createTempDirectory("polarweb-metrics").resolve("polarweb.db"))
        store.use {
            assertEquals(listOf("hour", "host_kind", "route", "status", "count", "total_ms", "max_ms"), it.rows("SELECT name FROM pragma_table_info('metrics_hourly')").map { r -> r[0] })
            assertEquals(listOf("hour", "host_kind", "error_class", "count"), it.rows("SELECT name FROM pragma_table_info('metrics_errors_hourly')").map { r -> r[0] })
        }
    }

    @Test fun `counts add up across flushes and within an hour, max is kept, hours stay apart`() {
        val store = Store.open(Files.createTempDirectory("polarweb-metrics").resolve("polarweb.db"))
        val clock = AtomicLong(10 * hour + 5)
        val m = Metrics(store, { clock.get() })
        store.use {
            m.record("account", "/signin", 200, 10, null)
            m.record("account", "/signin", 200, 30, null)
            m.flush()
            m.record("account", "/signin", 200, 20, null)
            m.record("account", "/signin", 500, 5, "java.lang.IllegalStateException")
            m.flush()
            clock.set(11 * hour)
            m.record("account", "/signin", 200, 1, null)
            m.flush()
            m.flush() // nothing new: no change
            assertEquals(
                listOf(listOf("10", "account", "/signin", "200", "3", "60", "30"), listOf("10", "account", "/signin", "500", "1", "5", "5"), listOf("11", "account", "/signin", "200", "1", "1", "1")),
                it.rows("SELECT hour, host_kind, route, status, count, total_ms, max_ms FROM metrics_hourly ORDER BY hour, status"),
            )
            assertEquals(listOf(listOf("10", "account", "java.lang.IllegalStateException", "1")), it.rows("SELECT * FROM metrics_errors_hourly"))
        }
    }

    @Test fun `a request is counted by route template and status, a 500 by exception class, and nothing else`() = accountApp(probes = {
        get("/boom") { error("secret detail") }
    }) {
        browser().get("/signin?email=ann@example.org&token=abc123")
        browser().get("/no/such/page/12345")
        browser().get("/boom")
        browser().on(DASH_HOST).get("/owner/metrics")
        deps.metrics.flush()
        val routes = deps.db.rows("SELECT host_kind, route, status, count FROM metrics_hourly ORDER BY host_kind, route")
        assertContains(routes, listOf("account", "/signin", "200", "1"))
        assertTrue(routes.any { it[1] == "/boom" && it[2] == "500" }, routes.toString())
        assertTrue(routes.any { it[0] == "dash" && it[2] == "404" }, routes.toString())
        val everything = deps.db.rows("SELECT * FROM metrics_hourly UNION ALL SELECT hour, host_kind, error_class, count, 0, 0, 0 FROM metrics_errors_hourly").toString()
        for (secret in listOf("ann@example", "abc123", "12345", "secret detail", "127.0.0.1", "Ktor")) assertFalse(secret in everything, secret)
        assertEquals(listOf(listOf("account", "java.lang.IllegalStateException", "1")), deps.db.rows("SELECT host_kind, error_class, count FROM metrics_errors_hourly"))
    }

    private suspend fun AccountEnv.ownerPage() = dashPerson("boss@example.test", discordId = null).also { deps.accounts.setOwner(it.accountId) }

    @Test fun `the owner sees both windows with error shares and exception classes, and nobody else sees the page`() = accountApp(probes = {
        get("/boom") { error("x") }
    }) {
        val p = ownerPage()
        browser().get("/boom")
        browser().get("/signin")
        val page = p.dash.get("/owner/metrics").bodyAsText()
        assertContains(page, "Last 24 hours")
        assertContains(page, "Last 7 days")
        assertContains(page, "/signin")
        assertContains(page, "java.lang.IllegalStateException")
        assertContains(page, "100.0%") // /boom: one request, and it failed
        assertFalse("<script" in page)
        deps.accounts.clearOwner(p.accountId)
        assertEquals(HttpStatusCode.NotFound, p.dash.get("/owner/metrics").status)
        assertEquals(HttpStatusCode.NotFound, browser().on(DASH_HOST).get("/owner/metrics").status)
    }

    @Test fun `rows older than 90 days are deleted and newer ones stay`() {
        val store = Store.open(Files.createTempDirectory("polarweb-metrics").resolve("polarweb.db"))
        val clock = AtomicLong(1_900_000_000_000L)
        store.use {
            val cutoffHour = (clock.get() - 90 * DAY_MS) / hour
            for (h in listOf(cutoffHour - 1, cutoffHour, cutoffHour + 1)) {
                it.tx { c -> c.createStatement().use { s -> s.executeUpdate("INSERT INTO metrics_hourly VALUES ($h, 'dash', '/', 200, 1, 1, 1)"); s.executeUpdate("INSERT INTO metrics_errors_hourly VALUES ($h, 'dash', 'X', 1)") } }
            }
            Jobs(it, { clock.get() }, AuditLog(it, { clock.get() }, ByteArray(32) { 9 })).runOnce()
            assertEquals(listOf("$cutoffHour", "${cutoffHour + 1}"), it.rows("SELECT hour FROM metrics_hourly ORDER BY hour").map { r -> r[0] })
            assertEquals(2, it.rows("SELECT hour FROM metrics_errors_hourly").size)
        }
    }
}
