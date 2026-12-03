package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.polarbot.ocr.ImageTextReader
import net.polarsystems.polarbot.ocr.ImageTexts
import net.polarsystems.polarbot.ocr.OcrProblem
import net.polarsystems.polarbot.scanner.ScanAction
import net.polarsystems.polarbot.scanner.ScanMessage
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.polarbot.scanner.Snapshot
import net.polarsystems.polarbot.scanner.decideAction
import net.polarsystems.polarbot.scanner.scanText
import net.polarsystems.polarbot.scanner.snowflakeUnixSecs
import net.polarsystems.scan.Analysis
import net.polarsystems.scan.AttachmentMeta
import net.polarsystems.scan.AttachmentReport
import net.polarsystems.scan.ContentAnalysis
import net.polarsystems.scan.MessageInput
import net.polarsystems.scan.Reason
import net.polarsystems.scan.Signal
import net.polarsystems.scan.SignalKind
import net.polarsystems.scan.W_LOOKALIKE
import net.polarsystems.scan.fuse
import net.polarsystems.scan.topExplanations
import net.polarsystems.scan.webDomainHost
import org.slf4j.LoggerFactory
import java.math.BigDecimal
import java.math.RoundingMode

// `/scanner analyze` and the "Analyze with PolarBot" message command (Mod+, ephemeral); port of
// commands/scanner/analyze.rs. A dry run of the real scanner with the guild's current lists and settings: the behaviour
// tracker is not fed (Scanner.analyze), nothing is stored, no action is taken and no card is posted. Attachments are rated
// from their metadata (name, content type, size); an image is also downloaded (Discord CDN, size-capped) and read for text
// (OCR, when tesseract is installed): that text is analysed with the rest and shown, capped. Nothing is kept.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.analyze")

/** The message command's name (shown in the "Apps" menu of a message). */
const val ANALYZE_MENU_NAME = "Analyze with PolarBot"

/** One-line description of the message command for `/help` (Discord shows none). */
const val MENU_DESC_KEY = "cmd-analyze-menu-desc"

/** Most attachments rated per run (a message has at most 10). */
const val MAX_ATTACHMENTS = 10

/** Most reason lines per field. */
private const val MAX_REASON_LINES = 10

/** Most "Why" explanations (the strongest signals, one per kind). */
const val MAX_EXPLANATIONS = 3

/** From this rating (the Elevated band) the result says what to do. */
const val WHAT_TO_DO_FROM = 40

/** Discord's limit for an embed field value (Rust code points; JDA also counts UTF-16, see [field]). */
private const val ANALYZE_FIELD_MAX = 1024
private const val DESCRIPTION_MAX = 4096
private const val ANALYZE_EMBED_TOTAL_MAX = 6000
private const val COLOUR_LOW = 0x57F287
private const val COLOUR_ELEVATED = 0xFEE75C
private const val COLOUR_HIGH = 0xE67E22
private const val COLOUR_SEVERE = 0xED4245

/** An attachment's metadata, owned. [size] is Rust's `u64`; [url] (Discord's CDN) is only used to read the text of an image. */
data class AnalyzeAttachment(val filename: String, val contentType: String?, val size: Long, val url: String? = null)

/** A forwarded message of an [AnalyzeMessage]. */
data class AnalyzeSnapshot(val content: String, val attachments: List<AnalyzeAttachment> = emptyList())

/** The parts of a Discord message the analysis reads (from an HTTP message or the interaction's resolved one). */
data class AnalyzeMessage(
    val id: Long,
    val channelId: Long,
    val authorId: Long,
    val content: String,
    val attachments: List<AnalyzeAttachment> = emptyList(),
    val snapshots: List<AnalyzeSnapshot> = emptyList(),
    val mentions: Long = 0,
    val roleMentions: Long = 0,
    /** Unix seconds; `null` without member data (an HTTP message has none). */
    val joinedAt: Long? = null,
)

