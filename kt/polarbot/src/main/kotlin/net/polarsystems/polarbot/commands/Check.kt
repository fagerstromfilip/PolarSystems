package net.polarsystems.polarbot.commands

import net.polarsystems.polarbot.config.BOT_TUNING
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.MessageContextInteractionEvent
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.polarbot.ocr.ImageTextReader
import net.polarsystems.polarbot.ocr.ImageTexts
import net.polarsystems.polarbot.ocr.OcrProblem
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.scan.Analysis
import net.polarsystems.scan.GuildLists
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.TimeUnit

// `/check [text:] [image:]` and the "Check with PolarBot" message command: anyone can ask "is this a scam?" about a text, a
// screenshot or a message, in a server, in a DM with PolarBot or (installed on their account) anywhere. It is the scanner's
// dry run (the same code as `/scanner analyze`) with no server lists and a neutral author, answered ephemerally in plain
// words for a member: how likely a scam it is, why, and what to do. The text of an image (OCR) is added to the text that is
// analysed. Nothing is stored; the log gets one line with the user and the rating, never the text.

/** The message command's name (right-click a message, Apps). */
const val CHECK_MENU_NAME = "Check with PolarBot"

/** One-line description of the message command for `/help`. */
const val CHECK_MENU_DESC_KEY = "cmd-check-menu-desc"

/** Uses per user per [CHECK_WINDOW]. */
val CHECK_PER_WINDOW: Int get() = BOT_TUNING["check.per_window"].toInt()
val CHECK_WINDOW: Duration get() = Duration.ofSeconds(BOT_TUNING["check.window_secs"])

/** Users remembered by the limiter; when full, users whose window has passed are dropped first. */
internal const val CHECK_LIMITER_CAP = 4096

private const val FIELD_MAX = 1024
private const val COLOUR_LOW = 0x57F287
private const val COLOUR_ELEVATED = 0xFEE75C
private const val COLOUR_HIGH = 0xE67E22
private const val COLOUR_SEVERE = 0xED4245

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.check")

/** No server lists: `/check` rates the text as a stranger's, whatever server it is run in. */
private val NO_LISTS = GuildLists(emptySet(), emptySet(), allowInvites = false)

/** A sliding window per user: at most [max] uses in [window]; at most [cap] users are remembered. */
internal class RateLimiter(private val max: Int, private val window: Duration, private val cap: Int) {
    private val uses = HashMap<Long, ArrayDeque<Long>>()

    /** Nanoseconds [user] still has to wait at [now] (a [System.nanoTime] value); otherwise records the use and returns `null`. */
    @Synchronized
    fun check(user: Long, now: Long): Long? {
        val w = window.toNanos()
        val times = uses[user]
        if (times != null) {
            while (times.isNotEmpty() && now - times.first() >= w) times.removeFirst()
            if (times.size >= max) return w - (now - times.first())
        }
        if (times == null && uses.size >= cap) {
            uses.entries.removeIf { (_, t) -> t.isEmpty() || now - t.last() >= w }
            if (uses.size >= cap) uses.clear()
        }
        uses.getOrPut(user) { ArrayDeque() }.addLast(now)
        return null
    }

    @Synchronized
    fun size(): Int = uses.size
}

/** What to check: the text, the attachments (their images are read when OCR is on) and the mentions in the text. */
internal data class CheckInput(
    val text: String,
    val attachments: List<AnalyzeAttachment>,
    val mentions: Long = 0,
    val roleMentions: Long = 0,
)

/** What `/check` answers: a result, or a short text (what is missing). */
internal sealed interface CheckReply {
    data class Embed(val embed: MessageEmbed) : CheckReply
    data class Text(val text: String) : CheckReply
}

internal class CheckDeps(val service: ScannerService, val images: ImageTextReader?, val tr: Translator)

/** Why an image attachment is not read at all (`null` when it can be tried). */
private fun ocrRefusal(a: AnalyzeAttachment): OcrProblem? {
    val refusal = imageOk(AttachmentInfo(a.filename, a.contentType, a.size, a.url ?: "")) ?: return null
    return if (refusal.key == "gif-err-too-large") OcrProblem.FILE_TOO_LARGE else OcrProblem.DOWNLOAD
}

/** Plain-words key of the rating band (`low`, `elevated`, `high`, `severe`). */
internal fun bandId(rating: Int): String = ratingBand(rating).first.removePrefix("scanner-analyze-band-")

private fun colourOf(rating: Int): Int = when (bandId(rating)) {
    "low" -> COLOUR_LOW
    "elevated" -> COLOUR_ELEVATED
    "high" -> COLOUR_HIGH
    else -> COLOUR_SEVERE
}

private fun field(v: String): String = fitUtf16(truncateChars(v, FIELD_MAX), MessageEmbed.VALUE_MAX_LENGTH)

/** The result embed: the likelihood in words, the strongest reasons, what to do, and what could not be read. */
internal fun checkEmbed(tr: Translator, loc: Locale, analysis: Analysis, images: ImageTexts): MessageEmbed {
    val rating = analysis.rating
    val notes = buildList {
        if (images.text.isNotEmpty()) add(tr.t(loc, "check-note-image-text"))
        for (p in images.problems) add(tr.t(loc, "check-image-problem-${p.id}"))
    }
    val builder = EmbedBuilder()
        .setTitle(tr.t(loc, "check-title"))
        .setColor(colourOf(rating))
        .addField(tr.t(loc, "check-field-likelihood"), field(tr.t(loc, "check-band-${bandId(rating)}")), false)
        .addField(tr.t(loc, "check-field-why"), field(whyLines(tr, loc, analysis).joinToString("\n")), false)
        .addField(
            tr.t(loc, "check-field-what-to-do"),
            field(tr.t(loc, if (rating >= WHAT_TO_DO_FROM) "check-what-to-do-risky" else "check-what-to-do-low")), false,
        )
        .setFooter(fitUtf16(tr.t(loc, "check-footer"), MessageEmbed.TEXT_MAX_LENGTH))
    if (notes.isNotEmpty()) builder.setDescription(fitUtf16(notes.joinToString("\n"), MessageEmbed.DESCRIPTION_MAX_LENGTH))
    return builder.build()
}

