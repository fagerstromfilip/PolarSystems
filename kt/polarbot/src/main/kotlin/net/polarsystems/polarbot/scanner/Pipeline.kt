package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.Permission
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.ChannelMode
import net.polarsystems.polarbot.db.ChannelRule
import net.polarsystems.polarbot.db.NsfwAction
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.permissions.PingRoles
import net.polarsystems.polarbot.permissions.effectiveLevel
import net.polarsystems.scan.MessageInput
import net.polarsystems.scan.Signal
import net.polarsystems.scan.SignalKind
import org.slf4j.LoggerFactory
import java.nio.ByteBuffer
import java.security.MessageDigest

/*
 * MessageCreate / MessageUpdate => scan => action => card (port of `scanner/pipeline.rs`).
 *
 * The card is queued on [CardDispatcher] (never posted from the handler). A link to an adult site is its own category:
 * the guild's `nsfw_action` decides ([decideNsfw]), never in a channel Discord marks age-restricted (threads follow
 * their parent; a channel whose flag cannot be read counts as age-restricted), and the stronger of the scam and NSFW
 * actions is taken ([combineActions]).
 */

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.scanner.Pipeline")

/** Discord's epoch (2015-01-01) in unix milliseconds. */
private const val DISCORD_EPOCH_MS = 1_420_070_400_000L

/** Authors at this level or above are never scanned. */
private val STAFF_LEVEL = Level.MOD

/** The log level at which every scan score is logged (Rust `min_level(ScanScore)`). */
const val SCAN_SCORE_MIN_LEVEL = 9

/** Why a message is not scanned. */
enum class Skip {
    NOT_IN_GUILD,
    BOT,
    WEBHOOK,
    SYSTEM,

    /** Nothing to scan (no text and no attachments, or an edit without text). */
    EMPTY,

    /** A `MessageUpdate` that is not an edit (e.g. a link preview was added). */
    NOT_EDITED,
    DISABLED,

    /** Exempt channel, or not monitored in `selected` mode. */
    CHANNEL,
    EXEMPT_ROLE,

    /** The author is at Mod level or above. */
    STAFF,
}

/** The text to scan: the message content, or for a forward (empty content) the forwarded messages' text. */
fun scanText(message: ScanMessage): String {
    if (rustTrim(message.content).isNotEmpty() || message.snapshots.isEmpty()) return message.content
    val parts = message.snapshots.map { it.content }.filter { rustTrim(it).isNotEmpty() }
    return when (parts.size) {
        0 -> message.content
        1 -> parts[0]
        else -> parts.joinToString("\n")
    }
}

/** Attachment file names, including those of forwarded messages. */
fun attachmentNames(message: ScanMessage): List<String> = message.attachmentNames + message.snapshots.flatMap { it.attachmentNames }

/** Rules that need only the message: DMs, bots, webhooks, system messages, nothing to scan. */
fun skipMessage(message: ScanMessage, isEdit: Boolean): Skip? {
    if (message.guildId == null) return Skip.NOT_IN_GUILD
    if (message.authorIsBot) return Skip.BOT
    if (message.webhook) return Skip.WEBHOOK
    if (message.kind == MessageKind.OTHER) return Skip.SYSTEM
    val textEmpty = rustTrim(scanText(message)).isEmpty()
    if (isEdit) {
        if (!message.edited) return Skip.NOT_EDITED
        if (textEmpty) return Skip.EMPTY
    } else if (textEmpty && attachmentNames(message).isEmpty()) {
        return Skip.EMPTY
    }
    return null
}

/** Whether [channel] (a thread falls back to its [parent]'s rule) is scanned. */
fun channelScanned(cfg: GuildScanConfig, channel: Long, parent: Long?): Boolean {
    val rule = cfg.channelRules[channel] ?: parent?.let { cfg.channelRules[it] }
    return when (cfg.settings.channelMode) {
        ChannelMode.ALL -> rule != ChannelRule.EXEMPT
        ChannelMode.SELECTED -> rule == ChannelRule.MONITOR
    }
}

/** Rules that need the guild's configuration: scanner off, channel rules, exempt roles and staff authors. */
fun skipInGuild(cfg: GuildScanConfig, channel: Long, parent: Long?, authorRoles: List<Long>, authorLevel: Level): Skip? {
    if (!cfg.settings.enabled) return Skip.DISABLED
    if (!channelScanned(cfg, channel, parent)) return Skip.CHANNEL
    if (authorRoles.any { it in cfg.exemptRoles }) return Skip.EXEMPT_ROLE
    if (authorLevel >= STAFF_LEVEL) return Skip.STAFF
    return null
}

