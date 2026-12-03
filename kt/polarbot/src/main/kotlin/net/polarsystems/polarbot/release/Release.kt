package net.polarsystems.polarbot.release

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.BuildInfo
import net.polarsystems.polarbot.commands.SOURCE_URL
import net.polarsystems.polarbot.db.DEFAULT_LOG_LEVEL
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.MetaRepo
import net.polarsystems.polarbot.db.NoticeSettings
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars
import org.slf4j.LoggerFactory

/*
 * The one-time "PolarBot updated to vX.Y.Z" notice (port of Rust `release.rs`). After the first Ready of a process
 * whose version is newer than the last announced one, every guild gets one embed with that version's CHANGELOG.md
 * section in its staff announcements channel ([resolveNoticeChannel]): the channel set with
 * `/config announcements-channel`, else a text channel named like "staff-announcements" the bot can post in, else the
 * log channel (only with a log level above 0), else nothing. `/config view` uses the same resolution.
 *
 * The version is claimed in `bot_meta` before posting (compare-and-swap, same key as the Rust bot), so a restart, a
 * crash halfway, a second process or the Rust bot never posts the same version twice. A rollback announces nothing.
 * Pre-release versions (for example `0.5.0-dev`) are never announced (ruling R2-4), so the later real release still is.
 */

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.release")

/** `bot_meta` key holding the highest announced version (shared with the Rust bot). */
const val ANNOUNCED_KEY = "announced_version"

/** Pause between two guilds' posts: far below Discord's global rate limit. */
const val POST_DELAY_MS = 1500L
const val EMBED_TITLE_MAX = 256
const val EMBED_DESCRIPTION_MAX = 4096
const val EMBED_FOOTER_MAX = 2048
const val NOTICE_COLOUR = 0x5865F2

/** Wait after the first Ready before choosing channels, so the guilds' channel lists have arrived. */
const val GUILD_WAIT_MS = 30_000L

/** The changelog of the source this binary was built from (bundled from the repo root). */
val CHANGELOG: String by lazy {
    NoticeTarget::class.java.getResourceAsStream("/CHANGELOG.md")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
}

/** Normalized channel names that mark a staff announcements channel. */
val ANNOUNCEMENT_NAMES: Set<String> = setOf(
    "staffannouncements", "staffannouncement", "staffnews", "modannouncements", "staffupdates", "botupdates",
)

/** Lowercase letters and digits only: emoji, punctuation, separators and spaces dropped (Rust `char::is_alphanumeric`). */
fun normalizeChannelName(name: String): String {
    val out = StringBuilder()
    name.codePoints().forEach { cp ->
        val type = Character.getType(cp)
        val alnum = Character.isAlphabetic(cp) || type == Character.DECIMAL_DIGIT_NUMBER.toInt() ||
            type == Character.LETTER_NUMBER.toInt() || type == Character.OTHER_NUMBER.toInt()
        if (alnum) out.append(String(Character.toChars(cp)).lowercase(java.util.Locale.ROOT))
    }
    return out.toString()
}

fun isAnnouncementName(name: String): Boolean = normalizeChannelName(name) in ANNOUNCEMENT_NAMES

/** A guild text channel considered for auto-detection. */
data class ChannelCandidate(
    val id: Long,
    val name: String,
    val position: Long,
    /** The bot can view the channel, send messages and embed links in it. */
    val sendable: Boolean,
)

/** Why a channel receives the notice. */
enum class NoticeKind(val key: String) {
    CONFIGURED("config-view-announcements-configured"),
    DETECTED("config-view-announcements-detected"),
    LOG_CHANNEL("config-view-announcements-log"),
}

data class NoticeTarget(val kind: NoticeKind, val channel: Long)

/**
 * The configured channel, else the first sendable channel (by position, then id) whose name matches
 * [ANNOUNCEMENT_NAMES], else the log channel when the log level is above 0 (level 0 means "post nothing" there), else
 * `null` (Rust `resolve_notice_channel`).
 */
fun resolveNoticeChannel(
    configured: Long?,
    candidates: List<ChannelCandidate>,
    logChannel: Long?,
    logLevel: Int,
): NoticeTarget? {
    if (configured != null) return NoticeTarget(NoticeKind.CONFIGURED, configured)
    val detected = candidates.filter { it.sendable && isAnnouncementName(it.name) }
        .minWithOrNull(compareBy<ChannelCandidate> { it.position }.thenBy { it.id })
    if (detected != null) return NoticeTarget(NoticeKind.DETECTED, detected.id)
    return if (logChannel != null && logLevel > 0) NoticeTarget(NoticeKind.LOG_CHANNEL, logChannel) else null
}

