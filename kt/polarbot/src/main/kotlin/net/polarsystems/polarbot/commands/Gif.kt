package net.polarsystems.polarbot.commands

import net.polarsystems.polarbot.config.BOT_TUNING
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.MessageContextInteractionEvent
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.dv8tion.jda.api.utils.FileUpload
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.BuildInfo
import net.polarsystems.polarbot.imaging.Gif
import net.polarsystems.polarbot.imaging.ImagingException
import net.polarsystems.polarbot.imaging.MAX_CAPTION_CHARS
import net.polarsystems.polarbot.imaging.makeGif
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// `/gif image: [caption:]`, the "Make GIF" message command and `/steal`: an image as a GIF with an optional caption bar
// (see imaging/Imaging.kt). They run everywhere (servers, DMs, user install), need no guild settings, and answer
// publicly; refusals are ephemeral before the interaction is acknowledged and edit the reply afterwards.
//
// Only images on Discord's CDN are downloaded (the attachment or embed of the interaction, never a URL a user typed),
// at most MAX_INPUT_BYTES. Images are processed in memory and never stored. A per-user cooldown and a small worker limit
// keep the CPU work bounded.

/** The message command's name (right-click a message, Apps). */
const val MENU_NAME: String = "Make GIF"

/** Largest image downloaded. */
val MAX_INPUT_BYTES: Long get() = BOT_TUNING["gif.max_input_bytes"]

/** Recent messages `/steal` looks through. */
internal val STEAL_SCAN: Int get() = BOT_TUNING["gif.steal_scan"].toInt()

/** `/steal` reads the channel before acknowledging; Discord drops answers after 3 s. */
internal val STEAL_LOOKUP_TIMEOUT: Duration = Duration.ofMillis(2500)

/** GIFs made at once; more wait up to [QUEUE_WAIT], then get "busy". */
internal val WORKERS: Int get() = BOT_TUNING["gif.workers"].toInt()
internal val QUEUE_WAIT: Duration get() = Duration.ofSeconds(BOT_TUNING["gif.queue_wait_secs"])

/** Longest a single conversion may take; the worker stops itself at this deadline. */
internal val WORK_TIMEOUT: Duration get() = Duration.ofSeconds(BOT_TUNING["gif.work_timeout_secs"])

/** Extra wait for the worker to notice its deadline before the user gets an error. */
internal val WORK_GRACE: Duration = Duration.ofSeconds(5)

/** Minimum time between two GIFs of one user. */
internal val COOLDOWN: Duration get() = Duration.ofSeconds(BOT_TUNING["gif.cooldown_secs"])

/** Users remembered for the cooldown; older entries are dropped first. */
internal const val COOLDOWN_CAP: Int = 4096
private val DOWNLOAD_TIMEOUT: Duration get() = Duration.ofSeconds(BOT_TUNING["gif.download_timeout_secs"])

/** Hosts images are downloaded from: Discord's CDN and its media proxy. */
private val ALLOWED_HOSTS = setOf("cdn.discordapp.com", "media.discordapp.net")

/** Extensions accepted when an attachment has no content type. */
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif")

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.gif")

/** A request that failed: the Fluent key and its arguments. */
internal data class Refusal(val key: String, val args: Map<String, String> = emptyMap())

internal fun tooLarge() = Refusal("gif-err-too-large", mapOf("mb" to (MAX_INPUT_BYTES / 1024 / 1024).toString()))

internal fun ImagingException.toRefusal(): Refusal = if (this is ImagingException.TooLarge) tooLarge() else Refusal(i18nKey)

/** What we know of a message attachment. */
internal class AttachmentInfo(val filename: String, val contentType: String?, val size: Long, val url: String)

/** The parts of a message that can hold an image: attachments, and the media-proxy URL of each embed's image/thumbnail. */
internal class MessageImages(val attachments: List<AttachmentInfo>, val embedProxyUrls: List<String?>)

internal fun Message.images() = MessageImages(
    attachments.map { AttachmentInfo(it.fileName, it.contentType, it.size.toLong(), it.url) },
    embeds.map { e -> e.image?.proxyUrl ?: e.thumbnail?.proxyUrl },
)

