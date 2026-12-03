package net.polarsystems.install

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class DownloadTest {
    private val payload = ByteArray(10_000) { (it % 251).toByte() }
    private val sums by lazy { Sums(mapOf("file.bin" to sha256Bytes(payload))) }

    private fun sha256Bytes(b: ByteArray) =
        java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val requests = java.util.concurrent.atomic.AtomicInteger()

    private fun server(body: ByteArray?, status: Int = 200): HttpServer {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex ->
            requests.incrementAndGet()
            if (body == null) {
                ex.sendResponseHeaders(status, -1)
            } else {
                ex.sendResponseHeaders(status, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            ex.close()
        }
        s.start()
        return s
    }

    private fun HttpServer.base() = URI("http://127.0.0.1:${address.port}/rel")

    private fun withDir(block: (Path) -> Unit) {
        val dir = Files.createTempDirectory("dl")
        try {
            block(dir)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun fetchesAndVerifies() = withDir { dir ->
        val s = server(payload)
        try {
            val dest = dir.resolve("out.bin")
            assertEquals(dest, Downloader(listOf(s.base()), sums).fetch("file.bin", dest))
            assertContentEquals(payload, Files.readAllBytes(dest))
            assertFalse(dir.resolve("out.bin.part").exists())
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun truncatedDownloadIsRejectedAndLeavesNoFile() = withDir { dir ->
        val s = server(payload.copyOf(payload.size / 2))
        try {
            val dest = dir.resolve("out.bin")
            assertFailsWith<VerificationException> { Downloader(listOf(s.base()), sums).fetch("file.bin", dest) }
            assertFalse(dest.exists())
            assertFalse(dir.resolve("out.bin.part").exists())
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun fallsBackToSecondBase() = withDir { dir ->
        val bad = server(null, 404)
        val good = server(payload)
        try {
            val dest = dir.resolve("out.bin")
            Downloader(listOf(bad.base(), good.base()), sums).fetch("file.bin", dest)
            assertContentEquals(payload, Files.readAllBytes(dest))
        } finally {
            bad.stop(0)
            good.stop(0)
        }
    }

    @Test
    fun fallsBackAfterBadBytes() = withDir { dir ->
        val bad = server(ByteArray(payload.size) { 7 })
        val good = server(payload)
        try {
            val dest = dir.resolve("out.bin")
            Downloader(listOf(bad.base(), good.base()), sums).fetch("file.bin", dest)
            assertContentEquals(payload, Files.readAllBytes(dest))
            assertFalse(dir.resolve("out.bin.part").exists())
        } finally {
            bad.stop(0)
            good.stop(0)
        }
    }

    @Test
    fun unlistedNameMakesNoRequest() = withDir { dir ->
        val s = server(payload)
        try {
            assertFailsWith<VerificationException> {
                Downloader(listOf(s.base()), sums).fetch("other.bin", dir.resolve("o.bin"))
            }
            assertEquals(0, requests.get())
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun readsFileBases() = withDir { dir ->
        val src = Files.createDirectory(dir.resolve("src"))
        Files.write(src.resolve("file.bin"), payload)
        val dest = dir.resolve("out.bin")
        Downloader(listOf(src.toUri()), sums).fetch("file.bin", dest)
        assertContentEquals(payload, Files.readAllBytes(dest))
    }

    @Test
    fun envOverrideDisablesFallback() {
        assertEquals(listOf(URI("file:///x")), bases("v1") { "file:///x" })
        assertEquals(listOf(URI("https://get.polarsystems.net/v1")), bases("v1") { null })
    }

    @Test
    fun stalledMirrorTimesOutAndNextBaseIsTried() = withDir { dir ->
        val release = java.util.concurrent.CountDownLatch(1)
        val stall = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        stall.createContext("/") { ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.write(payload, 0, 10)
            ex.responseBody.flush()
            release.await(30, java.util.concurrent.TimeUnit.SECONDS)
            ex.close()
        }
        stall.start()
        val good = server(payload)
        try {
            val dest = dir.resolve("out.bin")
            val d = Downloader(listOf(stall.base(), good.base()), sums, requestTimeout = java.time.Duration.ofMillis(700))
            assertEquals(dest, d.fetch("file.bin", dest))
            assertContentEquals(payload, Files.readAllBytes(dest))
        } finally {
            release.countDown()
            stall.stop(0)
            good.stop(0)
        }
    }
}
