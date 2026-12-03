package net.polarsystems.web.auth

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PwnedTest {
    private val paths = CopyOnWriteArrayList<String>()
    private val padding = CopyOnWriteArrayList<String?>()
    @Volatile private var body: (String) -> String = { "" }
    @Volatile private var delayMs = 0L
    @Volatile private var status = 200

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex ->
            paths += ex.requestURI.path
            padding += ex.requestHeaders.getFirst("Add-Padding")
            if (delayMs > 0) Thread.sleep(delayMs)
            val bytes = body(ex.requestURI.path.substringAfterLast('/')).toByteArray()
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val http = HttpClient.newHttpClient()

    @AfterTest fun stop() = server.stop(0)

    private fun hibp(timeout: Duration = Duration.ofSeconds(2)) = HibpPwned(http, CommonList(), base, timeout)

    @Test fun `a listed suffix is pwned and only five hex characters are sent`() = runBlocking {
        val sha = sha1Hex("some-unlisted-passphrase-1")
        body = { "0000000000000000000000000000000000A:0\r\n${sha.substring(5)}:42\r\nFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF:3\r\n" }
        assertTrue(hibp().isPwned("some-unlisted-passphrase-1"))
        assertEquals(1, paths.size)
        assertTrue(Regex("/range/[0-9A-F]{5}").matches(paths[0]), paths[0])
        assertEquals(sha.substring(0, 5), paths[0].substringAfterLast('/'))
        assertEquals("true", padding[0])
    }

    @Test fun `an absent suffix and a padding line are not pwned`() = runBlocking {
        val sha = sha1Hex("some-unlisted-passphrase-2")
        body = { "${sha.substring(5)}:0\r\n1111111111111111111111111111111111A:9\r\n" }
        assertFalse(hibp().isPwned("some-unlisted-passphrase-2"))
    }

    @Test fun `a timeout uses the bundled list`() = runBlocking {
        delayMs = 1500
        val h = hibp(Duration.ofMillis(200))
        assertTrue(h.isPwned("password"))
        assertFalse(h.isPwned("zq-not-a-common-password-8d1f3c9a"))
    }

    @Test fun `a timeout of the caller is not swallowed as if it were the lookup's own`() = runBlocking {
        delayMs = 1500
        var fell = false
        val fallback = object : PwnedCheck { override suspend fun isPwned(password: String) = true.also { fell = true } }
        val h = HibpPwned(http, fallback, base, Duration.ofSeconds(5))
        assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> { kotlinx.coroutines.withTimeout(200) { h.isPwned("password") } }
        assertFalse(fell, "the caller's timeout must not start the fallback")
    }

    @Test fun `an error status uses the bundled list`() = runBlocking {
        status = 503
        assertTrue(hibp().isPwned("password"))
    }

    @Test fun `an unreachable server uses the bundled list`() = runBlocking {
        server.stop(0)
        assertTrue(hibp().isPwned("123456"))
    }
}