/** https on Discord's CDN only, no credentials or port. */
internal fun allowedUrl(raw: String): Boolean {
    val uri = try {
        URI(raw)
    } catch (_: Exception) {
        return false
    }
    return uri.scheme == "https" && uri.rawUserInfo == null && uri.port == -1 && uri.host in ALLOWED_HOSTS
}

/** An image by its announced type, or by its extension when it has no type. */
internal fun looksLikeImage(filename: String, contentType: String?): Boolean =
    if (contentType != null) contentType.startsWith("image/") else filename.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

/** An attachment we can read: an image type (or extension), within the size limit, on the CDN. `null` when it is. */
internal fun imageOk(a: AttachmentInfo): Refusal? {
    if (!looksLikeImage(a.filename, a.contentType)) return Refusal("gif-err-unsupported")
    if (a.size > MAX_INPUT_BYTES) return tooLarge()
    if (!allowedUrl(a.url)) return Refusal("gif-err-no-image")
    return null
}

/** The first usable image of a message: an image attachment, else an embed's image or thumbnail (via the media proxy). */
internal fun imageInMessage(m: MessageImages): Result<String> {
    var tooBig = false
    for (a in m.attachments) {
        val r = imageOk(a)
        if (r == null) return Result.success(a.url)
        if (r.key == "gif-err-too-large") tooBig = true
    }
    val embedded = m.embedProxyUrls.firstNotNullOfOrNull { it }
    return when {
        embedded != null && allowedUrl(embedded) -> Result.success(embedded)
        tooBig -> Result.failure(RefusalException(tooLarge()))
        else -> Result.failure(RefusalException(Refusal("gif-err-no-image")))
    }
}

internal class RefusalException(val refusal: Refusal) : Exception(refusal.key)

/** The caller's permissions in the channel include viewing it and reading its history (or administrator). */
internal fun mayReadHistory(perms: Set<Permission>?): Boolean = perms != null &&
    (Permission.ADMINISTRATOR in perms || (Permission.VIEW_CHANNEL in perms && Permission.MESSAGE_HISTORY in perms))

/** A per-user minimum time between uses; at most [cap] users are remembered. */
internal class Cooldown(private val window: Duration, private val cap: Int) {
    private val last = HashMap<Long, Long>()

    /** Nanoseconds [user] still has to wait at [now] (a [System.nanoTime] value); otherwise records [now] and returns `null`. */
    @Synchronized
    fun check(user: Long, now: Long): Long? {
        val w = window.toNanos()
        last[user]?.let { t ->
            val since = maxOf(now - t, 0)
            if (since < w) return w - since
        }
        if (last.size >= cap) {
            last.entries.removeIf { maxOf(now - it.value, 0) >= w }
            if (last.size >= cap) last.clear()
        }
        last[user] = now
        return null
    }

    @Synchronized
    fun size(): Int = last.size
}

/**
 * Reads at most [max] bytes from [input]. Throws [RefusalException] (too large) as soon as the limit is passed, without
 * trusting any announced length. [expected] (a Content-Length) only presizes the buffer, so a well-formed response is
 * read into one array without copies.
 */
internal fun readCapped(input: InputStream, max: Long, expected: Long? = null): ByteArray {
    var buf = ByteArray((expected ?: (64L * 1024)).coerceIn(1L, max).toInt())
    var n = 0
    while (true) {
        if (n == buf.size) {
            // Full: one more byte tells whether the body goes on (and whether we may still take it).
            val next = input.read()
            if (next < 0) break
            if (n >= max) throw RefusalException(tooLarge())
            buf = buf.copyOf(minOf(max, n * 2L).toInt())
            buf[n++] = next.toByte()
            continue
        }
        val r = input.read(buf, n, buf.size - n)
        if (r < 0) break
        n += r
    }
    return if (n == buf.size) buf else buf.copyOf(n)
}

/** What to convert: the image URL and the caption; for `/steal` also whose image it was. */
internal class Job(val url: String, val caption: String?, val owner: Long?)

