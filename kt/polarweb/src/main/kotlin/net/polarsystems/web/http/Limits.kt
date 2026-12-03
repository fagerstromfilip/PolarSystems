package net.polarsystems.web.http

import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.ReceiveRequestBytes
import io.ktor.server.request.contentLength
import io.ktor.server.routing.Route
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CoroutineScope

const val DEFAULT_BODY_LIMIT: Long = 16 * 1024

private val LimitKey = AttributeKey<Long>("polarweb.bodyLimit")

/** The body limit for [call]: the route's override or [DEFAULT_BODY_LIMIT]. */
internal fun ApplicationCall.effectiveBodyLimit(): Long = attributes.getOrNull(LimitKey) ?: DEFAULT_BODY_LIMIT

/**
 * Caps every request body read through `receive`. A `Content-Length` above the limit is refused at once; otherwise the
 * body is read through a counter that fails with a 413 after limit + 1 bytes, so a missing or lying `Content-Length`
 * (chunked bodies) does not matter. The limit is looked up when the body is first read, i.e. after routing, so a
 * route's [bodyLimit] override applies.
 */
val BodyLimit = createApplicationPlugin("BodyLimit") {
    on(ReceiveRequestBytes) { call, body ->
        val limit = call.effectiveBodyLimit()
        val declared = call.request.contentLength()
        if (declared != null && declared > limit) throw HttpErrorException(ErrorKind.TOO_LARGE)
        limited(call, body, limit)
    }
}

private fun limited(scope: CoroutineScope, source: ByteReadChannel, limit: Long): ByteReadChannel =
    scope.writer(autoFlush = true) {
        val buffer = ByteArray(8192)
        var total = 0L
        try {
            while (true) {
                val n = source.readAvailable(buffer, 0, buffer.size)
                if (n < 0) break
                total += n
                if (total > limit) throw HttpErrorException(ErrorKind.TOO_LARGE)
                channel.writeFully(buffer, 0, n)
            }
        } catch (e: HttpErrorException) {
            channel.cancel(e)
        }
    }.channel

private val BodyLimitOverride = createRouteScopedPlugin("BodyLimitOverride", ::BodyLimitConfig) {
    val bytes = pluginConfig.bytes
    onCall { call -> call.attributes.put(LimitKey, bytes) }
}

class BodyLimitConfig {
    var bytes: Long = DEFAULT_BODY_LIMIT
}

/**
 * Raises or lowers the body limit for this route (default 16 KiB), for bodies the handler reads itself. Urlencoded
 * forms are always read by the CSRF plugin first, are always capped at 16 KiB whatever this says, and are read via
 * `formParams`.
 */
fun Route.bodyLimit(bytes: Long) {
    require(bytes in 1..(64L * 1024 * 1024)) { "body limit out of range" }
    install(BodyLimitOverride) { this.bytes = bytes }
}