/**
 * Who the text is scored as: the real author for a message, a neutral member (old account, joined long ago, no history) for
 * pasted text.
 */
data class AuthorContext(val authorId: Long, val accountCreatedAt: Long, val joinedAt: Long?, val priorPunishments: Int) {
    companion object {
        val NEUTRAL = AuthorContext(0, 0, null, 0)
    }
}

/** Where the analysed content came from (shown at the top of the result). */
sealed interface Source {
    data object Text : Source
    data class Message(val guild: Long, val channel: Long, val message: Long) : Source
    data class Attachments(val count: Int) : Source
}

/** Everything one analysis looks at. */
data class AnalyzeRequest(
    val sources: List<Source>,
    val text: String,
    val attachments: List<AnalyzeAttachment>,
    val author: AuthorContext,
    val channelId: Long,
    val messageId: Long,
    val mentionCount: Long,
    val roleMentionCount: Long,
)

/** `(user mentions, role mentions)` written as `<@id>` / `<@!id>` / `<@&id>` in [text]. */
fun countMentions(text: String): Pair<Long, Long> {
    var users = 0L
    var roles = 0L
    var from = 0
    while (true) {
        val i = text.indexOf("<@", from)
        if (i < 0) break
        from = i + 1
        var p = i + 2
        var isRole = false
        if (p < text.length && text[p] == '&') {
            isRole = true
            p++
        } else if (p < text.length && text[p] == '!') {
            p++
        }
        val start = p
        while (p < text.length && text[p] in '0'..'9') p++
        if (p > start && p < text.length && text[p] == '>') {
            if (isRole) roles++ else users++
        }
    }
    return users to roles
}

/** The text, attachments and mentions of a message, including forwarded snapshots. */
data class MessageParts(val text: String, val attachments: List<AnalyzeAttachment>, val users: Long, val roles: Long)

fun messageParts(m: AnalyzeMessage): MessageParts {
    val scan = ScanMessage(
        id = m.id, channelId = m.channelId, guildId = null, authorId = m.authorId, content = m.content,
        snapshots = m.snapshots.map { Snapshot(it.content) },
    )
    val text = scanText(scan)
    // The same attachments as `attachmentNames`, with their metadata.
    val attachments = m.attachments + m.snapshots.flatMap { it.attachments }
    val (users, roles) = if (rustTrim(m.content).isEmpty()) countMentions(text) else m.mentions to m.roleMentions
    return MessageParts(text, attachments, users, roles)
}

/** What the live scanner would do with a message of this score under the settings. */
sealed interface WouldDo {
    /** The scanner is off in this guild. */
    data object Disabled : WouldDo

    /** Below the log threshold. */
    data object Nothing : WouldDo
    data class Act(val action: ScanAction) : WouldDo

    /** Log-only mode: only logged; with actions on it would do [otherwise]. */
    data class LogOnly(val otherwise: ScanAction) : WouldDo
}

/** [decideAction] for a dry run (never a hacked-account burst), with log-only mode shown as what it holds back. */
fun wouldDo(score: Int, settings: ScanSettings): WouldDo {
    if (!settings.enabled) return WouldDo.Disabled
    val action = decideAction(score, false, settings) ?: return WouldDo.Nothing
    if (settings.actionsEnabled) return WouldDo.Act(action)
    val otherwise = decideAction(score, false, settings.copy(actionsEnabled = true)) ?: ScanAction.LOG
    return WouldDo.LogOnly(otherwise)
}

/** Rating band: Low below 40, Elevated 40-59, High 60-89 (the default log threshold), Severe from 90 (the default delete threshold). */
fun ratingBand(rating: Int): Pair<String, Int> = when {
    rating <= 39 -> "scanner-analyze-band-low" to COLOUR_LOW
    rating <= 59 -> "scanner-analyze-band-elevated" to COLOUR_ELEVATED
    rating <= 89 -> "scanner-analyze-band-high" to COLOUR_HIGH
    else -> "scanner-analyze-band-severe" to COLOUR_SEVERE
}