private fun cleanCaptionOption(raw: String?): String? = raw?.takeIf { it.isNotBlank() }

private val httpClient: HttpClient by lazy {
    HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(5))
        .build()
}

/** `url`, which must pass [allowedUrl], at most [MAX_INPUT_BYTES], within [DOWNLOAD_TIMEOUT] overall. */
internal suspend fun download(url: String): ByteArray {
    if (!allowedUrl(url)) throw RefusalException(Refusal("gif-err-no-image"))
    return fetch(URI(url))
}

/**
 * GETs [uri] without following redirects; the whole transfer (headers and body) is bounded by [timeout]. Does no
 * allow-list check: callers do ([download]).
 */
internal suspend fun fetch(uri: URI, timeout: Duration = DOWNLOAD_TIMEOUT, client: HttpClient = httpClient): ByteArray {
    val started = System.nanoTime()
    val request = HttpRequest.newBuilder(uri)
        .timeout(timeout)
        .header("User-Agent", "PolarBot/${BuildInfo.VERSION}")
        .GET()
        .build()
    try {
        val resp = withTimeout(timeout.toMillis()) { client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).await() }
        val body = resp.body()
        try {
            if (resp.statusCode() !in 200..299) {
                log.warn("gif download refused: status {}", resp.statusCode())
                throw downloadFailed()
            }
            val announced = resp.headers().firstValueAsLong("content-length").let { if (it.isPresent) it.asLong else null }
            if (announced != null && announced > MAX_INPUT_BYTES) throw RefusalException(tooLarge())
            // A blocked read ignores coroutine cancellation, so a watchdog closes the stream when time is up.
            val left = (timeout.toNanos() - (System.nanoTime() - started)).coerceAtLeast(0)
            val timedOut = AtomicBoolean(false)
            return coroutineScope {
                val watchdog = launch {
                    delay(TimeUnit.NANOSECONDS.toMillis(left) + 1)
                    timedOut.set(true)
                    runCatching { body.close() }
                }
                try {
                    val bytes = runInterruptible(Dispatchers.IO) { readCapped(body, MAX_INPUT_BYTES, announced) }
                    if (timedOut.get() || (announced != null && bytes.size.toLong() != announced)) throw downloadFailed()
                    bytes
                } catch (e: IOException) {
                    throw downloadFailed()
                } finally {
                    watchdog.cancel()
                }
            }
        } finally {
            runCatching { body.close() }
        }
    } catch (e: TimeoutCancellationException) {
        throw downloadFailed()
    } catch (e: CancellationException) {
        throw e
    } catch (e: RefusalException) {
        throw e
    } catch (e: Exception) {
        log.warn("gif download failed: {}", e.javaClass.simpleName)
        throw downloadFailed()
    }
}

private fun downloadFailed() = RefusalException(Refusal("gif-err-download"))

/** Runs conversions on a small dedicated pool of [WORKERS] threads, holding a permit until a conversion really ends. */
internal class GifWorkers(
    private val workers: Int = WORKERS,
    private val queueWait: Duration = QUEUE_WAIT,
    private val workTimeout: Duration = WORK_TIMEOUT,
    private val grace: Duration = WORK_GRACE,
) {
    private val permits = Semaphore(workers)
    private val pool = Executors.newFixedThreadPool(workers) { r ->
        Thread(r, "polarbot-gif").apply { isDaemon = true }
    }

    /** Permits not in use. */
    fun available(): Int = permits.availablePermits

    suspend fun <T> run(fetch: suspend () -> ByteArray, convert: (ByteArray, Long) -> T): T {
        withTimeoutOrNull(queueWait.toMillis()) { permits.acquire() } ?: throw RefusalException(Refusal("gif-err-busy"))
        var handedOff = false
        try {
            val bytes = fetch()
            val deadline = System.nanoTime() + workTimeout.toNanos()
            // A plain Runnable, so the release never depends on the future's state (a cancelled future would skip a lambda).
            val work = CompletableFuture<T>()
            pool.execute {
                try {
                    work.complete(convert(bytes, deadline))
                } catch (t: Throwable) {
                    work.completeExceptionally(t)
                } finally {
                    permits.release()
                }
            }
            handedOff = true
            return try {
                withTimeout((workTimeout + grace).toMillis()) { work.await() }
            } catch (e: TimeoutCancellationException) {
                log.warn("gif conversion timed out")
                throw RefusalException(Refusal("gif-err-encode"))
            } catch (e: ImagingException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("gif worker failed", e)
                throw RefusalException(Refusal("gif-err-decode"))
            }
        } finally {
            if (!handedOff) permits.release()
        }
    }

    /** Stops the pool and waits at most [waitMs] (not at all if 0) for running conversions. */
    fun shutdown(waitMs: Long) {
        pool.shutdown()
        if (waitMs > 0) pool.awaitTermination(waitMs, TimeUnit.MILLISECONDS)
    }
}

