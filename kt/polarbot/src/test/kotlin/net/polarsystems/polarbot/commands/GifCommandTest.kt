package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.imaging.MAX_CAPTION_CHARS
import java.io.ByteArrayInputStream
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GifCommandTest {
    private val cdn = "https://cdn.discordapp.com/attachments/1/2/cat.png?ex=1"

    private fun att(name: String, ct: String?, size: Long, url: String) = AttachmentInfo(name, ct, size, url)

    @Test
    fun onlyDiscordCdnUrlsAreFetched() {
        assertTrue(allowedUrl(cdn))
        assertTrue(allowedUrl("https://media.discordapp.net/external/x/https/example.com/a.png"))
        for (bad in listOf(
            "http://cdn.discordapp.com/a.png",
            "https://cdn.discordapp.com.evil.example/a.png",
            "https://evil.example/cdn.discordapp.com/a.png",
            "https://user:pw@cdn.discordapp.com/a.png",
            "https://cdn.discordapp.com:8443/a.png",
            "https://127.0.0.1/a.png",
            "not a url",
        )) {
            assertFalse(allowedUrl(bad), bad)
        }
    }

    @Test
    fun attachmentsAreCheckedBeforeDownload() {
        assertNull(imageOk(att("a.png", "image/png", 10, cdn)))
        assertNull(imageOk(att("a.JPG", null, 10, cdn)))
        assertEquals("gif-err-unsupported", imageOk(att("a.mp4", "video/mp4", 10, cdn))?.key)
        assertEquals("gif-err-too-large", imageOk(att("a.png", "image/png", MAX_INPUT_BYTES + 1, cdn))?.key)
        assertNotNull(imageOk(att("a.png", "image/png", 10, "https://evil.example/a.png")))
    }

    @Test
    fun messagesYieldAttachmentsFirstThenEmbedsAndTellTooLargeFromNoImage() {
        val proxy = "https://media.discordapp.net/external/x/a.png"
        // An attachment wins over an embed.
        assertEquals(cdn, imageInMessage(MessageImages(listOf(att("a.png", "image/png", 1, cdn)), listOf(proxy))).getOrNull())
        // No usable attachment: the first embed with an image or thumbnail.
        assertEquals(proxy, imageInMessage(MessageImages(listOf(att("a.mp4", "video/mp4", 1, cdn)), listOf(null, proxy))).getOrNull())
        // Embeds off the CDN are not used.
        val evil = imageInMessage(MessageImages(emptyList(), listOf("https://evil.example/a.png")))
        assertEquals("gif-err-no-image", (evil.exceptionOrNull() as RefusalException).refusal.key)
        // A too-large image is reported as such, not as "no image".
        val big = imageInMessage(MessageImages(listOf(att("a.png", "image/png", MAX_INPUT_BYTES + 1, cdn)), emptyList()))
        assertEquals("gif-err-too-large", (big.exceptionOrNull() as RefusalException).refusal.key)
        // ... unless an embed is usable.
        assertEquals(proxy, imageInMessage(MessageImages(listOf(att("a.png", "image/png", MAX_INPUT_BYTES + 1, cdn)), listOf(proxy))).getOrNull())
    }

    @Test
    fun stealNeedsTheCallersHistoryPermission() {
        assertFalse(mayReadHistory(null))
        assertFalse(mayReadHistory(setOf(Permission.VIEW_CHANNEL)))
        assertFalse(mayReadHistory(setOf(Permission.MESSAGE_HISTORY)))
        assertTrue(mayReadHistory(setOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY)))
        assertTrue(mayReadHistory(setOf(Permission.ADMINISTRATOR)))
    }

    @Test
    fun cooldownIsPerUser() {
        val c = Cooldown(COOLDOWN, COOLDOWN_CAP)
        val s = 1_000_000_000L
        assertNull(c.check(900_001, 100 * s))
        assertNotNull(c.check(900_001, 101 * s))
        assertNull(c.check(900_002, 101 * s))
        assertNull(c.check(900_001, 100 * s + COOLDOWN.toNanos()))
    }

    @Test
    fun cooldownMemoryIsCapped() {
        val c = Cooldown(Duration.ofSeconds(5), 4)
        for (u in 1L..4L) assertNull(c.check(u, 0))
        assertNull(c.check(5, 1)) // full and nobody expired: cleared, then recorded
        assertEquals(1, c.size())
    }

    @Test
    fun downloadsAreCutOffAtTheCap() {
        assertEquals(5, readCapped(ByteArrayInputStream(ByteArray(5)), 5).size)
        val e = assertFailsWith<RefusalException> { readCapped(ByteArrayInputStream(ByteArray(6)), 5) }
        assertEquals("gif-err-too-large", e.refusal.key)
    }

    @Test
    fun aWorkerKeepsItsPermitUntilTheConversionReallyEnds() = runBlocking {
        val w = GifWorkers(workers = 1, queueWait = Duration.ofMillis(200), workTimeout = Duration.ofMillis(100), grace = Duration.ofMillis(100))
        val release = CountDownLatch(1)
        val started = CompletableDeferred<Unit>()
        // A conversion that ignores its deadline: the caller gets an error after the grace, but the permit stays taken.
        val first = async {
            runCatching { w.run({ ByteArray(0) }) { _, _ -> started.complete(Unit); release.await() } }
        }
        started.await()
        val r = first.await().exceptionOrNull() as RefusalException
        assertEquals("gif-err-encode", r.refusal.key)
        assertEquals(0, w.available())
        val busy = assertFailsWith<RefusalException> { w.run({ ByteArray(0) }) { _, _ -> 1 } }
        assertEquals("gif-err-busy", busy.refusal.key)
        release.countDown()
        repeat(50) { if (w.available() == 0) delay(20) }
        assertEquals(1, w.available())
        assertEquals(7, w.run({ ByteArray(0) }) { _, _ -> 7 })
        w.shutdown(1_000)
    }

    @Test
    fun aFailedDownloadReleasesThePermit() = runBlocking {
        val w = GifWorkers(workers = 1, queueWait = Duration.ofMillis(100))
        assertFailsWith<RefusalException> { w.run({ throw RefusalException(Refusal("gif-err-download")) }) { _, _ -> 1 } }
        assertEquals(1, w.available())
        w.shutdown(1_000)
    }

    @Test
    fun commandsRunEverywhereAndTextsExist() {
        val cmds = GifCommands.data
        assertEquals(3, cmds.size)
        val everywhere = setOf(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
        for (cmd in cmds) {
            assertTrue(GifCommands.handles(cmd.name), cmd.name)
            val want = if (cmd.name == "steal") setOf(InteractionContextType.GUILD) else everywhere
            assertEquals(want, cmd.contexts.toSet(), cmd.name)
            assertEquals(setOf(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL), cmd.integrationTypes.toSet())
        }
        val slash = cmds[0] as SlashCommandData
        assertEquals(2, slash.options.size)
        assertEquals(MAX_CAPTION_CHARS, slash.options[1].maxLength)
        val tr = Translator()
        for (key in listOf(
            "gif-err-no-image", "gif-err-download", "gif-err-busy", "gif-err-cooldown", "gif-err-too-large", "steal-done",
            "steal-err-none", "steal-err-none-from", "steal-err-no-access", "steal-err-no-history",
        )) {
            assertTrue(tr.has(key), key)
        }
        assertTrue(Commands.open.any { it === GifCommands })
    }

    @Test
    fun stealAuthorizationNeedsMemberOverwritesInTheCache() {
        // JDA drops per-user permission overwrites unless MEMBER_OVERRIDES is cached; /steal's permission check relies on them.
        assertTrue(net.dv8tion.jda.api.utils.cache.CacheFlag.MEMBER_OVERRIDES in net.polarsystems.polarbot.CACHE_FLAGS)
    }

    private fun withServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit, block: suspend (java.net.URI) -> Unit) {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        server.createContext("/") { ex -> try { handler(ex) } catch (_: Exception) {} finally { runCatching { ex.close() } } }
        server.start()
        try {
            runBlocking { block(java.net.URI("http://127.0.0.1:${server.address.port}/a.png")) }
        } finally {
            server.stop(0)
        }
    }

    private fun failureKey(block: suspend () -> Unit): String = runBlocking {
        try { block(); "none" } catch (e: RefusalException) { e.refusal.key }
    }

    @Test
    fun fetchReturnsTheBody() = withServer({ ex ->
        val b = ByteArray(1000) { 7 }
        ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b)
    }) { uri -> assertEquals(1000, fetch(uri).size) }

    @Test
    fun fetchRefusesErrorStatusAndRedirects() {
        for (code in listOf(404, 302)) {
            withServer({ ex ->
                if (code == 302) ex.responseHeaders.add("Location", "https://cdn.discordapp.com/x.png")
                ex.sendResponseHeaders(code, -1)
            }) { uri -> assertEquals("gif-err-download", failureKey { fetch(uri) }, "$code") }
        }
    }

    @Test
    fun fetchRefusesAnAnnouncedOversizeBody() = withServer({ ex ->
        ex.sendResponseHeaders(200, MAX_INPUT_BYTES + 1)
        ex.responseBody.write(1); ex.responseBody.flush()
        Thread.sleep(3000)
    }) { uri -> assertEquals("gif-err-too-large", failureKey { fetch(uri) }) }

    @Test
    fun fetchCutsOffAStreamedBodyOverTheCap() = withServer({ ex ->
        ex.sendResponseHeaders(200, 0) // chunked: no Content-Length to trust
        val chunk = ByteArray(1024 * 1024)
        repeat(9) { ex.responseBody.write(chunk) }
    }) { uri -> assertEquals("gif-err-too-large", failureKey { fetch(uri) }) }

    @Test
    fun aStalledBodyFailsWithinTheTimeoutAndFreesThePermit() = withServer({ ex ->
        ex.sendResponseHeaders(200, 100)
        ex.responseBody.write(ByteArray(10)); ex.responseBody.flush()
        Thread.sleep(15_000)
    }) { uri ->
        val w = GifWorkers(workers = 1, queueWait = Duration.ofMillis(100))
        val t0 = System.nanoTime()
        val key = failureKey { w.run({ fetch(uri, Duration.ofSeconds(1)) }) { _, _ -> 1 } }
        val secs = (System.nanoTime() - t0) / 1e9
        assertEquals("gif-err-download", key)
        assertTrue(secs < 5, "took $secs s")
        assertEquals(1, w.available())
        w.shutdown(1_000)
    }

    @Test
    fun readCappedPresizesFromTheAnnouncedLength() {
        val data = ByteArray(100_000) { it.toByte() }
        assertTrue(data.contentEquals(readCapped(ByteArrayInputStream(data), MAX_INPUT_BYTES, 100_000)))
        assertTrue(data.contentEquals(readCapped(ByteArrayInputStream(data), MAX_INPUT_BYTES, null)))
        assertTrue(data.contentEquals(readCapped(ByteArrayInputStream(data), MAX_INPUT_BYTES, 10)))
    }
}
