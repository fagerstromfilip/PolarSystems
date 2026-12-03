package net.polarsystems.web

import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.routing.RoutingPipelineCall
import org.slf4j.LoggerFactory
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The only fields that may appear in a log line. */
enum class LogField { ACCOUNT_REF, ACTION, RESULT, SITE, ROUTE, STATUS, INCIDENT, IP_DISPLAY, COUNT, SEQ, HASH }

/** Writes `event=<name> field=value ...` lines. polarweb code logs only through this; logback.xml silences library loggers and never prints throwables. */
object WebLog {
    private val log = LoggerFactory.getLogger("polarweb")

    fun event(name: String, vararg fields: Pair<LogField, Any?>) {
        log.info(line(name, fields))
    }

    fun error(name: String, vararg fields: Pair<LogField, Any?>) {
        log.error(line(name, fields))
    }

    /** First 8 hex characters of HMAC-SHA-256(key, "logref:" || accountId); never the email. */
    fun accountRef(key: ByteArray, accountId: ByteArray): String =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal("logref:".toByteArray() + accountId)
        }.take(4).joinToString("") { "%02x".format(it) }

    private fun line(name: String, fields: Array<out Pair<LogField, Any?>>) =
        buildString {
            append("event=").append(clean(name))
            for ((k, v) in fields) if (v != null) append(' ').append(k.name.lowercase()).append('=').append(clean(v.toString()))
        }

    /** One token: anything outside printable ASCII becomes `_`, so a value cannot add fields or lines. */
    private fun clean(s: String) = s.take(200).map { if (it in '!'..'~') it else '_' }.joinToString("")
}

/** One line per request: route template, status and duration. Never the path, query, headers or body. */
val RequestLog = createApplicationPlugin("RequestLog") {
    val started = io.ktor.util.AttributeKey<Long>("requestLogStart")
    onCall { it.attributes.put(started, System.nanoTime()) }
    fun done(call: io.ktor.server.application.ApplicationCall, status: Any?) {
        val ms = (System.nanoTime() - (call.attributes.getOrNull(started) ?: System.nanoTime())) / 1_000_000
        val route = (call as? RoutingPipelineCall)?.route?.toString()?.replace(Regex("/\\(method:[A-Z]+\\)$"), "") ?: "-"
        WebLog.event("request", LogField.ROUTE to route, LogField.STATUS to status, LogField.COUNT to ms)
    }
    on(ResponseSent) { call -> done(call, call.response.status()?.value) }
}
