package net.polarsystems.polarbot.raid

import kotlinx.coroutines.CancellationException
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.moderation.LockReport
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.callerLevelFor
import net.polarsystems.polarbot.moderation.lockReply
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.scanner.ButtonPress
import net.polarsystems.polarbot.scanner.ScanGateway
import net.polarsystems.polarbot.scanner.ScannerService
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.raid.RaidButtons")

/** Level needed to press a raid card button. */
private val REQUIRED_LEVEL = Level.MOD

/**
 * Handles `raid:` button presses, the way the scanner's `scan:` cards are handled: acknowledge within 3 s, then check that
 * the card is the bot's, belongs to this server and is pressed by a Mod or above (roles read raw from Discord), then act.
 * A card is single use: the press claims it (one at a time, [ScannerService.claimCard]), re-reads its buttons from Discord,
 * and afterwards the card is closed and remembered as handled ([ScannerService.markHandled]), so a second or racing press
 * gets "already handled". Errors go to the presser as ephemeral follow-ups.
 *
 Lock server locks and swaps the
 * card's buttons for End raid mode.
 */
class RaidButtons(
    private val raid: RaidService,
    private val scanner: ScannerService,
    private val gateway: ScanGateway,
    private val roles: RolesRepo,
    private val tr: Translator,
) {
    /** Handles one press; never throws except for cancellation. */
    suspend fun handle(press: ButtonPress) {
        val button = RaidButton.parse(press.customId)
        if (!press.acknowledge()) return
        try {
            run(press, button)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val mod = e as? ModException ?: ModException.Db(e)
            if (mod is ModException.Discord || mod is ModException.Db) {
                log.error("raid button failed guild={}", press.guildId, e)
            } else {
                log.info("raid button rejected guild={} user={} key={}", press.guildId, press.presser?.id, mod.key)
            }
            press.followup(tr.t(Locale.fromDiscordOrDefault(press.guildLocale), mod.key, mod.args))
        }
    }

    private suspend fun run(press: ButtonPress, button: RaidButton?) {
        val guild = press.guildId ?: throw ModException("err-guild-only")
        val presser0 = press.presser ?: throw ModException("err-guild-only")
        val b = button ?: throw ModException("scan-btn-invalid")
        val message = press.message ?: throw ModException("scan-btn-invalid")
        val locale = Locale.fromDiscordOrDefault(press.guildLocale)
        // The presser's roles as Discord reports them now (raw ids); JDA's copy drops roles it has not cached.
        val rawRoles = try {
            gateway.memberRoleIds(guild, presser0.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.debug("could not read the presser's roles; using the cached ones: {}", e.toString())
            null
        }
        val presser = if (rawRoles != null) presser0.copy(roles = rawRoles) else presser0
        val (level, _) = callerLevelFor(roles, guild, presser.permissions, presser.roles)
        if (message.authorId != gateway.botUserId) throw ModException("scan-btn-invalid")
        if (message.guildId != guild) throw ModException(if (message.guildId == null) "scan-btn-invalid" else "scan-btn-wrong-guild")
        if (level < REQUIRED_LEVEL) throw ModException.InsufficientLevel(REQUIRED_LEVEL)
        val embed = message.embed ?: throw ModException("scan-btn-invalid")
        if (isRaidCardHandled(message.rows) || !isEnabled(message.rows, press.customId)) throw ModException("scan-btn-already-handled")

        (scanner.claimCard(message.id) ?: throw ModException("scan-btn-already-handled")).use {
            if (scanner.wasHandled(message.id)) throw ModException("scan-btn-already-handled")
            val fresh = try {
                gateway.cardComponents(message.channelId, message.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (fresh == null) log.warn("could not fetch the raid card; using the snapshot") else if (!isEnabled(fresh, press.customId)) throw ModException("scan-btn-already-handled")

            val by = RaidActor(presser.id, presser.name)
            when (b.verb) {
                RaidVerb.END -> {
                    val r = raid.end(guild, by, b.startedAt)
                    val (e2, rows) = handledCard(tr, locale, embed, closedRows(message.rows), presser.id, endOutcome(tr, locale, r))
                    press.update(null, e2, rows)
                }
                RaidVerb.DISMISS -> {
                    // Raid mode was never started by the alert, so there is nothing to end: only the card is closed.
                    val (e2, rows) = handledCard(tr, locale, embed, closedRows(message.rows), presser.id, tr.t(locale, "raid-outcome-dismissed"))
                    press.update(null, e2, rows)
                }
                RaidVerb.LOCK -> {
                    val r = raid.lockNow(guild, by)
                    val outcome = r.lock?.let {
                        tr.t(locale, "raid-outcome-locked", mapOf("summary" to lockReply(tr, locale, LockReport(true, null, it.locked, it.alreadyLocked, it.noPermission, it.failed, it.skippedRoles)).replace('\n', ' ')))
                    } ?: tr.t(locale, "raid-card-lock-failed")
                    val locked = r.lock != null && r.lock.locked + r.lock.alreadyLocked > 0
                    // Locked: raid mode is on and the card offers End raid mode. Not locked: it keeps Lock server and Dismiss for another try.
                    val rows = if (locked) listOf(endRow(tr, locale, r.startedAt)) else message.rows
                    val (e2, rows2) = handledCard(tr, locale, embed, rows, presser.id, outcome)
                    press.update(null, e2, rows2)
                    // The card stays usable, so it is not remembered as handled: only a finished one is.
                    return@use
                }
            }
            // Even if the message edit failed silently, a replay of this press is refused.
            scanner.markHandled(message.id)
        }
    }
}

/** The outcome line of ending raid mode (the card's "Handled" field and the `/raid off` reply). */
fun endOutcome(tr: Translator, loc: Locale, r: RaidEndReport): String = when {
    r.stale || !r.ended -> tr.t(loc, "raid-outcome-stale")
    r.partial > 0 -> tr.t(loc, "raid-outcome-ended-partial", mapOf("n" to r.partial.toLong()))
    r.unlocked > 0 -> tr.t(loc, "raid-outcome-ended-unlocked", mapOf("n" to r.unlocked.toLong()))
    else -> tr.t(loc, "raid-outcome-ended")
}