/** The author's level: the guild owner and ADMINISTRATOR are Owner, otherwise the highest mapped role level. */
fun authorLevel(isOwner: Boolean, permissions: Collection<Permission>, roles: List<Long>, mapped: List<Pair<Long, Level>>): Level =
    if (isOwner) Level.OWNER else effectiveLevel(permissions, roles, mapped)

/** Unix seconds encoded in a snowflake (the id is read as unsigned, like Rust's `u64`). */
fun snowflakeUnixSecs(id: Long): Long = ((id ushr 22) + DISCORD_EPOCH_MS) / 1000

/**
 * The scanner input for a guild message (`null` outside a guild); [content] is its [scanText]. The account age comes
 * from the author's snowflake, the join time from the message's member data.
 */
fun messageInput(
    message: ScanMessage,
    content: String,
    attachmentNames: List<String>,
    priorPunishments: Int,
    isEdit: Boolean,
): MessageInput? {
    val guild = message.guildId ?: return null
    return MessageInput(
        guildId = guild,
        channelId = message.channelId,
        messageId = message.id,
        authorId = message.authorId,
        content = content,
        attachmentNames = attachmentNames,
        accountCreatedAt = snowflakeUnixSecs(message.authorId),
        joinedAt = message.joinedAt,
        mentionCount = message.mentionCount,
        roleMentionCount = message.roleMentionCount,
        isEdit = isEdit,
        priorPunishments = priorPunishments,
    )
}

/** The kind of a scanner punishment as the (later) event log names it (Rust `ScannerPunishment`). */
enum class ScannerPunishment { DELETE, TIMEOUT, KICK, BAN, HACKED }

/** The log entry for a scanner punishment; `null` for a log-only flag. */
fun punishment(action: ScanAction): ScannerPunishment? = when (action) {
    ScanAction.LOG -> null
    ScanAction.DELETE -> ScannerPunishment.DELETE
    ScanAction.TIMEOUT -> ScannerPunishment.TIMEOUT
    ScanAction.KICK -> ScannerPunishment.KICK
    ScanAction.BAN -> ScannerPunishment.BAN
    ScanAction.HACKED -> ScannerPunishment.HACKED
}

/** What the guild's NSFW-link setting does with an adult-site link outside age-restricted channels: `null` for Ignore; in log-only mode at most a log. */
fun decideNsfw(settings: ScanSettings): ScanAction? {
    if (!settings.enabled) return null
    val action = when (settings.nsfwAction) {
        NsfwAction.IGNORE -> return null
        NsfwAction.LOG -> ScanAction.LOG
        NsfwAction.DELETE -> ScanAction.DELETE
        NsfwAction.DELETE_TIMEOUT -> ScanAction.TIMEOUT
    }
    return if (settings.actionsEnabled) action else ScanAction.LOG
}

/** How strong an action is (a hacked-account action always wins). */
private fun severity(action: ScanAction): Int = when (action) {
    ScanAction.LOG -> 0
    ScanAction.DELETE -> 1
    ScanAction.TIMEOUT -> 2
    ScanAction.KICK -> 3
    ScanAction.BAN -> 4
    ScanAction.HACKED -> 5
}

/** The stronger of the scam action and the NSFW-link action. */
fun combineActions(scam: ScanAction?, nsfw: ScanAction?): ScanAction? =
    if (scam != null && nsfw != null) (if (severity(nsfw) > severity(scam)) nsfw else scam) else scam ?: nsfw

/**
 * Whether Discord marks [channel] age-restricted (NSFW); a thread follows its parent. From the gateway's cache, else over
 * HTTP; anything that cannot be read counts as age-restricted, so the NSFW-link setting never acts where it might not be
 * wanted.
 */
suspend fun ageRestricted(gateway: ScanGateway, channel: Long): Boolean {
    val info = gateway.channelInfo(channel) ?: return true
    if (!info.isThread) return info.nsfw
    val parent = info.parentId ?: return true
    return gateway.channelInfo(parent)?.nsfw ?: true
}

/**
 * Reason order on cards and log lines: an adult-site link first (its own category, weight 0, so it is never cut off),
 * then the strongest.
 */
