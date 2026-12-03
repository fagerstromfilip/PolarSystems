package net.polarsystems.polarbot.threatlists

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.polarsystems.polarbot.BuildInfo
import net.polarsystems.polarbot.config.ScannerConfig
import net.polarsystems.polarbot.config.ThreatSource
import net.polarsystems.polarbot.config.isValidSourceName
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.ThreatIndex
import net.polarsystems.scan.parseList
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.concurrent.TimeUnit

// Port of crates/polarbot/src/threatlists.rs. A ListSet is one family of lists: the threat lists
// ([scanner] threatlists, cached in <data dir>/threatlists) or the adult-site lists ([scanner] adultlists,
// <data dir>/adultlists); each set has its own index and updater. Lists are cached as <dir>/<name>.txt, loaded at
// startup and refreshed every refreshHours. A download only replaces the cache when it parses to at least one
// entry, so an HTML error page, an empty body or any other garbage keeps the previous list. The cache holds the
// normalized entries (one host per line), written to a temp file and moved into place. Parsing is polar-scan's.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.threatlists.ThreatLists")

/** Timeout for one list download. */
val FETCH_TIMEOUT: Duration = Duration.ofSeconds(60)

/** Connect timeout for one list download (part of [FETCH_TIMEOUT]). */
private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(15)

/** Delay before a failed or rejected download is tried again (capped at the refresh interval). */
val RETRY_AFTER: Duration = Duration.ofHours(1)

/** Most redirects followed (all of them must stay on https). */
const val MAX_REDIRECTS: Int = 5

/** One family of domain lists with its download settings. */
data class ListSet(
    /** `threat` or `adult` (logs only). */
    val kind: String,
    val sources: List<ThreatSource>,
    val refreshHours: Long,
    val maxListBytes: Long,
) {
    companion object {
        /** `[scanner] threatlists`. */
        fun threat(cfg: ScannerConfig) = ListSet("threat", cfg.threatlists, cfg.refreshHours, cfg.maxListBytes)

        /** `[scanner] adultlists`. */
        fun adult(cfg: ScannerConfig) = ListSet("adult", cfg.adultlists, cfg.refreshHours, cfg.maxListBytes)
    }
}

private fun cachePath(dir: Path, name: String): Path = dir.resolve("$name.txt")

/**
 * Builds the index from the cached files of every configured source; missing or unreadable files are skipped
 * (logged).
 */
fun loadCached(dir: Path, set: ListSet): ThreatIndex {
    val kind = set.kind
    val texts = ArrayList<String>(set.sources.size)
    for (source in set.sources) {
        if (!isValidSourceName(source.name)) {
            log.warn("invalid list name; skipped kind={}", kind)
            continue
        }
        try {
            texts += readCapped(cachePath(dir, source.name), set.maxListBytes)
            log.debug("list cache read kind={} source={}", kind, source.name)
        } catch (e: NoSuchFileException) {
            log.info("no cached list yet kind={} source={}", kind, source.name)
        } catch (e: IOException) {
            log.warn("could not read cached list; skipped kind={} source={} error={}", kind, source.name, e.toString())
        }
    }
    val index = ThreatIndex.fromTexts(texts)
    log.info(
        "domain lists loaded kind={} sources={} files={} domains={}",
        kind, set.sources.size, texts.size, index.size,
    )
    return index
}

/** Reads a cache file as (lossy) UTF-8, refusing files over [max] bytes. */
private fun readCapped(path: Path, max: Long): String {
    val len = Files.size(path)
    if (len > max) throw IOException("file is $len bytes, over the $max-byte cap")
    return String(Files.readAllBytes(path), StandardCharsets.UTF_8)
}

/**
 * Writes [bytes] atomically to `<dir>/<name>.txt` if they parse to at least one entry. Returns false (old file
 * kept, nothing created) when the download parses to 0 entries.
 */
fun applyDownload(dir: Path, name: String, bytes: ByteArray): Boolean {
    require(isValidSourceName(name)) { "invalid threat-list name" }
    val text = String(bytes, StandardCharsets.UTF_8)
    val normalized = StringBuilder()
    var entries = 0
    for (host in parseList(text)) {
        normalized.append(host).append('\n')
        entries++
    }
    if (entries == 0) return false

    Files.createDirectories(dir)
    val target = cachePath(dir, name)
    val tmp = dir.resolve(".$name.txt.tmp")
    try {
        writeAndSync(tmp, normalized.toString().toByteArray(StandardCharsets.UTF_8))
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            // A crash in between could leave a partial cache file; say so, it is not expected on the server's filesystem.
            log.warn("atomic rename not supported; replacing the cached list non-atomically list={} dir={}", name, dir)
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    } catch (e: IOException) {
        runCatching { Files.deleteIfExists(tmp) }
        throw e
    }
    syncDir(dir)
    return true
}

private fun writeAndSync(path: Path, data: ByteArray) {
    FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)
        .use { ch ->
            val buf = java.nio.ByteBuffer.wrap(data)
            while (buf.hasRemaining()) ch.write(buf)
            ch.force(true)
        }
}