private fun actionKey(action: ScanAction): String = when (action) {
    ScanAction.LOG -> "scanner-analyze-would-log"
    ScanAction.DELETE -> "scanner-analyze-would-del"
    ScanAction.TIMEOUT -> "scanner-analyze-would-to"
    ScanAction.KICK -> "scanner-analyze-would-kick"
    ScanAction.BAN -> "scanner-analyze-would-ban"
    ScanAction.HACKED -> "scanner-analyze-would-hack"
}

fun wouldText(tr: Translator, loc: Locale, would: WouldDo, settings: ScanSettings): String = when (would) {
    WouldDo.Disabled -> tr.t(loc, "scanner-analyze-would-disabled")
    WouldDo.Nothing -> tr.t(loc, "scanner-analyze-would-nothing", mapOf("threshold" to settings.logThreshold.toLong()))
    is WouldDo.Act -> tr.t(loc, actionKey(would.action))
    is WouldDo.LogOnly ->
        tr.t(loc, "scanner-analyze-would-log-only", mapOf("otherwise" to tr.t(loc, actionKey(would.otherwise))))
}

/** Rust `{:.N}` on an exactly represented value: round half to even on the exact decimal expansion (Java's `%f` rounds half up). */
internal fun fixed(value: Double, decimals: Int): String =
    BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()

/** Rust `{:+.1}` of an f32 weight. */
internal fun signedWeight(weight: Float): String {
    val body = fixed(weight.toDouble(), 1)
    val negative = weight.toRawBits() < 0 // also -0.0, like Rust
    return if (negative) (if (body.startsWith("-")) body else "-$body") else "+$body"
}

private fun translate(tr: Translator, loc: Locale, reason: Reason): String = tr.t(loc, reason.key, reason.args.toMap())

/** `+4.0 reason` lines, strongest first, at most [MAX_REASON_LINES]. */
private fun weightedLines(tr: Translator, loc: Locale, signals: List<Signal>): List<String> {
    // Stable, descending by total order (Rust `sort_by(|a, b| b.weight.total_cmp(&a.weight))`).
    val sorted = signals.sortedWith { a, b -> java.lang.Float.compare(b.weight, a.weight) }
    val lines = sorted.take(MAX_REASON_LINES).map { "`${signedWeight(it.weight)}` ${translate(tr, loc, it.detail)}" }.toMutableList()
    if (sorted.size > MAX_REASON_LINES) {
        lines += tr.t(loc, "scanner-analyze-more", mapOf("count" to (sorted.size - MAX_REASON_LINES).toLong()))
    }
    return lines
}

/**
 * The "Why" lines: what the strongest signals (text and attachments) mean for a person, and for a scam phrase without any
 * link, what the same text would score with a suspicious one.
 */
fun whyLines(tr: Translator, loc: Locale, analysis: Analysis): List<String> {
    val signals = analysis.verdict.signals + analysis.attachments.flatMap { it.allSignals() }
    val lines = topExplanations(signals, MAX_EXPLANATIONS).map { "• ${translate(tr, loc, it)}" }.toMutableList()
    fun has(k: SignalKind) = signals.any { it.kind == k }
    if ((has(SignalKind.ScamPhrase) || has(SignalKind.CustomPhrase)) && !has(SignalKind.CriticalPhrase) && analysis.verdict.domains.isEmpty()) {
        val withLink = analysis.verdict.signals + Signal(SignalKind.LookalikeDomain, W_LOOKALIKE, Reason("scan-reason-lookalike", emptyList()))
        lines += tr.t(loc, "scan-explain-phrase-no-link", mapOf("score" to fuse(withLink).toLong()))
    }
    if (lines.isEmpty()) lines += tr.t(loc, "scan-explain-nothing")
    return lines
}