val reasonOrder: Comparator<Signal> = Comparator { a, b ->
    val adult = { s: Signal -> s.kind == SignalKind.AdultDomain }
    val byAdult = adult(b).compareTo(adult(a))
    if (byAdult != 0) byAdult else b.weight.compareTo(a.weight)
}

/** The verdict's reasons as plain translated lines, strongest first (see [reasonOrder]), at most [MAX_REASONS]. */
fun reasonLines(tr: Translator, locale: Locale, signals: List<Signal>): List<String> =
    signals.sortedWith(reasonOrder).take(MAX_REASONS).map { s -> tr.t(locale, s.detail.key, s.detail.args.toMap()) }

/** Whether a flag counts as "acted" in the `/scanner status` counters: the action deletes and the message is gone. */
fun acted(action: ScanAction, messageDeleted: Boolean): Boolean = action.deletes && messageDeleted

/**
 * An update of an uncached message counts as an edit only when its edit timestamp is at most this old (Discord sets it on
 * every real edit; a link preview or a pin keeps the old one). Rust `RECENT_EDIT_SECS`.
 */
const val RECENT_EDIT_SECS = 60L

/**
 * Whether a MESSAGE_UPDATE changed the message text (Rust `is_content_edit`). [previous] is the hash of the content seen
 * before ([EditTracker.record]); without an edit timestamp it is never an edit; with a known previous text it must
 * differ; without one the edit must be recent.
 */
fun isContentEdit(previous: ContentDigest?, contentHash: ContentDigest, editedAt: Long?, now: Long): Boolean {
    if (editedAt == null) return false
    return if (previous != null) previous != contentHash else now - editedAt <= RECENT_EDIT_SECS
}

/** The first 128 bits of the SHA-256 of a message's text; collision-resistant, and the text itself is never kept. */
data class ContentDigest(val hi: Long, val lo: Long)

/**
 * A small bounded map of message id -> digest of the last content seen, standing in for the message cache Rust compares
 * an update against. SHA-256 (not a fast unkeyed hash) so nobody can craft a scam text that collides with a harmless one
 * and have the edit skipped as "unchanged".
 */
class EditTracker(private val max: Int = 20_000) {
    private val map = object : LinkedHashMap<Long, ContentDigest>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ContentDigest>) = size > max
    }

    /** Stores the digest of [content] for [id]; returns the previous digest. */
    @Synchronized fun record(id: Long, digest: ContentDigest): ContentDigest? = map.put(id, digest)

    companion object {
        fun hash(content: String): ContentDigest {
            val d = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
            val b = ByteBuffer.wrap(d)
            return ContentDigest(b.getLong(), b.getLong())
        }
    }
}

/** A scan score for the event log (level 9). */
data class ScanScoreEvent(
    val channelId: Long,
    val messageId: Long,
    val userId: Long,
    val score: Int,
    val reasons: List<String>,
)

/**
 * Every scan score is logged at log level 9 (Rust `LogEvent::ScanScore`): in the app this is `scanScoreLog(logger)`;
 * [none] drops them (tests). (The level-1/3 `ScannerAction` and `MessageFlagged` events of Rust are only ever logged when no
 * card is, i.e. at effective level 0, where nothing is logged; they have no counterpart here.)
 */
fun interface ScanScoreLog {
    fun log(guild: Long, event: ScanScoreEvent)

    companion object {
        val none = ScanScoreLog { _, _ -> }
    }
}