private val cooldowns = Cooldown(COOLDOWN, COOLDOWN_CAP)
private val workersLazy = lazy { GifWorkers() }
private val workers by workersLazy

/** Ends the /gif worker threads, if any were started. Call once handlers have drained. */
fun shutdownGifWorkers(waitMs: Long) {
    if (workersLazy.isInitialized()) workers.shutdown(waitMs)
}

private fun slash(): CommandData = Jda.slash("gif", CommandDefs.desc("cmd-gif-desc"))
    .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
    .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)
    .addOptions(
        OptionData(OptionType.ATTACHMENT, "image", CommandDefs.desc("cmd-gif-opt-image-desc"), true),
        OptionData(OptionType.STRING, "caption", CommandDefs.desc("cmd-gif-opt-caption-desc"), false).setMaxLength(MAX_CAPTION_CHARS),
    )

private fun menu(): CommandData = Jda.message(MENU_NAME)
    .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
    .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)

private fun steal(): CommandData = Jda.slash("steal", CommandDefs.desc("cmd-steal-desc"))
    .setContexts(InteractionContextType.GUILD)
    .setIntegrationTypes(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)
    .addOptions(
        OptionData(OptionType.USER, "from", CommandDefs.desc("cmd-steal-opt-from-desc"), false),
        OptionData(OptionType.STRING, "caption", CommandDefs.desc("cmd-gif-opt-caption-desc"), false).setMaxLength(MAX_CAPTION_CHARS),
    )

/** `/gif`, "Make GIF" and `/steal`. */
object GifCommands : OpenCommand {
    override val data: List<CommandData> = listOf(slash(), menu(), steal())

    override fun handles(name: String): Boolean = name == "gif" || name == MENU_NAME || name == "steal"

    override suspend fun handle(app: App, event: GenericCommandInteractionEvent) {
        val locale = Locale.fromDiscordOrDefault(event.userLocale.locale)
        val command = event.name
        cooldowns.check(event.user.idLong, System.nanoTime())?.let { waitNanos ->
            val secs = maxOf(TimeUnit.NANOSECONDS.toSeconds(waitNanos), 1)
            return refuseNow(app, event, command, locale, Refusal("gif-err-cooldown", mapOf("secs" to secs.toString())))
        }
        // Everything that can be refused at once is checked before acknowledging, so the user gets a clear "only you can
        // see this" answer instead of a vanishing "thinking...".
        val job = try {
            when {
                command == "steal" -> try {
                    withTimeout(STEAL_LOOKUP_TIMEOUT.toMillis()) { jobFromChannel(app, event) }
                } catch (e: TimeoutCancellationException) {
                    throw RefusalException(Refusal("gif-err-download"))
                }
                event is MessageContextInteractionEvent -> jobFromMenu(event)
                else -> jobFromSlash(event)
            }
        } catch (e: RefusalException) {
            return refuseNow(app, event, command, locale, e.refusal)
        }
        // Public "thinking..." while the GIF is made.
        try {
            event.deferReply().submit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to defer: {}", e.toString())
            return
        }
        val started = System.nanoTime()
        val gif = try {
            workers.run({ download(job.url) }) { bytes, deadline -> makeGif(bytes, job.caption, deadline) }
        } catch (e: RefusalException) {
            return refuseAfterDefer(app, event, command, locale, e.refusal)
        } catch (e: ImagingException) {
            return refuseAfterDefer(app, event, command, locale, e.toRefusal())
        }
        log.info(
            "gif made user={} guild={} frames={} bytes={} width={} height={} ms={}",
            event.user.idLong, event.guild?.idLong, gif.frames, gif.bytes.size, gif.width, gif.height,
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
        )
        try {
            val edit = event.hook.editOriginalAttachments(FileUpload.fromData(gif.bytes, "polarbot.gif"))
                .setAllowedMentions(emptyList())
            if (job.owner != null) {
                edit.setContent(app.tr.t(locale, "steal-done", mapOf("user" to "<@${job.owner}>")))
            }
            edit.submit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to send the gif: {}", e.toString())
            refuseAfterDefer(app, event, command, locale, Refusal("gif-err-encode"))
        }
    }
}