/** Human file size: `512 B`, `1.5 KB`, `2.0 MB`. */
fun formatSize(bytes: Long): String {
    val kb = 1024.0
    // Rust `bytes as f64` of a u64; a clamped (negative) size cannot occur.
    val b = bytes.toDouble()
    return when {
        b < kb -> "$bytes B"
        b < kb * kb -> "${fixed(b / kb, 1)} KB"
        else -> "${fixed(b / (kb * kb), 1)} MB"
    }
}

private fun attachmentBlock(tr: Translator, loc: Locale, report: AttachmentReport): String {
    val cls = tr.t(loc, "scanner-analyze-class-${report.attachmentClass.id}")
    val name = truncateChars(report.filename.replace('`', '\''), 80)
    val lines = mutableListOf("`$name` · $cls · ${formatSize(report.size)}")
    val reasons = weightedLines(tr, loc, report.allSignals())
    if (reasons.isEmpty()) lines += tr.t(loc, "scanner-analyze-attachment-clean") else lines += reasons.map { "› $it" }
    if (report.content == ContentAnalysis.Pending) lines += tr.t(loc, "scanner-analyze-image-later")
    return lines.joinToString("\n")
}

/** Most characters of image text shown in the result (the whole text is still analysed). */
internal const val IMAGE_TEXT_SHOWN = 600

/** The image text as a code block (no backticks inside, so it cannot end the block), cut to [IMAGE_TEXT_SHOWN] characters. */
internal fun imageTextBlock(text: String): String {
    val flat = text.replace('`', '\'').lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    return "```\n${truncateChars(flat, IMAGE_TEXT_SHOWN)}\n```"
}

private fun sourceLine(tr: Translator, loc: Locale, source: Source): String = when (source) {
    Source.Text -> tr.t(loc, "scanner-analyze-source-text")
    is Source.Message ->
        tr.t(loc, "scanner-analyze-source-message", mapOf("link" to "https://discord.com/channels/${source.guild}/${source.channel}/${source.message}"))
    is Source.Attachments -> tr.t(loc, "scanner-analyze-source-attachments", mapOf("count" to source.count.toLong()))
}

/** A field value within Rust's code-point limit and JDA's UTF-16 one. */
private fun value(v: String): String = fitUtf16(truncateChars(v, ANALYZE_FIELD_MAX), MessageEmbed.VALUE_MAX_LENGTH)

/**
 * The result embed (all limits kept: fields <= 1024, at most 25 fields, total < 6000). Beyond Rust: if astral text pushes
 * the UTF-16 total over JDA's limit, the last attachment fields are dropped.
 */