/** Makes the move durable (best effort; directories cannot be opened this way on Windows). */
private fun syncDir(dir: Path) {
    try {
        FileChannel.open(dir, StandardOpenOption.READ).use { it.force(true) }
    } catch (_: Exception) {
        // best effort
    }
}

fun refreshInterval(set: ListSet): Duration = Duration.ofHours(set.refreshHours.coerceAtLeast(1))

/** Age of a cache file, or null when it is missing or its time is unknown. */
private fun cacheAge(path: Path): Duration? {
    val modified = try {
        Files.getLastModifiedTime(path).toMillis()
    } catch (_: IOException) {
        return null
    }
    // A modification time in the future counts as fresh.
    return Duration.ofMillis((System.currentTimeMillis() - modified).coerceAtLeast(0))
}

/**
 * Delay before a source's first download: none if the cache is missing or stale, otherwise the time left until it
 * is [interval] old.
 */
fun firstDelay(age: Duration?, interval: Duration): Duration =
    if (age == null) Duration.ZERO else (interval - age).let { if (it.isNegative) Duration.ZERO else it }

/** Why a download was refused or failed. */
sealed class DownloadException(message: String) : IOException(message) {
    class Http(detail: String) : DownloadException("request failed: $detail")
    class Status(val code: Int) : DownloadException("HTTP status $code")
    class Html : DownloadException("served as HTML")
    class TooLarge(val max: Long) : DownloadException("larger than the $max-byte cap")
    class Scheme(url: String) : DownloadException("only https URLs are allowed: $url")
    class Redirect(detail: String) : DownloadException("bad redirect: $detail")
}

/** Source of list bytes; injectable so tests never touch the network. */
fun interface ListFetcher {
    /** The body of [url], or a [DownloadException]/[IOException] on any failure. */
    suspend fun fetch(url: String, maxBytes: Long): ByteArray
}

/**
 * HTTP fetcher: https only (the start URL and every redirect hop), at most [MAX_REDIRECTS] redirects, body capped
 * at `maxBytes`, `text/html` refused, [FETCH_TIMEOUT] for the whole transfer. [allowHttp] exists for tests that
 * serve from a local plain-http server.
 */
class HttpListFetcher internal constructor(
    private val allowHttp: Boolean,
    private val allowHttpStart: Boolean = allowHttp,
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(CONNECT_TIMEOUT)
        .build(),
) : ListFetcher {
    constructor() : this(false)

    override suspend fun fetch(url: String, maxBytes: Long): ByteArray = try {
        withTimeout(FETCH_TIMEOUT.toMillis()) { runInterruptible(Dispatchers.IO) { fetchBlocking(url, maxBytes) } }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw DownloadException.Http("timed out")
    }

    private fun checkScheme(uri: URI, start: Boolean) {
        val scheme = uri.scheme?.lowercase()
        val okHttp = if (start) allowHttpStart else allowHttp
        if (scheme == "https" || (okHttp && scheme == "http")) return
        if (start) throw DownloadException.Scheme(scheme ?: "no scheme")
        throw DownloadException.Redirect("only https is allowed")
    }

    private fun fetchBlocking(startUrl: String, max: Long): ByteArray {
        var uri = try {
            URI(startUrl)
        } catch (e: Exception) {
            throw DownloadException.Http("invalid URL")
        }
        checkScheme(uri, start = true)
        var hops = 0
        while (true) {
            val request = HttpRequest.newBuilder(uri)
                .timeout(FETCH_TIMEOUT)
                .header("User-Agent", "PolarBot/${BuildInfo.VERSION}")
                .GET()
                .build()
            val resp = try {
                client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: InterruptedException) {
                throw e
            } catch (e: IOException) {
                throw DownloadException.Http(e.javaClass.simpleName)
            }
            resp.body().use { body ->
                val code = resp.statusCode()
                if (code in 300..399 && code != 304) {
                    val location = resp.headers().firstValue("location").orElse(null)
                        ?: throw DownloadException.Redirect("no Location header")
                    if (++hops > MAX_REDIRECTS) throw DownloadException.Redirect("too many redirects")
                    uri = try {
                        uri.resolve(location)
                    } catch (e: Exception) {
                        throw DownloadException.Redirect("invalid Location")
                    }
                    checkScheme(uri, start = false)
                    return@use
                }
                if (code !in 200..299) throw DownloadException.Status(code)
                val html = resp.headers().firstValue("content-type").map { it.lowercase().contains("html") }
                    .orElse(false)
                if (html) throw DownloadException.Html()
                val announced = resp.headers().firstValueAsLong("content-length").let { if (it.isPresent) it.asLong else -1L }
                if (announced > max) throw DownloadException.TooLarge(max)
                return readCappedBody(body, max)
            }
        }
    }
}

