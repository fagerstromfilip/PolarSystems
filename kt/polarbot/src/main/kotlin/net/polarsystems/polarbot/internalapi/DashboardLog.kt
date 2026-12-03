package net.polarsystems.polarbot.internalapi

import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.EmbedBuilder
import net.polarsystems.botapi.Diff
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.logging.LogGateway
import net.polarsystems.polarbot.moderation.fitUtf16
import org.slf4j.LoggerFactory
import java.time.Instant

private const val VALUE_MAX = 200
private const val DASHBOARD_COLOUR = 0x5865F2

/** Posts one log-channel message per dashboard change, when the server has a log channel. A failed post is only logged. */
class DashboardLog(
    private val logChannel: (guild: Long) -> Long?,
    private val gateway: LogGateway,
    private val tr: Translator,
) {
    private val log = LoggerFactory.getLogger(DashboardLog::class.java)

    /** True when at least one message reached the log channel. */
    suspend fun post(guild: Long, actor: Long, diffs: List<Diff>): Boolean {
        for (d in diffs) {
            log.info("dashboard change guild={} actor={} setting={}", guild, actor, d.key)
        }
        val channel = try {
            logChannel(guild)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("log channel unavailable for dashboard change guild={} error={}", guild, e.toString())
            null
        } ?: return false
        var posted = false
        for (d in diffs) {
            val embed = EmbedBuilder()
                .setTitle(tr.t(Locale.EN, "log-title-dashboard"))
                .setColor(DASHBOARD_COLOUR)
                .addField(tr.t(Locale.EN, "log-field-actor"), "<@$actor> (`$actor`)", true)
                .addField(tr.t(Locale.EN, "log-field-setting"), "`${cut(d.key)}`", true)
                .addField(tr.t(Locale.EN, "log-field-before"), "`${cut(d.old)}`", false)
                .addField(tr.t(Locale.EN, "log-field-after"), "`${cut(d.new)}`", false)
                .setTimestamp(Instant.now())
                .build()
            try {
                gateway.post(channel, null, listOf(embed))
                posted = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("could not post dashboard change guild={} error={}", guild, e.toString())
            }
        }
        return posted
    }

    /** One line without backticks (they would break out of a code span), at most [VALUE_MAX] units. */
    private fun cut(s: String) = fitUtf16(s.replace(Regex("\\s+"), " ").replace('`', '\''), VALUE_MAX)
}
