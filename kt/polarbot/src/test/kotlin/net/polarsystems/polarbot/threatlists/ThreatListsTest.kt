package net.polarsystems.polarbot.threatlists

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.config.ScannerConfig
import net.polarsystems.polarbot.config.ThreatSource
import net.polarsystems.polarbot.db.Lifecycle
import net.polarsystems.polarbot.db.SCAN_STATS_RETENTION_DAYS
import net.polarsystems.polarbot.db.count
import net.polarsystems.polarbot.db.exec
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.scan.ADULT_REASON_KEY
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.THREAT_REASON_KEY
import net.polarsystems.scan.ThreatIndex
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThreatListsTest {
    @TempDir
    lateinit var tmp: Path

    private fun cfg(vararg names: String) = ListSet.threat(
        ScannerConfig(threatlists = names.map { ThreatSource(it, "https://example.invalid/$it.txt") }),
    )

    private fun entriesIn(dir: Path): List<String> = Files.list(dir).use { s -> s.map { it.fileName.toString() }.sorted().toList() }

    private fun read(p: Path) = Files.readString(p)

    @Test
    fun atomicWriteAndReload() {
        val dir = tmp.resolve("atomic")
        val cfg = cfg("one", "two")
        assertTrue(loadCached(dir, cfg).isEmpty(), "missing dir is not an error")

        val one = "﻿# list\r\nEvil.com\r\n0.0.0.0 phish.net\r\n".toByteArray()
        assertTrue(applyDownload(dir, "one", one))
        assertTrue(applyDownload(dir, "two", "scam.org\n".toByteArray()))
        // No temp file is left behind.
        assertEquals(listOf("one.txt", "two.txt"), entriesIn(dir))
        // The cache holds the normalized entries.
        assertEquals("evil.com\nphish.net\n", read(dir.resolve("one.txt")))

        val idx = loadCached(dir, cfg)
        assertEquals(3, idx.size)
        assertTrue(idx.containsHost("www.evil.com"))
        assertTrue(idx.containsHost("phish.net"))
        assertTrue(idx.containsHost("scam.org"))

        // A newer download replaces the file, and the swapped index follows it.
        assertTrue(applyDownload(dir, "one", "other.com\n".toByteArray()))
        assertEquals(listOf("one.txt", "two.txt"), entriesIn(dir))
        val shared = SharedThreatIndex(idx)
        shared.store(loadCached(dir, cfg))
        val now = shared.load()
        assertFalse(now.containsHost("evil.com"))
        assertTrue(now.containsHost("other.com"))
        assertTrue(now.containsHost("scam.org"))

        // Files of sources no longer configured are ignored.
        assertEquals(1, loadCached(dir, cfg("two")).size)
    }

    @Test
    fun emptyDownloadKeepsPrevious() {
        val dir = tmp.resolve("keep")
        val cfg = cfg("list")
        assertTrue(applyDownload(dir, "list", "evil.com\nphish.net\n".toByteArray()))
        val before = Files.readAllBytes(dir.resolve("list.txt"))

        val broken = listOf(
            byteArrayOf(),
            byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()),
            "\r\n\r\n".toByteArray(),
            "# only comments\r\n! and more\r\n".toByteArray(),
            "<!DOCTYPE html><html><body>evil.com</body></html>".toByteArray(),
            "<html>\nbad.com\n</html>\n".toByteArray(),
            "404: Not Found".toByteArray(),
            "127.0.0.1 localhost\n::1 localhost\n".toByteArray(),
            byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0, 1, 2),
        )
        for (body in broken) {
            assertFalse(applyDownload(dir, "list", body), body.decodeToString())
            assertTrue(before.contentEquals(Files.readAllBytes(dir.resolve("list.txt"))))
        }
        assertEquals(listOf("list.txt"), entriesIn(dir))
        val idx = loadCached(dir, cfg)
        assertEquals(2, idx.size)
        assertTrue(idx.containsHost("evil.com"))

        // Nothing is created for a first download that is broken.
        val fresh = tmp.resolve("keep-fresh")
        assertFalse(applyDownload(fresh, "list", "<html></html>".toByteArray()))
        assertFalse(Files.exists(fresh))
    }

    @Test
    fun applyDownloadRejectsUnsafeNames() {
        val dir = tmp.resolve("names")
        for (name in listOf("../escape", "a/b", "", "UP", ".hidden")) {
            assertFailsWith<IllegalArgumentException>(name) { applyDownload(dir, name, "evil.com\n".toByteArray()) }
        }
        assertFalse(Files.exists(dir))
    }

    @Test
    fun loadCachedSkipsOversizedFiles() {
        val dir = tmp.resolve("oversized")
        assertTrue(applyDownload(dir, "big", "evil.com\nphish.net\n".toByteArray()))
        val c = cfg("big")
        assertTrue(loadCached(dir, c.copy(maxListBytes = 4)).isEmpty())
        assertEquals(2, loadCached(dir, c.copy(maxListBytes = 1024)).size)
    }

    @Test
    fun sizeCapEnforcedWhileStreaming() {
        val buf = ByteArrayOutputStream()
        appendCapped(buf, "12345".toByteArray(), 8)
        appendCapped(buf, "678".toByteArray(), 8)
        val e = assertFailsWith<DownloadException.TooLarge> { appendCapped(buf, "9".toByteArray(), 8) }
        assertEquals(8, e.max)
        assertEquals("12345678", buf.toString())
        // The body reader applies the same cap.
        assertFailsWith<DownloadException.TooLarge> { readCappedBody("123456789".byteInputStream(), 8) }
        assertEquals(8, readCappedBody("12345678".byteInputStream(), 8).size)
    }

    @Test
    fun firstDownloadWaitsForStaleCacheOnly() {
        val day = Duration.ofHours(24)
        assertEquals(Duration.ZERO, firstDelay(null, day))
        assertEquals(Duration.ZERO, firstDelay(day.multipliedBy(2), day))
        assertEquals(day.minusHours(1), firstDelay(Duration.ofHours(1), day))
        assertEquals(day, firstDelay(Duration.ZERO, day))
        assertEquals(day, refreshInterval(ListSet.threat(ScannerConfig())))
        assertEquals(day, refreshInterval(ListSet.adult(ScannerConfig())))
        assertEquals(Duration.ofHours(1), RETRY_AFTER)
    }

    @Test
    fun updaterExitsOnShutdown() = runBlocking {
        val dir = tmp.resolve("shutdown")
        // A fresh cache, so no download is due before the shutdown.
        assertTrue(applyDownload(dir, "list", "evil.com\n".toByteArray()))
        val fetcher = ListFetcher { _, _ -> error("no download expected") }
        val index = SharedThreatIndex()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val job = ListUpdater(index, cfg("list"), dir, fetcher).start(scope)
        withTimeout(5000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)

        // No sources: returns at once.
        withTimeout(5000) { ListUpdater(index, cfg(), dir, fetcher).run() }
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun adultHostsFileParsesLikeAThreatList() {
        val dir = tmp.resolve("adult")
        val set = ListSet.adult(ScannerConfig())
        assertEquals("adult", set.kind)
        val name = set.sources[0].name
        val hosts = (
            "# Title: StevenBlack/hosts extension porn\n127.0.0.1 localhost\n" +
                "0.0.0.0 0.0.0.0\n0.0.0.0 pornhub.com\n0.0.0.0 www.pornhub.com\n" +
                "0.0.0.0 nsfw.reddit.com\n0.0.0.0 discord.com\n"
            ).toByteArray()
        assertTrue(applyDownload(dir, name, hosts))
        val idx = loadCached(dir, set)
        assertTrue(idx.containsHost("pornhub.com"))
        assertTrue(idx.containsHost("de.pornhub.com"))
        assertTrue(idx.containsHost("nsfw.reddit.com"))
        assertFalse(idx.containsHost("www.reddit.com"))
        assertFalse(idx.containsHost("reddit.com"))
        // Official domains are dropped even when a list names them.
        assertFalse(idx.containsHost("discord.com"))
        // HTML or garbage never replaces the cache.
        val before = Files.readAllBytes(dir.resolve("$name.txt"))
        assertFalse(applyDownload(dir, name, "<html>pornhub.com</html>".toByteArray()))
        assertTrue(before.contentEquals(Files.readAllBytes(dir.resolve("$name.txt"))))
    }

    @Test
    fun reasonKeysAreTranslated() {
        val tr = Translator()
        for (key in listOf(THREAT_REASON_KEY, ADULT_REASON_KEY)) {
            assertTrue(tr.has(key), key)
            val text = tr.t(Locale.EN, key, mapOf("domain" to "evil.com"))
            assertTrue("evil.com" in text, text)
        }
    }

    // ---- beyond the Rust tests: the updater loop, the HTTP fetcher and the purge ----

    private class FakeFetcher(var body: () -> ByteArray) : ListFetcher {
        val calls = AtomicInteger()
        override suspend fun fetch(url: String, maxBytes: Long): ByteArray {
            calls.incrementAndGet()
            return body()
        }
    }

    private fun waitUntil(cond: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!cond()) {
            check(System.nanoTime() < end) { "condition not reached" }
            Thread.sleep(5)
        }
    }

    @Test
    fun updaterDownloadsSwapsAndKeepsThePreviousListOnFailure() = runBlocking {
        val dir = tmp.resolve("updater")
        assertTrue(applyDownload(dir, "list", "old.com\n".toByteArray()))
        // Make the cache stale so the first download is due at once.
        Files.setLastModifiedTime(dir.resolve("list.txt"), java.nio.file.attribute.FileTime.fromMillis(0))
        val index = SharedThreatIndex(loadCached(dir, cfg("list")))
        assertTrue(index.load().containsHost("old.com"))

        val fetcher = FakeFetcher { "new.com\n".toByteArray() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val updater = ListUpdater(index, cfg("list"), dir, fetcher, interval = Duration.ofMillis(40), retry = Duration.ofMillis(40))
        val job = updater.start(scope)
        waitUntil { index.load().containsHost("new.com") }
        assertFalse(index.load().containsHost("old.com"))
        assertEquals("new.com\n", read(dir.resolve("list.txt")))

        // HTML, empty and failing downloads keep the list; the source is retried.
        for (bad in listOf<() -> ByteArray>(
            { "<html>x.com</html>".toByteArray() },
            { byteArrayOf() },
            { throw IOException("boom") },
        )) {
            fetcher.body = bad
            val seen = fetcher.calls.get()
            waitUntil { fetcher.calls.get() >= seen + 2 }
            assertTrue(index.load().containsHost("new.com"))
            assertEquals("new.com\n", read(dir.resolve("list.txt")))
        }
        job.cancelAndJoin()
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun updaterSurvivesARebuildFailure() = runBlocking {
        val dir = tmp.resolve("rebuild")
        assertTrue(applyDownload(dir, "list", "old.com\n".toByteArray()))
        Files.setLastModifiedTime(dir.resolve("list.txt"), java.nio.file.attribute.FileTime.fromMillis(0))
        val index = SharedThreatIndex(loadCached(dir, cfg("list")))
        val fetcher = FakeFetcher { "new.com\n".toByteArray() }
        val loads = AtomicInteger()
        val loader: (Path, ListSet) -> ThreatIndex = { d, s ->
            if (loads.incrementAndGet() == 1) throw IllegalStateException("rebuild boom") else loadCached(d, s)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val job = ListUpdater(index, cfg("list"), dir, fetcher, Duration.ofMillis(40), Duration.ofMillis(40), loader).start(scope)
        waitUntil { index.load().containsHost("new.com") }
        assertTrue(loads.get() >= 2, "the loop kept running after the failed rebuild")
        assertTrue(job.isActive)
        job.cancelAndJoin()
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun freshCacheIsNotDownloadedBeforeItIsDue() = runBlocking {
        val dir = tmp.resolve("fresh")
        assertTrue(applyDownload(dir, "list", "old.com\n".toByteArray()))
        val fetcher = FakeFetcher { "new.com\n".toByteArray() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val job = ListUpdater(SharedThreatIndex(), cfg("list"), dir, fetcher).start(scope)
        Thread.sleep(150)
        assertEquals(0, fetcher.calls.get())
        job.cancelAndJoin()
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun threatListsLoadFromTheCacheAtConstruction() {
        val scanner = ScannerConfig()
        val data = tmp.resolve("data")
        assertTrue(applyDownload(data.resolve("threatlists"), scanner.threatlists[0].name, "evil.com\n".toByteArray()))
        assertTrue(applyDownload(data.resolve("adultlists"), scanner.adultlists[0].name, "adult.example\n".toByteArray()))
        val lists = ThreatLists(scanner, data, ListFetcher { _, _ -> error("no network") })
        assertTrue(lists.threat.load().containsHost("evil.com"))
        assertFalse(lists.threat.load().containsHost("adult.example"))
        assertTrue(lists.adult.load().containsHost("adult.example"))
    }

    private fun withServer(block: (HttpServer, String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        try {
            block(server, "http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun HttpServer.serve(path: String, status: Int, body: ByteArray, vararg headers: Pair<String, String>) {
        createContext(path) { ex ->
            headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
            ex.close()
        }
    }

    @Test
    fun httpFetcherEnforcesHttpsRedirectsHtmlAndSize() = runBlocking {
        // https only by default (nothing is sent for an http URL).
        assertFailsWith<DownloadException.Scheme> { HttpListFetcher().fetch("http://127.0.0.1:1/x", 100) }
        assertFailsWith<DownloadException.Http> { HttpListFetcher().fetch("not a url", 100) }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
        try {
            val base = "http://127.0.0.1:${srv.address.port}"
            val f = HttpListFetcher(allowHttp = true)
            srv.serve("/ok", 200, "evil.com\n".toByteArray())
            srv.serve("/html", 200, "<html></html>".toByteArray(), "Content-Type" to "text/html; charset=utf-8")
            srv.serve("/big", 200, ByteArray(100) { 'a'.code.toByte() })
            srv.serve("/404", 404, "nope".toByteArray())
            srv.serve("/hop", 302, ByteArray(0), "Location" to "/ok")
            srv.serve("/hop-abs", 302, ByteArray(0), "Location" to "http://127.0.0.1:${srv.address.port}/ok")
            srv.serve("/loop", 302, ByteArray(0), "Location" to "/loop")
            srv.serve("/tohttps-less", 302, ByteArray(0), "Location" to "ftp://example.com/x")
            assertEquals("evil.com\n", f.fetch("$base/ok", 100).decodeToString())
            assertEquals("evil.com\n", f.fetch("$base/hop", 100).decodeToString())
            assertFailsWith<DownloadException.Html> { f.fetch("$base/html", 100) }
            assertFailsWith<DownloadException.TooLarge> { f.fetch("$base/big", 99) }
            assertEquals(100, f.fetch("$base/big", 100).size)
            assertEquals(404, assertFailsWith<DownloadException.Status> { f.fetch("$base/404", 100) }.code)
            assertFailsWith<DownloadException.Redirect> { f.fetch("$base/loop", 100) }
            assertFailsWith<DownloadException.Redirect> { f.fetch("$base/tohttps-less", 100) }
            // Without allowHttp an http start URL is refused.
            assertFailsWith<DownloadException.Scheme> { HttpListFetcher().fetch("$base/ok", 100) }
            // An http start URL that is let through still cannot redirect to http (https -> http downgrade).
            val startOnly = HttpListFetcher(allowHttp = false, allowHttpStart = true)
            assertEquals("evil.com\n", startOnly.fetch("$base/ok", 100).decodeToString())
            assertFailsWith<DownloadException.Redirect> { startOnly.fetch("$base/hop-abs", 100) }
            // A chunked body without Content-Length is capped while streaming.
            srv.createContext("/chunked") { ex ->
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { out -> repeat(10) { out.write(ByteArray(20) { 'a'.code.toByte() }); out.flush() } }
            }
            assertFailsWith<DownloadException.TooLarge> { f.fetch("$base/chunked", 150) }
            assertEquals(200, f.fetch("$base/chunked", 200).size)
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun purgeDropsScanStatsOlderThanThirtyDays() {
        val db = openTempDb(tmp)
        val now = 100L * 86_400 + 5_000
        val today = 100L * 86_400
        val cutoff = today - SCAN_STATS_RETENTION_DAYS * 86_400
        for (day in listOf(cutoff - 86_400, cutoff, today)) {
            db.exec("INSERT INTO scan_stats (guild_id, day, flagged, acted) VALUES (1, ?, 1, 0)", day)
        }
        val lifecycle = Lifecycle(db, now = { now })
        assertEquals(1, lifecycle.purgeOnce(), "only the row before the cutoff goes")
        assertEquals(2, db.count("SELECT COUNT(*) FROM scan_stats"))
        assertEquals(0, db.count("SELECT COUNT(*) FROM scan_stats WHERE day < ?", cutoff))
        assertEquals(0, lifecycle.purgeOnce())
    }
}
