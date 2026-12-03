package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.DomainList
import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.TrainingVerdict
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevelFor
import net.polarsystems.polarbot.moderation.isRustWhitespace
import net.polarsystems.polarbot.moderation.rustTrim
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.scan.isOfficial
import net.polarsystems.scan.registrableDomain
import org.slf4j.LoggerFactory

/*
 * Modlog card buttons (port of `scanner/components.rs`). custom id = `scan:<verb>:<target_user>:<action>:<score>`.
 *
 * Every press: acknowledge, then check that the card is the bot's, that its guild is the interaction's guild and that the
 * presser is at least Mod (fresh from the DB). A button is single use: the press claims the card in memory, re-checks the
 * components (snapshot and a fresh fetch) and finally disables every button, so a second press, even a racing one, gets
 * "already handled". Errors go to the presser as ephemeral follow-ups. JDA-free: [ButtonPress] is the seam.
 */

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.scanner.Components")

/** Prefix of every scanner button custom id; the interaction router dispatches on it. */
const val CUSTOM_ID_PREFIX = "scan:"

/** Discord's custom id limit. */
const val CUSTOM_ID_MAX = 100

/** Training category of every card verdict. */
private const val CATEGORY = "scam"

/** Level needed to press a card button. */
private val REQUIRED_LEVEL = Level.MOD

/** How far from the card's time the scanner's `mod_actions` row may be (it is written just before the card is posted). */
private const val CARD_ROW_WINDOW_SECS = 300L

enum class ButtonVerb(val code: String) {
    /** Violation. */
    YES("yes"),

    /** Not a violation. */
    NO("no"),
    UNDO("undo"),

    /** The ephemeral "Delete & time out?" follow-up after a log-only card was confirmed. */
    ACT("act"),
    ;

    companion object {
        fun parse(s: String): ButtonVerb? = entries.firstOrNull { it.code == s }
    }
}

/** A parsed button; [targetUser] is a Rust `u64` (see [uns]). */
data class CardButton(val verb: ButtonVerb, val targetUser: Long, val action: ScanAction, val score: Int) {
    /** At most 100 characters. */
    fun toCustomId(): String = "$CUSTOM_ID_PREFIX${verb.code}:${uns(targetUser)}:${action.code}:$score"

    companion object {
        fun parse(customId: String): CardButton? {
            if (customId.toByteArray(Charsets.UTF_8).size > CUSTOM_ID_MAX) return null
            if (!customId.startsWith(CUSTOM_ID_PREFIX)) return null
            val parts = customId.removePrefix(CUSTOM_ID_PREFIX).split(':')
            if (parts.size != 4) return null
            return CardButton(
                ButtonVerb.parse(parts[0]) ?: return null,
                parseId(parts[1]) ?: return null,
                ScanAction.parseCode(parts[2]) ?: return null,
                parseScore(parts[3]) ?: return null,
            )
        }
    }
}

private fun String.isAsciiDigits() = all { it in '0'..'9' }

/** A canonical decimal, non-zero `u64` (no sign, no leading zero, no whitespace), as its bit pattern. */
internal fun parseId(s: String): Long? {
    if (s.isEmpty() || s.length > 20 || s.startsWith('0') || !s.isAsciiDigits()) return null
    val n = try {
        java.lang.Long.parseUnsignedLong(s)
    } catch (e: NumberFormatException) {
        return null
    }
    return n.takeIf { it != 0L }
}

/** A canonical score `0..=100`. */
private fun parseScore(s: String): Int? {
    val canonical = s == "0" || (!s.startsWith('0') && s.isNotEmpty() && s.length <= 3)
    if (!canonical || !s.isAsciiDigits()) return null
    return s.toInt().takeIf { it <= 100 }
}

/** The card (or offer) message a button sits on, as the checks need it. */
data class PressMessage(
    val id: Long,
    val channelId: Long,
    val authorId: Long,
    /** `null` when the message carries no guild. */
    val guildId: Long?,
    val content: String,
    /** The first embed. */
    val embed: CardEmbed?,
    val rows: List<ComponentRow>,
    /** Unix seconds the message was created. */
    val timestampSecs: Long,
)

/**
 * One button press: what the interaction says and the ways to answer it (the JDA implementation is `JdaButtonPress`).
 */
interface ButtonPress {
    val customId: String
    val guildId: Long?

    /** Discord's guild locale tag, for error texts. */
    val guildLocale: String?

    /** The pressing member; its roles may be cache-filtered (the handler reads the raw ones). `null` outside a guild. */
    val presser: Presser?
    val message: PressMessage?