private val NEED = listOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)

/** The guild's text and announcement channels with whether the bot can post an embed in each (Rust `cached_candidates`). */
fun candidatesOf(guild: Guild): List<ChannelCandidate> {
    val me = guild.selfMember
    val channels: List<StandardGuildMessageChannel> = guild.textChannels + guild.newsChannels
    return channels.map { ch ->
        ChannelCandidate(ch.idLong, ch.name, ch.positionRaw.toLong(), me.hasPermission(ch, NEED))
    }
}

/**
 * One notice per guild: the stored settings plus every cached guild without a row, each resolved with
 * [resolveNoticeChannel]. Ordered by guild id; a guild appears once.
 */
fun noticeTargets(
    stored: List<NoticeSettings>,
    cachedGuilds: List<Long>,
    candidates: (Long) -> List<ChannelCandidate>,
): List<Pair<Long, NoticeTarget>> {
    val guilds = java.util.TreeMap<Long, NoticeSettings?>()
    for (g in cachedGuilds) guilds.putIfAbsent(g, null)
    for (s in stored) guilds[s.guildId] = s
    return guilds.mapNotNull { (guild, s) ->
        val target = resolveNoticeChannel(
            s?.announcementsChannelId, candidates(guild), s?.logChannelId, s?.logLevel ?: DEFAULT_LOG_LEVEL,
        ) ?: return@mapNotNull null
        guild to target
    }
}

/** Link to the full changelog. */
fun changelogUrl(): String = "$SOURCE_URL/blob/main/CHANGELOG.md"

/**
 * The body of the `## [version]` section (without its heading), trimmed; `null` when missing or empty. The section
 * ends at the next `## ` heading or at a Markdown link reference definition (`[x]: url`).
 */
fun changelogSection(changelog: String, version: String): String? {
    val heading = "## [$version]"
    var start = -1
    var offset = 0
    while (offset < changelog.length) {
        val nl = changelog.indexOf('\n', offset)
        val end = if (nl < 0) changelog.length else nl + 1
        val lineStart = offset
        val line = changelog.substring(lineStart, end)
        offset = end
        if (start < 0) {
            if (line.startsWith(heading)) start = offset
        } else {
            val isLinkRef = line.startsWith("[") && line.contains("]: ")
            if (line.startsWith("## ") || isLinkRef) return nonEmpty(changelog.substring(start, lineStart))
        }
    }
    return if (start < 0) null else nonEmpty(changelog.substring(start))
}

private fun nonEmpty(s: String): String? = rustTrim(s).ifEmpty { null }

/** Rust `str::lines`: split at `\n`, drop one trailing `\r` per line, no empty last line after a final `\n`. */
private fun rustLines(s: String): List<String> {
    if (s.isEmpty()) return emptyList()
    val parts = s.split('\n')
    val lines = if (s.endsWith('\n')) parts.dropLast(1) else parts
    return lines.map { it.removeSuffix("\r") }
}

private fun cpCount(s: String) = s.codePointCount(0, s.length)

/**
 * [text] if it fits in [max] chars; otherwise the whole lines that fit, then `…` and [more] on their own lines (the
 * first line is cut when not even it fits). Never exceeds [max] chars (code points, like Rust).
 */
fun fitLines(text: String, max: Int, more: String): String {
    if (cpCount(text) <= max) return text
    val tail = "\n…\n$more"
    val budget = maxOf(max - cpCount(tail), 0)
    val out = StringBuilder()
    var used = 0
    for (line in rustLines(text)) {
        val sep = if (out.isNotEmpty()) 1 else 0
        val n = cpCount(line)
        if (used + sep + n > budget) break
        if (sep == 1) out.append('\n')
        out.append(line)
        used += sep + n
    }
    var result = out.toString()
    if (result.isEmpty()) result = truncateChars(text, budget)
    result += tail
    return truncateChars(result, max)
}

/** `(major, minor, patch)` of `X.Y.Z` (a `-pre` or `+build` suffix is ignored). */
fun parseVersion(v: String): Triple<Long, Long, Long>? {
    val core = rustTrim(v).split('-', '+').first()
    val parts = core.split('.')
    if (parts.size != 3) return null
    fun num(p: String): Long? = if (p.isNotEmpty() && p.all { it in '0'..'9' }) p.toLongOrNull() else null
    return Triple(num(parts[0]) ?: return null, num(parts[1]) ?: return null, num(parts[2]) ?: return null)
}

private fun Triple<Long, Long, Long>.isNewerThan(o: Triple<Long, Long, Long>): Boolean =
    compareValuesBy(this, o, { it.first }, { it.second }, { it.third }) > 0

