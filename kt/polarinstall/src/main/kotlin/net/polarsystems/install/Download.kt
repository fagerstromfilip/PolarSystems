package net.polarsystems.install

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration

fun defaultClient(): HttpClient = HttpClient.newBuilder()
    .followRedirects(HttpClient.Redirect.NORMAL)
    .connectTimeout(Duration.ofSeconds(30))
    .build()

/** Progress is reported at most once per this many bytes, plus once when a download ends. */
private const val PROGRESS_INTERVAL = 256L * 1024

/**
 * Downloads release files from the first base that serves bytes matching [sums].
 *
 * [onProgress] gets `(name, bytes so far, total)` at most every 256 KiB and once when a download
 * ends; `total` comes from Content-Length when the server sends one. A retry on the next base
 * starts again from 0. It may be called on an HTTP client thread.
 */
class Downloader(
    val bases: List<URI>,
    val sums: Sums,
    val client: HttpClient = defaultClient(),
    val requestTimeout: Duration = Duration.ofMinutes(10),
    val onProgress: (name: String, done: Long, total: Long?) -> Unit = { _, _, _ -> },
) {
    fun fetch(name: String, dest: Path): Path {
        if (name !in sums.entries) throw VerificationException("$name is not listed in the sums file")
        val part = dest.resolveSibling(dest.fileName.toString() + ".part")
        var last: Exception = IOException("no download bases configured")
        for (base in bases) {
            var moved = false
            try {
                Files.deleteIfExists(part)
                download(name, URI("${base.toString().trimEnd('/')}/$name"), part)
                sums.verify(name, part)
                Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                moved = true
                return dest
            } catch (e: Exception) {
                last = e
                if (e is InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            } finally {
                // Runs on Errors too; a failing delete must not mask the original exception.
                if (!moved) runCatching { Files.deleteIfExists(part) }
            }
        }
        throw last
    }

    private fun download(name: String, uri: URI, part: Path) {
        if (uri.scheme == "file") {
            Files.copy(Path.of(uri), part, StandardCopyOption.REPLACE_EXISTING)
            val size = Files.size(part)
            onProgress(name, size, size)
            return
        }
        var done = 0L
        var total: Long? = null
        val handler = HttpResponse.BodyHandler { info ->
            val file = HttpResponse.BodySubscribers.ofFile(part)
            if (info.statusCode() !in 200..299) return@BodyHandler file
            total = info.headers().firstValueAsLong("Content-Length").let { if (it.isPresent) it.asLong else null }
            var reported = 0L
            CountingSubscriber(file) { n ->
                done += n
                if (done - reported >= PROGRESS_INTERVAL) {
                    reported = done
                    onProgress(name, done, total)
                }
            }
        }
        val request = HttpRequest.newBuilder(uri).timeout(requestTimeout).GET().build()
        val response = client.send(request, handler)
        if (response.statusCode() !in 200..299) throw IOException("$uri returned HTTP ${response.statusCode()}")
        onProgress(name, done, total)
    }
}

/** Passes the body through to [inner], telling [counted] how many bytes each chunk had. */
private class CountingSubscriber<T>(
    private val inner: HttpResponse.BodySubscriber<T>,
    private val counted: (Long) -> Unit,
) : HttpResponse.BodySubscriber<T> by inner {
    override fun onNext(item: List<ByteBuffer>) {
        val n = item.sumOf { it.remaining().toLong() }
        inner.onNext(item)
        counted(n)
    }
}

fun bases(release: String, env: (String) -> String? = System::getenv): List<URI> {
    env("POLARINSTALL_BASE_URL")?.let { return listOf(URI(it)) }
    return listOf(URI("https://get.polarsystems.net/$release"))
}