    /** Acknowledges without changing the message, within Discord's 3 s; `false` when Discord refused. */
    suspend fun acknowledge(): Boolean

    /** Edits the message the button is on (content and/or embed, buttons); never pings. */
    suspend fun update(content: String?, embed: CardEmbed?, rows: List<ComponentRow>)

    /** An ephemeral follow-up to the presser; never pings. */
    suspend fun followup(text: String, rows: List<ComponentRow> = emptyList())
}

/** Where the press came from, after the checks. */
sealed interface PressSource {
    data class Card(val data: CardData) : PressSource

    /** The follow-up: the flagged message (channel, message), if it still existed when offered. */
    data class Offer(val target: Pair<Long, Long>?) : PressSource
}

/** The jump link in a follow-up's text. */
private fun offerTarget(content: String): Triple<Long, Long, Long>? {
    val words = ArrayList<String>()
    val cur = StringBuilder()
    var i = 0
    while (i < content.length) {
        val cp = content.codePointAt(i)
        if (isRustWhitespace(cp)) {
            if (cur.isNotEmpty()) words.add(cur.toString())
            cur.setLength(0)
        } else {
            cur.appendCodePoint(cp)
        }
        i += Character.charCount(cp)
    }
    if (cur.isNotEmpty()) words.add(cur.toString())
    for (w in words) {
        val l = parseLink(w) ?: continue
        if (l.message != null) return Triple(l.guild, l.channel, l.message)
    }
    return null
}

/**
 * Checks a press (pure): a parseable button on a bot message in this guild, pressed by a Mod or above, not handled yet.
 * Returns where it came from. Failures are [ModException]s with Rust's keys.
 */
fun checkPress(
    tr: Translator,
    locale: Locale,
    bot: Long,
    guild: Long,
    button: CardButton?,
    message: PressMessage?,
    level: Level,
): Pair<CardButton, PressSource> {
    val b = button ?: throw ModException("scan-btn-invalid")
    val m = message ?: throw ModException("scan-btn-invalid")
    if (m.authorId != bot) throw ModException("scan-btn-invalid")
    if (m.guildId != null && m.guildId != guild) throw ModException("scan-btn-wrong-guild")
    val source = if (b.verb == ButtonVerb.ACT) {
        val (g, c, mid) = offerTarget(m.content) ?: throw ModException("scan-btn-invalid")
        if (g != guild) throw ModException("scan-btn-wrong-guild")
        PressSource.Offer(c to mid)
    } else {
        val data = m.embed?.let { readCard(tr, locale, it) } ?: throw ModException("scan-btn-invalid")
        if (data.guildId != guild) throw ModException("scan-btn-wrong-guild")
        PressSource.Card(data)
    }
    if (level < REQUIRED_LEVEL) throw ModException.InsufficientLevel(REQUIRED_LEVEL)
    if (isHandled(m.rows)) throw ModException("scan-btn-already-handled")
    return b to source
}

/** Domains from a card that may go on the block list: canonical registrable domains, never official. */
fun listableDomains(domains: List<String>): List<String> =
    domains.filter { it.isNotEmpty() && registrableDomain(it) == it && !isOfficial(it) }.take(MAX_DOMAINS)

/** The `mod_actions` kind the scanner recorded for a card's action, if any. */
fun recordedKind(action: ScanAction): ModActionKind? = when (action) {
    ScanAction.TIMEOUT, ScanAction.HACKED -> ModActionKind.TIMEOUT
    ScanAction.KICK -> ModActionKind.KICK
    ScanAction.BAN -> ModActionKind.BAN
    ScanAction.LOG, ScanAction.DELETE -> null
}

/** What the button handler needs. */
class CardButtonDeps(
    val gateway: ScanGateway,
    val scanner: ScannerService,
    val roles: RolesRepo,
    val modLog: ModLogRepo,
    val scanRepo: ScanRepo,
    val tr: Translator,
)

/** Handles `scan:` button presses. */
class CardButtons(private val deps: CardButtonDeps) {
    private val actionDeps = ActionDeps(deps.gateway, deps.modLog, deps.scanner)
    private val tr get() = deps.tr

    /** Handles one press; never throws except for cancellation. Acknowledges first, then answers errors as ephemeral follow-ups. */
    suspend fun handle(press: ButtonPress) {
        val button = CardButton.parse(press.customId)
        if (!press.acknowledge()) return
        try {
            run(press, button)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val mod = e as? ModException ?: ModException.Db(e)
            if (mod is ModException.Discord || mod is ModException.Db) {
                log.error("card button failed guild={}", press.guildId, e)
            } else {
                log.info("card button rejected guild={} user={} key={}", press.guildId, press.presser?.id, mod.key)
            }
            val locale = Locale.fromDiscordOrDefault(press.guildLocale)
            press.followup(tr.t(locale, mod.key, mod.args))
        }
    }