/** Reads [body] fully, aborting as soon as more than [max] bytes arrive. */
internal fun readCappedBody(body: InputStream, max: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = try {
            body.read(buf)
        } catch (e: IOException) {
            throw DownloadException.Http(e.javaClass.simpleName)
        }
        if (n < 0) break
        total += n
        if (total > max) throw DownloadException.TooLarge(max)
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/**
 * Appends [chunk] to [buf] unless that would make it longer than [max] bytes (kept for the streaming cap test; the
 * HTTP path uses [readCappedBody]).
 */
internal fun appendCapped(buf: ByteArrayOutputStream, chunk: ByteArray, max: Long) {
    if (buf.size().toLong() + chunk.size > max) throw DownloadException.TooLarge(max)
    buf.write(chunk)
}

/**
 * The refresh loop of one [ListSet]: downloads every source, [applyDownload]s it, rebuilds and swaps [index],
 * logs counts. A source is first downloaded when its cache file is missing or older than the interval, then every
 * interval. A failed or rejected download is retried after an hour (capped at the interval); the previous list
 * stays in use meanwhile.
 */
class ListUpdater(
    private val index: SharedThreatIndex,
    private val set: ListSet,
    private val dir: Path,
    private val fetcher: ListFetcher = HttpListFetcher(),
    private val interval: Duration = refreshInterval(set),
    private val retry: Duration = minOf(RETRY_AFTER, interval),
    private val loader: (Path, ListSet) -> ThreatIndex = ::loadCached,
) {
    /** Starts [run] in [scope]. */
    fun start(scope: CoroutineScope): Job = scope.launch { run() }

    /** Runs until cancelled; returns at once when no sources are configured. */
    suspend fun run() {
        val kind = set.kind
        if (set.sources.isEmpty()) {
            log.info("no list sources configured; updater not started kind={}", kind)
            return
        }
        val start = System.nanoTime()
        val due = LongArray(set.sources.size) { i ->
            val delayFor = try {
                firstDelay(cacheAge(cachePath(dir, set.sources[i].name)), interval)
            } catch (e: Exception) {
                Duration.ZERO // unreadable cache metadata: download at once
            }
            start + delayFor.toNanos()
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val next = due.min()
            val wait = next - System.nanoTime()
            if (wait > 0) delay(TimeUnit.NANOSECONDS.toMillis(wait) + 1)

            var updated = false
            for ((i, source) in set.sources.withIndex()) {
                if (due[i] > System.nanoTime()) continue
                val ok = refreshOne(source)
                if (ok == true) updated = true
                due[i] = System.nanoTime() + (if (ok == true) interval else retry).toNanos()
            }

            if (updated) {
                try {
                    val rebuilt = withContext(Dispatchers.IO) { loader(dir, set) }
                    val old = index.load().size
                    index.store(rebuilt)
                    log.info("list index swapped kind={} old={} new={}", kind, old, rebuilt.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.error("list index rebuild failed kind={} error={}", kind, e.toString())
                }
            }
        }
    }

    /** True when the cache changed, false when the download was rejected or failed (previous list kept). */
    private suspend fun refreshOne(source: ThreatSource): Boolean {
        val kind = set.kind
        val bytes = try {
            fetcher.fetch(source.url, set.maxListBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("list download failed; keeping the previous list kind={} source={} error={}", kind, source.name, e.message ?: e.javaClass.simpleName)
            return false
        }
        return try {
            val changed = withContext(Dispatchers.IO) { applyDownload(dir, source.name, bytes) }
            if (changed) {
                log.info("list updated kind={} source={} bytes={}", kind, source.name, bytes.size)
            } else {
                log.warn("list download has no valid entries; keeping the previous list kind={} source={} bytes={}", kind, source.name, bytes.size)
            }
            changed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("could not write list cache; keeping the previous list kind={} source={} error={}", kind, source.name, e.toString())
            false
        }
    }
}

/**
 * The two shared indexes (threat and adult lists), loaded from the cache at construction, plus their updaters.
 * The scanner service (Task 8) reads [threat] and [adult].
 */
class ThreatLists(
    scanner: ScannerConfig,
    dataDir: Path,
    private val fetcher: ListFetcher = HttpListFetcher(),
) {
    private val threatSet = ListSet.threat(scanner)
    private val adultSet = ListSet.adult(scanner)
    private val threatDir = dataDir.resolve("threatlists")
    private val adultDir = dataDir.resolve("adultlists")

    val threat: SharedThreatIndex = SharedThreatIndex(safeLoad(threatDir, threatSet))
    val adult: SharedThreatIndex = SharedThreatIndex(safeLoad(adultDir, adultSet))

    /** Starts both updaters in [scope]; they stop with it. */
    fun startUpdaters(scope: CoroutineScope): List<Job> = listOf(
        ListUpdater(threat, threatSet, threatDir, fetcher).start(scope),
        ListUpdater(adult, adultSet, adultDir, fetcher).start(scope),
    )

    private fun safeLoad(dir: Path, set: ListSet): ThreatIndex = try {
        loadCached(dir, set)
    } catch (e: Exception) {
        log.error("could not load the {} lists: {}", set.kind, e.toString())
        ThreatIndex.empty()
    }
}
