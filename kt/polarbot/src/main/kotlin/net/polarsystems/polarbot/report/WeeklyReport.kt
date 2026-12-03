package net.polarsystems.polarbot.report

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.ModActionSummary
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.RaidRepo
import net.polarsystems.polarbot.db.ScanCounts
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.logging.fitEmbed
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.ZoneOffset

// The weekly report (decision D7): every Monday 09:00 UTC each guild with the report on, a log channel and log level 1 or
// higher gets one embed about the week that ended at that Monday's 00:00 UTC. Aggregates only: counts, and moderator
// mentions in the per-moderator counts (mentions never ping). Nothing the report reads is message content.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.report.WeeklyReport")

private const val DAY_SECS = 86_400L
private const val WEEK_SECS = 7 * DAY_SECS

/** The Monday hour (UTC) the report is due. */
const val REPORT_HOUR_UTC = 9

/** 1970-01-01 was a Thursday, so Mondays are the days with `day % 7 == 4`. */
private const val FIRST_MONDAY_OFFSET_SECS = 4 * DAY_SECS

/** Most moderators listed; the rest are summed up. */
const val REPORT_MODERATORS_SHOWN = 5

/** How long the scheduler sleeps at most (clock changes and restarts are caught within this). */
const val REPORT_POLL_MS = 60L * 60 * 1000

/** Longest one guild's post may take; the week is already claimed, so a timeout loses that report, not the later guilds'. */
const val REPORT_POST_TIMEOUT_MS = 30_000L

/** Let the guild cache fill after the gateway is ready before the startup catch-up. */
const val REPORT_STARTUP_DELAY_MS = 30_000L

/** Unix seconds at Monday 00:00 UTC of the week containing [unix] (the epoch is a Thursday). */
fun weekStart(unix: Long): Long = unix - Math.floorMod(unix - FIRST_MONDAY_OFFSET_SECS, WEEK_SECS)

/**
 * The week (its Monday 00:00 UTC) whose report may be sent at [now], or `null`: that is the previous week, from this
 * Monday's 09:00 UTC until the end of this calendar week. A bot that was down at 09:00 therefore catches up later that
 * week, and never sends a report for an older week.
 */
fun reportableWeek(now: Long): Long? {
    val thisMonday = weekStart(now)
    return if (now >= thisMonday + REPORT_HOUR_UTC * 3600L) thisMonday - WEEK_SECS else null
}

/** Milliseconds until the scheduler should look again at [now]: the next Monday 09:00 UTC, but never more than [REPORT_POLL_MS] and at least a minute. */
fun nextCheckDelayMs(now: Long): Long {
    val thisDue = weekStart(now) + REPORT_HOUR_UTC * 3600L
    val next = if (thisDue > now) thisDue else thisDue + WEEK_SECS
    return ((next - now) * 1000).coerceIn(60_000L, REPORT_POLL_MS)
}

/** One week's numbers. */
data class WeekAggregates(
    val scan: ScanCounts,
    val actions: ModActionSummary,
    val notes: Long,
    val raids: Long,
) {
    val quiet: Boolean get() = scan.flagged == 0L && scan.acted == 0L && actions.total == 0L && notes == 0L && raids == 0L
}

/** Where a finished report goes. Throws when Discord refuses. */
fun interface ReportSink {
    suspend fun post(channelId: Long, embed: MessageEmbed)
}

/** Posts through JDA; mentions never ping. */
class JdaReportSink(private val jda: JDA) : ReportSink {
    override suspend fun post(channelId: Long, embed: MessageEmbed) {
        val channel = jda.getChannelById(MessageChannel::class.java, channelId)
            ?: throw IllegalStateException("log channel $channelId is not visible to the bot")
        channel.sendMessageEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
    }
}

private const val REPORT_COLOUR = 0x4FA3D1

/** The date of a unix second as `YYYY-MM-DD` (UTC). */
private fun isoDate(unix: Long): String = Instant.ofEpochSecond(unix).atZone(ZoneOffset.UTC).toLocalDate().toString()

/**
 * The report embed for the week starting [week]. [previous] (the week before) adds "n more/less than the week before"
 * to the totals. A quiet week (nothing at all) gets a one-line embed. [botId] is shown as "PolarBot (scanner)".
 */
