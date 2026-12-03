package net.polarsystems.manager

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.encoder.JsonEncoder
import ch.qos.logback.classic.encoder.PatternLayoutEncoder
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.ConsoleAppender
import ch.qos.logback.core.encoder.Encoder
import net.polarsystems.manager.config.LogConfig
import org.slf4j.LoggerFactory

private val LEVELS = mapOf(
    "trace" to Level.TRACE,
    "debug" to Level.DEBUG,
    "info" to Level.INFO,
    "warn" to Level.WARN,
    "error" to Level.ERROR,
    "off" to Level.OFF,
)

/**
 * The root level of a tracing-style filter such as `polarbot=debug,info`: the last bare level
 * directive wins, `target=level` directives are ignored, and anything without a bare level is
 * `info` (what Rust falls back to for an invalid `log.level`).
 */
fun rootLogLevel(spec: String): Level =
    spec.split(',').map { it.trim().lowercase() }.lastOrNull { it in LEVELS }?.let(LEVELS::getValue) ?: Level.INFO

/** Logs to stdout (journald): readable lines, or one JSON object per line when `log.json` is set (as PolarBot does). */
fun configureLogging(log: LogConfig) {
    val context = LoggerFactory.getILoggerFactory() as LoggerContext
    context.reset()
    val encoder: Encoder<ILoggingEvent> = if (log.json) {
        JsonEncoder().also {
            it.context = context
            it.setWithMessage(false)
            it.setWithArguments(false)
            it.setWithFormattedMessage(true)
            it.start()
        }
    } else {
        PatternLayoutEncoder().also {
            it.context = context
            it.pattern = "%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %-5level %logger{20} - %msg%n"
            it.start()
        }
    }
    val appender = ConsoleAppender<ILoggingEvent>().also {
        it.context = context
        it.name = "STDOUT"
        it.encoder = encoder
        it.start()
    }
    val root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
    root.addAppender(appender)
    root.level = rootLogLevel(log.level)
}