/**
 * Runs one check. Reads the images first (when OCR is on), adds their text to [CheckInput.text], and rates the lot with the
 * scanner's dry run. Answers a short text when there is nothing to rate (no text, and an image that gave none).
 */
internal suspend fun runCheck(deps: CheckDeps, loc: Locale, user: Long, input: CheckInput, now: Long): CheckReply {
    val tr = deps.tr
    val urls = ocrUrls(input.attachments)
    val read = when {
        urls.isEmpty() -> ImageTexts.NONE
        deps.images == null || !deps.images.available -> ImageTexts("", 0, setOf(OcrProblem.UNAVAILABLE))
        else -> deps.images.read(urls)
    }
    // An image that cannot be read at all (too large for OCR, no CDN address) is said so, not rated as if it were clean.
    val refused = input.attachments.filter { looksLikeImage(it.filename, it.contentType) && it.url !in urls && ocrRefusal(it) != null }
        .mapNotNull { ocrRefusal(it) }.toSet()
    val images = if (refused.isEmpty()) read else ImageTexts(read.text, read.tried, read.problems + refused)
    val text = withImageText(input.text, images.text)
    // Files that are not images are still rated by name and type.
    val files = input.attachments.any { !looksLikeImage(it.filename, it.contentType) }
    if (rustTrim(text).isEmpty() && !files) {
        val key = when {
            urls.isEmpty() && images.problems.isEmpty() -> "check-err-nothing"
            images.problems.isNotEmpty() -> "check-err-image-${images.problems.first().id}"
            else -> "check-err-image-no-text"
        }
        log.info("check: nothing to rate user={} reason={}", user, key)
        return CheckReply.Text(tr.t(loc, key))
    }
    val request = AnalyzeRequest(
        sources = listOf(Source.Text),
        text = text,
        attachments = input.attachments.take(MAX_ATTACHMENTS),
        author = AuthorContext.NEUTRAL,
        channelId = 0,
        messageId = 0,
        mentionCount = input.mentions,
        roleMentionCount = input.roleMentions,
    )
    val analysis = analyzeWithLists(deps.service, NO_LISTS, 0, request, now)
    // Never the text, only who asked and the rating.
    log.info("check user={} rating={}", user, analysis.rating)
    return CheckReply.Embed(checkEmbed(tr, loc, analysis, images))
}

private val limiter = RateLimiter(CHECK_PER_WINDOW, CHECK_WINDOW, CHECK_LIMITER_CAP)

private val EVERYWHERE = arrayOf(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
private val BOTH_INSTALLS = arrayOf(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)

private fun slash(): CommandData = Jda.slash("check", CommandDefs.desc("cmd-check-desc"))
    .setContexts(*EVERYWHERE)
    .setIntegrationTypes(*BOTH_INSTALLS)
    .addOptions(
        OptionData(OptionType.STRING, "text", CommandDefs.desc("cmd-check-opt-text-desc"), false).setMaxLength(2000),
        OptionData(OptionType.ATTACHMENT, "image", CommandDefs.desc("cmd-check-opt-image-desc"), false),
    )

private fun menu(): CommandData = Jda.message(CHECK_MENU_NAME)
    .setContexts(*EVERYWHERE)
    .setIntegrationTypes(*BOTH_INSTALLS)

/** `/check` and "Check with PolarBot": open to everyone, wherever PolarBot is installed. */
object CheckCommands : OpenCommand {
    override val data: List<CommandData> = listOf(slash(), menu())

    override fun handles(name: String): Boolean = name == "check" || name == CHECK_MENU_NAME

    override suspend fun handle(app: App, event: GenericCommandInteractionEvent) {
        val loc = Locale.fromDiscordOrDefault(event.userLocale.locale)
        limiter.check(event.user.idLong, System.nanoTime())?.let { waitNanos ->
            val secs = maxOf(TimeUnit.NANOSECONDS.toSeconds(waitNanos), 1)
            replyEphemeral(event, app.tr.t(loc, "check-err-rate-limit", mapOf("secs" to secs.toString())))
            return
        }
        // Reading an image can take a while: acknowledge first (only the user sees the answer).
        try {
            event.deferReply(true).submit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("check: failed to defer: {}", e.toString())
            return
        }
        val input = if (event is MessageContextInteractionEvent) {
            val parts = messageParts(analyzeMessageOf(event.target))
            CheckInput(parts.text, parts.attachments, parts.users, parts.roles)
        } else {
            val text = event.getOption("text")?.asString.orEmpty()
            val image = event.getOption("image")?.asAttachment
            val (users, roles) = countMentions(text)
            CheckInput(text, listOfNotNull(image?.let { AnalyzeAttachment(it.fileName, it.contentType, it.size.toLong(), it.url) }), users, roles)
        }
        val deps = CheckDeps(app.scanner, app.imageText, app.tr)
        val now = System.currentTimeMillis() / 1000
        when (val reply = runCheck(deps, loc, event.user.idLong, input, now)) {
            is CheckReply.Embed -> event.hook.editOriginalEmbeds(reply.embed).setAllowedMentions(emptyList()).submit().await()
            is CheckReply.Text -> event.hook.editOriginal(reply.text).setAllowedMentions(emptyList()).submit().await()
        }
    }
}
