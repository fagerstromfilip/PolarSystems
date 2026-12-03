package net.polarsystems.web.support

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.IThrowableProxy
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import kotlin.test.assertFalse

/** Fixed fake secrets; any test that can reach a log line can check none of them shows up. Later tasks add values. */
object SecretCanary {
    const val PASSWORD = "canary-password-Zx9!qW"
    const val TOTP_SECRET = "CANARYTOTPSECRETJBSWY3DP"
    const val EMAIL_CODE = "canary-code-482913"
    const val SESSION_TOKEN = "canary-session-token-7f3a9c"
    const val API_KEY = "canary-api-key-pk_live_51Hx"

    val values: List<String> = listOf(PASSWORD, TOTP_SECRET, EMAIL_CODE, SESSION_TOKEN, API_KEY)

    fun assertNotLogged(captured: String) {
        for (v in values) assertFalse(captured.contains(v), "a canary secret leaked into the log")
    }

    /** Captures everything logged (root logger) while [block] runs, as one string. */
    fun capture(block: () -> Unit): String {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        root.addAppender(appender)
        try {
            block()
        } finally {
            root.detachAppender(appender)
        }
        return appender.list.joinToString("\n") { it.formattedMessage + (it.throwableProxy?.let { t -> " " + describe(t) } ?: "") }
    }

    /** Class name, message and stack-trace lines of a throwable and its whole cause chain. */
    private fun describe(t: IThrowableProxy): String = buildString {
        var cur: IThrowableProxy? = t
        while (cur != null) {
            append(cur.className).append(' ').append(cur.message).append(' ')
            cur.stackTraceElementProxyArray?.forEach { append(it.steAsString).append(' ') }
            cur = cur.cause
        }
    }
}