/**
 * Whether [running] should be announced given the [stored] version: never announced, an unreadable stored value, or a
 * strictly newer running version. A pre-release (`-` suffix) is never announced (ruling R2-4).
 */
fun shouldAnnounce(stored: String?, running: String): Boolean {
    if ('-' in running) return false
    val r = parseVersion(running) ?: return false
    val s = stored?.let { parseVersion(it) } ?: return true
    return r.isNewerThan(s)
}

/** Claims the announcement of [running]: `true` exactly once per version (across restarts and racing processes). */
fun claimAnnouncement(meta: MetaRepo, running: String): Boolean {
    val stored = meta.get(ANNOUNCED_KEY)
    if (!shouldAnnounce(stored, running)) return false
    return meta.swap(ANNOUNCED_KEY, stored, running)
}

/** The notice embed for [version]. The caller posts it with mentions disabled. */
fun noticeEmbed(tr: Translator, loc: Locale, version: String, changelog: String): MessageEmbed {
    val title = tr.t(loc, "update-notice-title", mapOf("version" to version))
    val url = changelogUrl()
    val more = tr.t(loc, "update-notice-full", mapOf("url" to url))
    val section = changelogSection(changelog, version)
    val description = if (section != null) {
        fitLines(section, EMBED_DESCRIPTION_MAX, more)
    } else {
        tr.t(loc, "update-notice-no-notes") + "\n" + more
    }
    val footer = tr.t(loc, "update-notice-footer", mapOf("rev" to BuildInfo.GIT_REV, "date" to BuildInfo.BUILD_DATE))
    return EmbedBuilder()
        .setTitle(fitUtf16(truncateChars(title, EMBED_TITLE_MAX), EMBED_TITLE_MAX), url)
        .setColor(NOTICE_COLOUR)
        .setDescription(fitUtf16(truncateChars(description, EMBED_DESCRIPTION_MAX), EMBED_DESCRIPTION_MAX))
        .setFooter(fitUtf16(truncateChars(footer, EMBED_FOOTER_MAX), EMBED_FOOTER_MAX))
        .build()
}

/**
 * Posts the update notice once per version (see the file comment). Sequential with [postDelayMs] between guilds; a
 * failure in one guild is logged and the rest continue. The parameters are seams for tests.
 */
suspend fun announceUpdate(
    meta: MetaRepo,
    guilds: GuildsRepo,
    tr: Translator,
    version: String,
    changelog: String,
    guildWaitMs: Long,
    postDelayMs: Long,
    cachedGuilds: () -> List<Long>,
    candidates: (Long) -> List<ChannelCandidate>,
    post: suspend (guild: Long, channel: Long, embed: MessageEmbed) -> Unit,
) {
    try {
        if (!claimAnnouncement(meta, version)) {
            log.debug("update notice already posted or not due version={}", version)
            return
        }
    } catch (e: Exception) {
        log.error("cannot check the announced version; no update notice error={}", e.toString())
        return
    }
    // Let the guilds' channel lists arrive before auto-detecting channels.
    delay(guildWaitMs)
    val stored = try {
        guilds.noticeSettings()
    } catch (e: Exception) {
        log.error("cannot list guild settings; no update notice error={}", e.toString())
        return
    }
    val targets = noticeTargets(stored, cachedGuilds(), candidates)
    val embed = noticeEmbed(tr, Locale.EN, version, changelog)
    var posted = 0
    var failed = 0
    for ((i, t) in targets.withIndex()) {
        val (guild, target) = t
        if (i > 0) delay(postDelayMs)
        try {
            post(guild, target.channel, embed)
            posted++
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed++
            log.warn("failed to post the update notice guild={} channel={} error={}", guild, target.channel, e.toString())
        }
    }
    log.info("update notice posted version={} posted={} failed={}", version, posted, failed)
}

/** Production wiring: the running build's version and changelog, JDA's guild cache, mentions disabled. */
suspend fun announceUpdate(app: App) {
    announceUpdate(
        app.meta, app.guilds, app.tr, BuildInfo.VERSION, CHANGELOG, GUILD_WAIT_MS, POST_DELAY_MS,
        cachedGuilds = { app.jda.guilds.map { it.idLong } },
        candidates = { g -> app.jda.getGuildById(g)?.let(::candidatesOf) ?: emptyList() },
        post = { g, c, embed ->
            val channel = app.jda.getGuildById(g)?.getChannelById(GuildMessageChannel::class.java, c)
                ?: throw IllegalStateException("channel not found in the cache")
            channel.sendMessageEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
        },
    )
}