    private suspend fun <T> db(block: () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModException.Db(e)
    }

    private suspend fun run(press: ButtonPress, button: CardButton?) {
        val guild = press.guildId ?: throw ModException("err-guild-only")
        val presser0 = press.presser ?: throw ModException("err-guild-only")
        val cfg = try {
            deps.scanner.guildConfig(guild)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ModException.Db(e)
        }
        val locale = cfg.locale
        // The presser's roles as Discord reports them now (raw ids); JDA's copy drops roles it has not cached.
        val rawRoles = try {
            deps.gateway.memberRoleIds(guild, presser0.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.debug("could not read the presser's roles; using the cached ones: {}", e.toString())
            null
        }
        val presser = if (rawRoles != null) presser0.copy(roles = rawRoles) else presser0
        val (level, _) = callerLevelFor(deps.roles, guild, presser.permissions, presser.roles)
        val message = press.message
        val (b, source) = checkPress(tr, locale, deps.gateway.botUserId, guild, button, message, level)
        if (message == null) throw ModException("scan-btn-invalid")
        // A target id beyond 2^63 can't be a snowflake (it is only a valid u64).
        if (b.targetUser < 0) throw ModException("scan-btn-invalid")

        // Single use: one press at a time per card, then a fresh look at its buttons.
        (deps.scanner.claimCard(message.id) ?: throw ModException("scan-btn-already-handled")).use {
            if (deps.scanner.wasHandled(message.id)) throw ModException("scan-btn-already-handled")
            if (source is PressSource.Card) {
                val fresh = try {
                    deps.gateway.cardComponents(message.channelId, message.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (fresh == null) log.warn("could not fetch the card; using the snapshot") else if (isHandled(fresh)) throw ModException("scan-btn-already-handled")
            }
            when (source) {
                is PressSource.Offer -> act(press, cfg, b, message, source, presser, locale)
                is PressSource.Card -> verdict(press, cfg, b, message, source.data, presser, locale)
            }
            // Even if the message edit failed silently, a replay of this press is refused.
            deps.scanner.markHandled(message.id)
        }
    }

    private suspend fun act(press: ButtonPress, cfg: GuildScanConfig, b: CardButton, message: PressMessage, source: PressSource.Offer, presser: Presser, locale: Locale) {
        val user = "<@${uns(b.targetUser)}>"
        val text = try {
            deleteAndTimeout(actionDeps, deps.roles, cfg.settings, source.target, b.targetUser, b.score, presser)
            tr.t(locale, "scan-btn-act-done", mapOf("user" to user))
        } catch (e: ModException) {
            failed(locale, e)
        }
        press.update(text, null, disableButtons(message.rows))
    }

    private suspend fun verdict(press: ButtonPress, cfg: GuildScanConfig, b: CardButton, message: PressMessage, data: CardData, presser: Presser, locale: Locale) {
        val guild = cfg.settings.guildId
        val outcome = ArrayList<String>()
        when (b.verb) {
            ButtonVerb.YES, ButtonVerb.NO -> {
                val (v, key) = if (b.verb == ButtonVerb.YES) TrainingVerdict.VIOLATION to "scan-btn-outcome-yes" else TrainingVerdict.OK to "scan-btn-outcome-no"
                outcome += tr.t(locale, key)
                train(guild, b.targetUser, data.content, v)
                // "Scam" blocks only the domains that carried a domain signal (decoys such as twitter.com in the same
                // message stay unlisted). "Not scam" lists nothing: a domain is allowlisted only with `/scanner allow`.
                if (b.verb == ButtonVerb.YES) {
                    val blocked = blockDomains(cfg, data.riskyDomains)
                    if (blocked.isNotEmpty()) {
                        outcome += tr.t(locale, "scan-btn-outcome-blocked", mapOf("domains" to blocked.joinToString(", ")))
                    }
                } else {
                    undo(guild, b, presser, locale)?.let { outcome += it }
                    forgetFalsePositive(guild, b, message.timestampSecs)
                }
            }
            ButtonVerb.UNDO -> outcome += undo(guild, b, presser, locale) ?: tr.t(locale, "scan-btn-outcome-nothing-to-undo")
            ButtonVerb.ACT -> throw ModException("scan-btn-invalid")
        }
        val embed = message.embed ?: throw ModException("scan-btn-invalid")
        val (newEmbed, rows) = markHandled(tr, locale, embed, message.rows, presser.id, outcome.joinToString("; "))
        press.update(null, newEmbed, rows)

        // A confirmed log-only card: offer to delete the message and time the author out.
        if (b.verb == ButtonVerb.YES && b.action == ScanAction.LOG && data.messageId != null) {
            offer(press, locale, b, data, data.messageId)
        }
    }

    /** Sends the ephemeral "Delete & time out?" choice. */
    private suspend fun offer(press: ButtonPress, locale: Locale, b: CardButton, data: CardData, message: Long) {
        val text = tr.t(
            locale, "scan-btn-offer",
            mapOf("user" to "<@${uns(b.targetUser)}>", "link" to jumpLink(data.guildId, data.channelId, message)),
        )
        val id = b.copy(verb = ButtonVerb.ACT, action = ScanAction.TIMEOUT).toCustomId()
        press.followup(text, listOf(ComponentRow(listOf(button(id, tr.t(locale, "scan-card-btn-act"), ButtonStyle.DANGER)))))
    }

    private fun failed(locale: Locale, e: ModException): String {
        log.warn("scanner card action failed key={} error={}", e.key, e.message)
        val error = tr.t(locale, e.key, e.args)
        return tr.t(locale, "scan-btn-outcome-failed", mapOf("error" to error))
    }

    /** Lifts the card's timeout or ban; the outcome text, `null` when there was nothing to undo. */
    private suspend fun undo(guild: Long, b: CardButton, presser: Presser, locale: Locale): String? {
        if (b.action != ScanAction.TIMEOUT && b.action != ScanAction.BAN && b.action != ScanAction.HACKED) return null
        return try {
            when (lift(actionDeps, guild, b.targetUser, b.action, presser.id, presser.name)) {
                Lifted.TIMEOUT -> tr.t(locale, "scan-btn-outcome-lifted-timeout")
                Lifted.BAN -> tr.t(locale, "scan-btn-outcome-lifted-ban")
                Lifted.NOTHING -> null
            }
        } catch (e: ModException) {
            failed(locale, e)
        }
    }

    /**
     * "Not scam": deletes the scanner-made punishment row of the card (posted at [cardAt]), so a false positive does not
     * count as punishment history. Failures are logged.
     */
    private suspend fun forgetFalsePositive(guild: Long, b: CardButton, cardAt: Long) {
        val kind = recordedKind(b.action) ?: return
        try {
            val deleted = withContext(Dispatchers.IO) {
                deps.scanRepo.deleteScannerAction(guild, deps.gateway.botUserId, b.targetUser, kind, cardAt, CARD_ROW_WINDOW_SECS)
            }
            deps.scanner.forgetPunishments(guild, b.targetUser)
            log.info("scanner false positive removed from punishment history guild={} user={} action={} deleted={}", guild, b.targetUser, kind.asStr(), deleted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("could not remove scanner punishment row guild={}", guild, e)
        }
    }

    /** Stores the card text as an anonymised training example (the author's names are replaced too). Failures are logged. */
    private suspend fun train(guild: Long, target: Long, content: String, verdict: TrainingVerdict) {
        if (rustTrim(content).isEmpty()) return
        try {
            val names = knownNames(guild, target)
            val text = Anon.anonymize(content, names)
            withContext(Dispatchers.IO) { deps.scanRepo.insertTrainingExample(text, CATEGORY, verdict) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("could not store training example guild={}", guild, e)
        }
    }

    /** The target's username, display name and nickname (best effort). */
    private suspend fun knownNames(guild: Long, target: Long): List<String> {
        try {
            deps.gateway.member(guild, target)?.let { return it.names }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.debug("member lookup for anonymization failed: {}", e.toString())
        }
        return deps.gateway.userNames(target)
    }

    /** Puts the card's risky domains on the block list; returns the domains listed. */
    private suspend fun blockDomains(cfg: GuildScanConfig, risky: List<String>): List<String> {
        val guild = cfg.settings.guildId
        val listed = ArrayList<String>()
        for (domain in listableDomains(risky)) {
            try {
                withContext(Dispatchers.IO) { deps.scanRepo.setDomain(guild, domain, DomainList.BLOCK) }
                listed += domain
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("could not block a card domain guild={} error={}", guild, e.toString())
            }
        }
        if (listed.isNotEmpty()) {
            deps.scanner.invalidate(guild)
            log.info("card domains blocked guild={} listed={}", guild, listed.size)
        }
        return listed
    }
}