fun weeklyReportEmbed(tr: Translator, loc: Locale, week: Long, now: Long, current: WeekAggregates, previous: WeekAggregates?, botId: Long): MessageEmbed {
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(loc, key, args)
    fun delta(cur: Long, prev: Long?): String = when {
        prev == null -> ""
        cur > prev -> " (" + t("weekly-report-delta-more", mapOf("n" to (cur - prev))) + ")"
        cur < prev -> " (" + t("weekly-report-delta-less", mapOf("n" to (prev - cur))) + ")"
        else -> " (" + t("weekly-report-delta-same") + ")"
    }
    val range = t("weekly-report-range", mapOf("from" to isoDate(week), "to" to isoDate(week + WEEK_SECS - 1)))
    val b = EmbedBuilder().setTitle(t("weekly-report-title")).setColor(REPORT_COLOUR).setTimestamp(Instant.ofEpochSecond(now))
    if (current.quiet) {
        return fitEmbed(b.setDescription(range + "\n" + t("weekly-report-quiet")).build())
    }
    b.setDescription(range)
    b.addField(
        t("weekly-report-field-scanner"),
        t("weekly-report-scanner-flagged", mapOf("n" to current.scan.flagged)) + delta(current.scan.flagged, previous?.scan?.flagged) + "\n" +
            t("weekly-report-scanner-acted", mapOf("n" to current.scan.acted)),
        false,
    )
    val kindLines = current.actions.byKind.joinToString("\n") { (kind, n) -> "• " + t("weekly-report-kind-${kind.wire}") + ": $n" }
    b.addField(
        t("weekly-report-field-actions"),
        t("weekly-report-actions-total", mapOf("n" to current.actions.total)) + delta(current.actions.total, previous?.actions?.total) +
            if (kindLines.isEmpty()) "" else "\n$kindLines",
        false,
    )
    val mods = current.actions.byModerator
    if (mods.isNotEmpty()) {
        val shown = mods.take(REPORT_MODERATORS_SHOWN).joinToString("\n") { (id, n) ->
            "• " + (if (id == botId) t("weekly-report-moderator-bot") else "<@$id>") + ": $n"
        }
        val rest = mods.drop(REPORT_MODERATORS_SHOWN)
        val more = if (rest.isEmpty()) "" else "\n" + t("weekly-report-moderators-more", mapOf("moderators" to rest.size, "n" to rest.sumOf { it.second }))
        b.addField(t("weekly-report-field-moderators"), shown + more, false)
    }
    b.addField(t("weekly-report-field-notes"), current.notes.toString() + delta(current.notes, previous?.notes), true)
    b.addField(t("weekly-report-field-raids"), current.raids.toString() + delta(current.raids, previous?.raids), true)
    return fitEmbed(b.build())
}

/**
 * Posts the weekly report. [runOnce] is what a poll does; [loop] is the scheduler the bot starts in its background
 * scope. Per guild the order is: read the numbers, claim the week with [GuildsRepo.markWeeklyReportSent] (atomic, so a
 * week is claimed once even across restarts), then post. A failed post is logged and the week stays claimed: a report is
 * never sent twice, at the price of a rare missed one. A failure before the claim (database) is retried at the next poll.
 */
class WeeklyReportService(
    private val guilds: GuildsRepo,
    private val scanStats: ScanStatsRepo,
    private val modLog: ModLogRepo,
    private val notes: NotesRepo,
    private val raids: RaidRepo,
    private val sink: ReportSink,
    private val tr: Translator,
    private val botId: () -> Long,
    private val clock: () -> Long = ::nowUnix,
    private val postTimeoutMs: Long = REPORT_POST_TIMEOUT_MS,
) {
    /** The numbers for the week from [from] (a Monday 00:00 UTC) to the next Monday. */
    internal fun aggregates(guild: Long, from: Long): WeekAggregates {
        val to = from + WEEK_SECS
        return WeekAggregates(
            scanStats.countsBetween(guild, from, to),
            modLog.actionSummary(guild, from, to),
            notes.countBetween(guild, from, to),
            raids.detectionsBetween(guild, from, to),
        )
    }

    /** Sends every report that is due at [now]; returns the guilds posted to. Never throws (cancellation aside). */
    suspend fun runOnce(now: Long = clock()): List<Long> {
        val week = reportableWeek(now) ?: return emptyList()
        val candidates = try {
            withContext(Dispatchers.IO) { guilds.weeklyReportCandidates(week) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("could not list the guilds for the weekly report", e)
            return emptyList()
        }
        val posted = mutableListOf<Long>()
        for (guild in candidates) {
            try {
                if (sendOne(guild, week, now)) posted += guild
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("weekly report not sent guild={} week={} error={}", guild, week, e.toString())
            }
        }
        return posted
    }

    private suspend fun sendOne(guild: Long, week: Long, now: Long): Boolean {
        val (settings, current, previous, claimed) = withContext(Dispatchers.IO) {
            val s = guilds.settings(guild)
            if (!s.weeklyReport || s.logChannelId == null || s.effectiveLogLevel < 1) return@withContext Prepared(s, null, null, false)
            val cur = aggregates(guild, week)
            val prev = aggregates(guild, week - WEEK_SECS)
            Prepared(s, cur, prev, guilds.markWeeklyReportSent(guild, week))
        }
        if (!claimed || current == null) return false
        val channel = settings.logChannelId ?: return false
        // The week is claimed already; a stuck post must not stall the guilds after this one.
        try {
            withTimeout(postTimeoutMs) { sink.post(channel, weeklyReportEmbed(tr, settings.locale, week, now, current, previous, botId())) }
        } catch (e: TimeoutCancellationException) {
            log.warn("weekly report post timed out guild={} week={} timeoutMs={}", guild, week, postTimeoutMs)
            return false
        }
        log.info("weekly report posted guild={} week={}", guild, week)
        return true
    }

    private data class Prepared(val settings: net.polarsystems.polarbot.db.GuildSettings, val current: WeekAggregates?, val previous: WeekAggregates?, val claimed: Boolean)

    /** Runs [runOnce] after [startupDelayMs], then at every wake-up until cancelled. [sleep] is replaceable for tests. */
    suspend fun loop(startupDelayMs: Long = REPORT_STARTUP_DELAY_MS, sleep: suspend (Long) -> Unit = { delay(it) }) {
        sleep(startupDelayMs)
        while (true) {
            runOnce()
            sleep(nextCheckDelayMs(clock()))
        }
    }
}