fun analysisEmbed(
    tr: Translator, loc: Locale, settings: ScanSettings, sources: List<Source>, analysis: Analysis, imageText: String? = null,
    imageProblems: Set<OcrProblem> = emptySet(),
): MessageEmbed {
    val (bandKey, colour) = ratingBand(analysis.rating)
    val band = tr.t(loc, bandKey)
    val would = wouldDo(analysis.verdict.score, settings)

    // Why an image gave no text (busy, timeout, no OCR ...), so a missing "Text in image" is not mistaken for "no text".
    val description = sources.map { sourceLine(tr, loc, it) } + tr.t(loc, "scanner-analyze-dry-run") +
        imageProblems.map { tr.t(loc, "check-image-problem-${it.id}") }

    var rating = tr.t(loc, "scanner-analyze-rating-value", mapOf("rating" to analysis.rating.toLong(), "band" to band))
    if (analysis.rating != analysis.verdict.score) {
        rating += "\n" + tr.t(loc, "scanner-analyze-scanner-score", mapOf("score" to analysis.verdict.score.toLong()))
    }

    val reasonLines = weightedLines(tr, loc, analysis.verdict.signals)
    val reasons = if (reasonLines.isEmpty()) tr.t(loc, "scanner-analyze-no-reasons") else reasonLines.joinToString("\n")

    var wouldTextValue = wouldText(tr, loc, would, settings)
    if (analysis.verdict.nsfwLink) {
        val action = tr.t(loc, nsfwKey(settings.nsfwAction))
        wouldTextValue += "\n" + tr.t(loc, "scanner-analyze-would-nsfw", mapOf("action" to action))
    }

    val embed = EmbedBuilder()
        .setTitle(fitUtf16(tr.t(loc, "scanner-analyze-title"), MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(colour)
        .setDescription(fitUtf16(truncateChars(description.joinToString("\n"), DESCRIPTION_MAX), MessageEmbed.DESCRIPTION_MAX_LENGTH))
        .addField(tr.t(loc, "scanner-analyze-field-rating"), value(rating), true)
        .addField(tr.t(loc, "scanner-analyze-field-would"), value(wouldTextValue), true)
        .addField(tr.t(loc, "scanner-analyze-field-why"), value(whyLines(tr, loc, analysis).joinToString("\n")), false)
    if (analysis.rating >= WHAT_TO_DO_FROM) {
        embed.addField(tr.t(loc, "scanner-analyze-field-what-to-do"), value(tr.t(loc, "scan-explain-what-to-do")), false)
    }
    embed.addField(tr.t(loc, "scanner-analyze-field-reasons"), value(reasons), false)

    if (analysis.verdict.domains.isNotEmpty()) {
        val domains = analysis.verdict.domains.map { d -> if (d in analysis.verdict.riskyDomains) "⚠ `$d`" else "`$d`" }
        embed.addField(
            tr.t(loc, "scanner-analyze-field-domains"),
            value(joinLimited(domains, ", ", ANALYZE_FIELD_MAX, tr.t(loc, "scanner-none"))), false,
        )
    }
    // The text read from images (OCR), capped; dropped first when the embed would be too long.
    val shownImageText = imageText?.takeIf { it.isNotBlank() }
    if (shownImageText != null) {
        embed.addField(tr.t(loc, "scanner-analyze-field-image-text"), value(imageTextBlock(shownImageText)), false)
    }
    // One field per attachment (at most 10), so each keeps its own 1024 chars.
    for ((i, report) in analysis.attachments.withIndex()) {
        embed.addField(
            tr.t(loc, "scanner-analyze-field-attachment", mapOf("n" to (i + 1).toLong())),
            value(attachmentBlock(tr, loc, report)), false,
        )
    }
    embed.setFooter(fitUtf16(tr.t(loc, "scanner-analyze-footer"), MessageEmbed.TEXT_MAX_LENGTH))
    // Only the last fields are dropped (the attachments, then the image text): the others are bounded (<= 1024 each, about 5 fields) and fit.
    var removable = analysis.attachments.size + if (shownImageText != null) 1 else 0
    while (embed.length() > ANALYZE_EMBED_TOTAL_MAX && removable > 0) {
        embed.fields.removeAt(embed.fields.size - 1)
        removable--
    }
    return embed.build()
}

/**
 * `https://discord.com/channels/<guild>/<channel>/<message>` (also `ptb.`, `canary.` and `discordapp.com`) -> its ids.
 * Anything else, including DM links (`@me`), is `null`. Ids must be positive and fit a signed 64-bit value (snowflakes do).
 */
fun parseMessageLink(link: String): Triple<Long, Long, Long>? {
    val trimmed = rustTrim(link)
    val host = webDomainHost(trimmed) ?: return null
    val bare = host.removePrefix("ptb.").takeIf { it != host } ?: host.removePrefix("canary.")
    if (bare != "discord.com" && bare != "discordapp.com") return null
    // After the scheme, its slashes and the authority comes the path, up to the query or fragment.
    val afterScheme = trimmed.substring(trimmed.indexOf(':') + 1).trimStart('/', '\\')
    val pathStart = afterScheme.indexOfFirst { it == '/' || it == '\\' || it == '?' || it == '#' }
    if (pathStart < 0) return null
    var path = afterScheme.substring(pathStart)
    path = path.substringBefore('#').substringBefore('?')
    val segments = path.replace('\\', '/').split('/').filter { it.isNotEmpty() }
    if (segments.size != 4 || segments[0] != "channels") return null
    fun id(s: String): Long? = if (s.all { it in '0'..'9' }) s.toLongOrNull()?.takeIf { it > 0 } else null
    return Triple(id(segments[1]) ?: return null, id(segments[2]) ?: return null, id(segments[3]) ?: return null)
}

/** `/scanner analyze` options. */
data class AnalyzeOptions(val text: String?, val message: String?, val attachments: List<AnalyzeAttachment>)

/** What an analysis needs besides the interaction's own data. */
internal class AnalyzeDeps(
    val service: ScannerService,
    val scanRepo: ScanRepo,
    val gateway: ScannerCommandGateway,
    val tr: Translator,
    /** Reads the text of image attachments; `null` (or without tesseract) leaves images to their metadata. */
    val images: ImageTextReader? = null,
)

/** The real author's context for a message (read-only: the punishment count comes straight from the DB, not through the scanner's cache). */
private suspend fun authorContext(deps: AnalyzeDeps, guild: Long, message: AnalyzeMessage, now: Long): AuthorContext = AuthorContext(
    authorId = message.authorId,
    accountCreatedAt = snowflakeUnixSecs(message.authorId),
    joinedAt = message.joinedAt,
    priorPunishments = dbIo { deps.scanRepo.recentPunishments(guild, message.authorId, now) },
)

/** The linked message, after checking it is in this guild, in a channel the presser can read; the fetch itself proves the bot can read it. */
private suspend fun fetchLinked(deps: AnalyzeDeps, guild: Long, link: String): AnalyzeMessage {
    val (linkGuild, channel, message) = parseMessageLink(link) ?: throw ModException("err-analyze-bad-link")
    if (linkGuild != guild) throw ModException("err-analyze-other-guild")
    if (deps.gateway.channelGuildId(channel) != guild) {
        log.warn("scanner: refusing channel from another guild guild={} channel={}", guild, channel)
        throw ModException("err-scanner-unknown-channel")
    }
    if (!deps.gateway.presserCanRead(channel)) {
        log.info("analyze: presser cannot read the linked channel guild={} channel={}", guild, channel)
        throw ModException("err-analyze-no-access")
    }
    return deps.gateway.fetchMessage(channel, message) ?: throw ModException("err-analyze-message-unavailable")
}

/** Builds the request from the slash-command options; at least one must be given. */
internal suspend fun requestFromOptions(
    deps: AnalyzeDeps,
    guild: Long,
    channelId: Long,
    interactionId: Long,
    opts: AnalyzeOptions,
    now: Long,
): AnalyzeRequest {
    val text = opts.text?.takeIf { rustTrim(it).isNotEmpty() }
    val link = opts.message?.takeIf { rustTrim(it).isNotEmpty() }
    if (text == null && link == null && opts.attachments.isEmpty()) throw ModException("err-analyze-nothing")
    val sources = mutableListOf<Source>()
    var body = ""
    var attachments = emptyList<AnalyzeAttachment>()
    var author = AuthorContext.NEUTRAL
    var channel = channelId
    var messageId = interactionId
    var mentions = 0L
    var roleMentions = 0L
    if (link != null) {
        val message = fetchLinked(deps, guild, link)
        val parts = messageParts(message)
        sources += Source.Message(guild, message.channelId, message.id)
        author = authorContext(deps, guild, message, now)
        channel = message.channelId
        messageId = message.id
        body = parts.text
        attachments = parts.attachments
        mentions = parts.users
        roleMentions = parts.roles
    }
    if (text != null) {
        sources += Source.Text
        val (users, roles) = countMentions(text)
        mentions += users
        roleMentions += roles
        if (body.isNotEmpty()) body += "\n"
        body += text
    }
    if (opts.attachments.isNotEmpty()) {
        sources += Source.Attachments(opts.attachments.size)
        attachments = attachments + opts.attachments
    }
    return AnalyzeRequest(sources, body, attachments.take(MAX_ATTACHMENTS), author, channel, messageId, mentions, roleMentions)
}

/** The request for the message command: the clicked message from the interaction's resolved data (the presser is looking at it, so no access check is needed). */
internal suspend fun requestFromMenu(deps: AnalyzeDeps, guild: Long, message: AnalyzeMessage, now: Long): AnalyzeRequest {
    val parts = messageParts(message)
    return AnalyzeRequest(
        sources = listOf(Source.Message(guild, message.channelId, message.id)),
        text = parts.text,
        attachments = parts.attachments.take(MAX_ATTACHMENTS),
        author = authorContext(deps, guild, message, now),
        channelId = message.channelId,
        messageId = message.id,
        mentionCount = parts.users,
        roleMentionCount = parts.roles,
    )
}

/** The dry run: [ScannerService.analyze] with the guild's lists. */
internal fun analyzeWith(service: ScannerService, cfg: net.polarsystems.polarbot.scanner.GuildScanConfig, guild: Long, req: AnalyzeRequest, now: Long): Analysis =
    analyzeWithLists(service, cfg.lists(), guild, req, now)

/** The dry run with explicit [lists] (`/check` passes empty ones). */
internal fun analyzeWithLists(service: ScannerService, lists: net.polarsystems.scan.GuildLists, guild: Long, req: AnalyzeRequest, now: Long): Analysis {
    val names = req.attachments.map { it.filename }
    val input = MessageInput(
        guildId = guild,
        channelId = req.channelId,
        messageId = req.messageId,
        authorId = req.author.authorId,
        content = req.text,
        attachmentNames = names,
        accountCreatedAt = req.author.accountCreatedAt,
        joinedAt = req.author.joinedAt,
        mentionCount = req.mentionCount,
        roleMentionCount = req.roleMentionCount,
        isEdit = false,
        priorPunishments = req.author.priorPunishments,
    )
    val metas = req.attachments.take(MAX_ATTACHMENTS).map { AttachmentMeta(it.filename, it.contentType, it.size) }
    return service.analyze(input, metas, lists, now)
}

/** The CDN URLs of the images among [attachments] that may be read (image type, within the size cap), at most [net.polarsystems.polarbot.ocr.MAX_OCR_IMAGES]. */
internal fun ocrUrls(attachments: List<AnalyzeAttachment>): List<String> = attachments
    .filter { it.url != null && imageOk(AttachmentInfo(it.filename, it.contentType, it.size, it.url)) == null }
    .map { it.url!! }
    .take(net.polarsystems.polarbot.ocr.MAX_OCR_IMAGES)

/** [text] followed by [imageText] on its own line(s). */
internal fun withImageText(text: String, imageText: String): String =
    if (imageText.isEmpty()) text else if (text.isEmpty()) imageText else "$text\n$imageText"

/** Runs the analysis and builds the reply embed. Images are read when OCR is available; their text is analysed and shown (capped). */
internal suspend fun analyzeReply(deps: AnalyzeDeps, loc: Locale, guild: Long, user: Long, req: AnalyzeRequest, now: Long): MessageEmbed {
    val cfg = deps.service.guildConfig(guild)
    val urls = ocrUrls(req.attachments)
    val images: ImageTexts = when {
        urls.isEmpty() -> ImageTexts.NONE
        deps.images == null || !deps.images.available -> ImageTexts("", 0, setOf(OcrProblem.UNAVAILABLE))
        else -> deps.images.read(urls)
    }
    val effective = if (images.text.isEmpty()) req else req.copy(text = withImageText(req.text, images.text))
    val analysis = analyzeWith(deps.service, cfg, guild, effective, now)
    // Never the text, only who ran it and the rating.
    log.info("scanner dry-run analysis guild={} user={} rating={}", guild, user, analysis.rating)
    return analysisEmbed(deps.tr, loc, cfg.settings, req.sources, analysis, images.text, images.problems)
}
