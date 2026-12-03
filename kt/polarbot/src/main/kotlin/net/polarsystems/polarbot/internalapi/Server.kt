package net.polarsystems.polarbot.internalapi

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.polarsystems.botapi.BotProtocol
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The internal API on a Unix socket (never TCP): one request per connection, a bounded pool of [poolSize] threads, a [ioTimeoutMs]
 * limit to read the request and again to write the answer. Nothing from a refused frame is logged but the reason.
 */
class InternalApiServer(
    private val path: Path,
    private val key: ByteArray,
    private val handlers: Handlers,
    clock: () -> Long = System::currentTimeMillis,
    poolSize: Int = 8,
    private val ioTimeoutMs: Long = 5_000,
    /** The group that may connect (the dashboard's); `null`: leave the socket's group as it is. */
    private val group: String? = null,
    private val handlerTimeoutMs: Long = 5_000,
) : AutoCloseable {
    private val log = LoggerFactory.getLogger(InternalApiServer::class.java)
    private val verifier = RequestVerifier(key, clock)
    private val pool = ThreadPoolExecutor(
        poolSize, poolSize, 0, TimeUnit.SECONDS, ArrayBlockingQueue(poolSize * 2),
        { r -> Thread(r, "internal-api").apply { isDaemon = true } },
    )
    private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "internal-api-watchdog").apply { isDaemon = true } }
    private var server: ServerSocketChannel? = null

    /** Replaces a stale socket file, binds and sets mode 0660. The accept loop runs on its own thread. */
    fun start() {
        Files.deleteIfExists(path)
        val ch = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            ch.bind(UnixDomainSocketAddress.of(path))
            if (group != null) {
                val principal = path.fileSystem.userPrincipalLookupService.lookupPrincipalByGroupName(group)
                Files.getFileAttributeView(path, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).setGroup(principal)
            }
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-rw----"))
        } catch (e: Exception) {
            ch.close()
            runCatching { Files.deleteIfExists(path) }
            if (group != null) log.error("internal API: could not give the socket to the group group={}", group)
            throw e
        }
        server = ch
        Thread({ acceptLoop(ch) }, "internal-api-accept").apply { isDaemon = true }.start()
        log.info("internal API listening")
    }

    private fun acceptLoop(ch: ServerSocketChannel) {
        while (ch.isOpen) {
            val conn = try {
                ch.accept()
            } catch (_: IOException) {
                if (!ch.isOpen) return
                continue
            }
            try {
                pool.execute { serve(conn) }
            } catch (_: RejectedExecutionException) {
                conn.close()
            }
        }
    }

    private fun serve(ch: SocketChannel) {
        ch.use {
            try {
                val frame = guarded(ch) { BotProtocol.readFrame(Channels.newInputStream(ch)) }
                val reply = when (val checked = verifier.check(frame)) {
                    is Checked.Refused -> {
                        log.warn("internal API request refused reason={}", checked.reason.name.lowercase())
                        refusalFrame()
                    }
                    is Checked.Ok -> try {
                        val r = runBlocking { withTimeout(handlerTimeoutMs) { handlers.handle(checked.request) } }
                        answerFrame(key, checked.request.nonce, r.status, r.body)
                    } catch (e: TimeoutCancellationException) {
                        log.error("internal API handler timed out")
                        refusalFrame()
                    } catch (e: Exception) {
                        log.error("internal API handler failed type={}", e.javaClass.simpleName)
                        answerFrame(key, checked.request.nonce, 500, JsonObject(mapOf("error" to JsonPrimitive("internal"))))
                    }
                }
                guarded(ch) { BotProtocol.writeFrame(Channels.newOutputStream(ch), reply) }
            } catch (e: BotProtocol.FrameTooLarge) {
                log.warn("internal API request refused reason=frame")
                reply(ch, refusalFrame())
            } catch (e: IOException) {
                log.warn("internal API connection dropped type={}", e.javaClass.simpleName)
            } catch (e: Throwable) { // StackOverflowError and the like: this connection gets a refusal, the server lives on
                log.error("internal API request failed type={}", e.javaClass.simpleName)
                reply(ch, refusalFrame())
            }
        }
    }

    private fun reply(ch: SocketChannel, frame: ByteArray) {
        try {
            guarded(ch) { BotProtocol.writeFrame(Channels.newOutputStream(ch), frame) }
        } catch (_: IOException) {
        }
    }

    /** Runs [block]; the connection is closed under it when it takes longer than [ioTimeoutMs]. */
    private fun <T> guarded(ch: SocketChannel, block: () -> T): T {
        val timer: ScheduledFuture<*> = watchdog.schedule({ runCatching { ch.close() } }, ioTimeoutMs, TimeUnit.MILLISECONDS)
        try {
            return block()
        } finally {
            timer.cancel(false)
        }
    }

    override fun close() {
        runCatching { server?.close() }
        pool.shutdownNow()
        watchdog.shutdownNow()
        runCatching { Files.deleteIfExists(path) }
    }
}