/** Scans guild messages and acts on the verdicts. Everything Discord- or JDA-specific comes in through [gateway]. */
class ScanPipeline(
    private val scanner: ScannerService,
    private val gateway: ScanGateway,
    private val actions: ActionDeps,
    private val stats: ScanStatsRepo,
    private val cards: CardDispatcher,
    private val tr: Translator,
    private val scoreLog: ScanScoreLog = ScanScoreLog.none,
    private val clock: () -> Long = ::nowUnix,
    private val edits: EditTracker = EditTracker(),
    private val pingRoles: PingRoles? = null,
) {
    /** The roles a punishment card pings; a failing lookup falls back to the explicit mod role rather than losing the card. */
    private suspend fun cardPingRoles(guild: Long, explicit: Long?): List<Long> {
        val resolver = pingRoles ?: return listOfNotNull(explicit)
        return try {
            resolver.pingRoles(guild)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("could not resolve the ping roles guild={} error={}", guild, e.toString())
            listOfNotNull(explicit)
        }
    }

    /**
     * Scans a guild message (skips bots, webhooks, system messages, DMs, disabled scanner, exempt/unmonitored channels,
     * exempt roles and Mod+ authors) and acts on the verdict. Never throws except cancellation.
     */
    suspend fun onMessage(message: ScanMessage, isEdit: Boolean) {
        if (skipMessage(message, isEdit) != null) return
        val guild = message.guildId ?: return
        log.debug(
            "scanning guild={} channel={} message={} edit={} rolesComplete={}",
            guild, message.channelId, message.id, isEdit, message.rolesComplete,
        )
        // An update that did not change the text (link preview, pin, flags) is not rescanned.
        val hash = EditTracker.hash(message.content)
        val previous = edits.record(message.id, hash)
        if (isEdit && !isContentEdit(previous, hash, message.editedAt, clock())) return
        val cfg = try {
            scanner.guildConfig(guild)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("scanner settings unavailable; message not scanned guild={} error={}", guild, e.toString())
            return
        }
        val author = message.authorId
        val roles = message.memberRoles
        val level = authorLevel(
            gateway.guildOwnerId(guild) == author,
            gateway.cachedPermissions(guild, roles),
            roles,
            cfg.roleLevels,
        )
        val parent = gateway.cachedThreadParent(message.channelId)
        if (skipInGuild(cfg, message.channelId, parent, roles, level) != null) return

        val now = clock()
        val prior = scanner.priorPunishments(guild, author, now)
        val text = scanText(message)
        val names = attachmentNames(message)
        val input = messageInput(message, text, names, prior, isEdit) ?: return
        val verdict = scanner.scan(input, cfg.lists(), now)
        val reasons = { reasonLines(tr, cfg.locale, verdict.signals) }
        val scamAction = decideAction(verdict.score, verdict.hacked != null, cfg.settings)
        val nsfwAction = decideNsfw(cfg.settings)?.takeIf { verdict.nsfwLink && !ageRestricted(gateway, message.channelId) }
        var action = combineActions(scamAction, nsfwAction)
        if (action == null) {
            // Level 9: every scan score, including low ones. The reasons are translated only when the guild logs this.
            if (cfg.effectiveLogLevel >= SCAN_SCORE_MIN_LEVEL) {
                scoreLog.log(guild, ScanScoreEvent(message.channelId, message.id, author, verdict.score, reasons()))
            }
            return
        }
        val decided = action
        if (action.isPunishment && !message.rolesComplete) {
            // The exempt/staff checks may have missed a role JDA does not know: delete only, never punish.
            log.debug("author roles incomplete; punishment downgraded to a delete guild={}", guild)
            action = ScanAction.DELETE
        }
        if (action.isPunishment && !scanner.notePunishment(guild, author)) {
            // Already punished moments ago: just clean up, one ping per incident.
            action = ScanAction.DELETE
        }

        val flagged = Flagged(guild, message.channelId, message.id, author, verdict.score)
        val burst = verdict.hacked?.messages ?: emptyList()
        val done = executeScanAction(actions, cfg, action, flagged, burst)
        // Aggregate counters only (guild, day, two numbers); a failure costs one count.
        try {
            withContext(Dispatchers.IO) { stats.recordScanFlag(guild, now, acted(action, done.messageDeleted)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("could not count a scanner flag guild={} error={}", guild, e.toString())
        }
        log.info(
            "scanner flagged a message guild={} channel={} user={} score={} nsfw={} action={} failed={} decided={} rolesComplete={} card={}",
            guild, message.channelId, author, verdict.score, nsfwAction != null, action.code, done.error != null,
            decided.code, message.rolesComplete, postsCard(cfg.effectiveLogLevel),
        )

        val actionError = done.error?.let { tr.t(cfg.locale, it.key, it.args) }

        // The card is the log entry of a flag: posted at log level >= 1 with a log channel.
        if (!postsCard(cfg.effectiveLogLevel)) return
        cards.submit(
            guild,
            CardInput(
                guildId = guild,
                channelId = message.channelId,
                messageId = message.id.takeIf { !done.messageDeleted },
                authorId = author,
                score = verdict.score,
                action = action,
                content = text,
                reasons = verdict.signals.sortedWith(reasonOrder).map { it.detail },
                domains = verdict.domains,
                riskyDomains = verdict.riskyDomains,
                extraMessages = 0,
                pingRoles = if (action.isPunishment) cardPingRoles(guild, cfg.settings.modRoleId) else emptyList(),
                actionError = actionError,
                undoable = done.undoable,
            ),
        )
    }
}