private fun jobFromSlash(event: GenericCommandInteractionEvent): Job {
    val image = event.getOption("image")?.asAttachment ?: throw RefusalException(Refusal("err-internal"))
    imageOk(AttachmentInfo(image.fileName, image.contentType, image.size.toLong(), image.url))?.let { throw RefusalException(it) }
    return Job(image.url, cleanCaptionOption(event.getOption("caption")?.asString), null)
}

private fun jobFromMenu(event: MessageContextInteractionEvent): Job {
    val url = imageInMessage(event.target.images()).getOrElse { throw it }
    return Job(url, null, null)
}

/**
 * `/steal`: the newest image in the channel's last [STEAL_SCAN] messages that someone other than the caller (and not
 * PolarBot) posted, from `from:` when given.
 */
private suspend fun jobFromChannel(app: App, event: GenericCommandInteractionEvent): Job {
    // PolarBot reads history on the caller's behalf: only for someone who may read it too.
    val perms = try {
        event.member?.getPermissions(event.guildChannel)
    } catch (e: Exception) {
        null
    }
    if (!mayReadHistory(perms)) throw RefusalException(Refusal("steal-err-no-history"))
    val channel = event.channel as? MessageChannel ?: throw RefusalException(Refusal("steal-err-no-access"))
    val caller = event.user.idLong
    val from = event.getOption("from")?.asUser?.idLong
    val messages = try {
        channel.history.retrievePast(STEAL_SCAN).submit().await()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.info("steal: cannot read the channel {}: {}", channel.idLong, e.toString())
        throw RefusalException(Refusal("steal-err-no-access"))
    }
    val botId = app.jda.selfUser.idLong
    for (m in messages) {
        val author = m.author.idLong
        if (author == caller || author == botId) continue
        if (from != null && from != author) continue
        val url = imageInMessage(m.images()).getOrNull() ?: continue
        return Job(url, cleanCaptionOption(event.getOption("caption")?.asString), author)
    }
    throw RefusalException(Refusal(if (from != null) "steal-err-none-from" else "steal-err-none"))
}

private fun text(app: App, locale: Locale, r: Refusal): String = app.tr.t(locale, r.key, r.args)

private fun logRefusal(event: GenericCommandInteractionEvent, command: String, r: Refusal) {
    log.info("gif refused command={} reason={} user={} guild={}", command, r.key, event.user.idLong, event.guild?.idLong)
}

/** Before acknowledging: an answer only the user sees. */
private suspend fun refuseNow(app: App, event: GenericCommandInteractionEvent, command: String, locale: Locale, r: Refusal) {
    logRefusal(event, command, r)
    replyEphemeral(event, text(app, locale, r))
}

/** After the public "thinking...": turn that message into the error, so it never just vanishes. */
private suspend fun refuseAfterDefer(app: App, event: GenericCommandInteractionEvent, command: String, locale: Locale, r: Refusal) {
    logRefusal(event, command, r)
    try {
        event.hook.editOriginal("⚠️ ${text(app, locale, r)}").setAllowedMentions(emptyList()).submit().await()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("failed to reply: {}", e.toString())
    }
}
