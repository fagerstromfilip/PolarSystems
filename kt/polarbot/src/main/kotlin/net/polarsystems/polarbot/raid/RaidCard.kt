package net.polarsystems.polarbot.raid

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.moderation.EMBED_FIELD_MAX
import net.polarsystems.polarbot.moderation.LockReport
import net.polarsystems.polarbot.moderation.ServerLockResult
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.lockReply
import net.polarsystems.polarbot.scanner.ButtonStyle
import net.polarsystems.polarbot.scanner.Card
import net.polarsystems.polarbot.scanner.CardEmbed
import net.polarsystems.polarbot.scanner.ComponentRow
import net.polarsystems.polarbot.scanner.EmbedFieldData
import net.polarsystems.polarbot.scanner.button
import net.polarsystems.polarbot.scanner.disableButtons

/*
 * The raid alert card. Its buttons carry `raid:<verb>:<raid start time>`: a card of an earlier raid cannot end a later one,
 * and a card keeps working after a restart because the raid state is read from the database. The card holds no member
 * names or ids: only counts.
 */

/** Prefix of every raid button custom id; the interaction router dispatches on it. */
const val RAID_ID_PREFIX = "raid:"

enum class RaidVerb(val code: String) {
    END("end"),
    LOCK("lock"),
    DISMISS("dismiss"),
    ;

    companion object {
        fun parse(s: String): RaidVerb? = entries.firstOrNull { it.code == s }
    }
}

/** A parsed raid button. */
data class RaidButton(val verb: RaidVerb, val startedAt: Long) {
    fun toCustomId(): String = "$RAID_ID_PREFIX${verb.code}:$startedAt"

    companion object {
        fun parse(customId: String): RaidButton? {
            if (!customId.startsWith(RAID_ID_PREFIX) || customId.length > 100) return null
            val parts = customId.removePrefix(RAID_ID_PREFIX).split(':')
            if (parts.size != 2) return null
            val at = parts[1].takeIf { it.isNotEmpty() && it.length <= 18 && it.all { c -> c in '0'..'9' } }?.toLongOrNull() ?: return null
            return RaidButton(RaidVerb.parse(parts[0]) ?: return null, at)
        }
    }
}

/** Everything the alert card shows. [joins] is `null` for a raid mode switched on by hand ([manualBy]). */
data class RaidCardInput(
    val guildId: Long,
    val startedAt: Long,
    val joins: Int?,
    val windowSecs: Int,
    val manualBy: Long?,
    val lockAttempted: Boolean,
    val lock: ServerLockResult?,
    /** Pinged, the only mentions the card allows. */
    val pingRoles: List<Long> = emptyList(),
)

private const val RED = 0xE53935

/** Whether the server ended up locked: then the card offers to end raid mode, else to lock the server or dismiss. */
private fun isLocked(lock: ServerLockResult?) = lock != null && lock.locked + lock.alreadyLocked > 0

internal fun endRow(tr: Translator, loc: Locale, startedAt: Long) =
    ComponentRow(listOf(button(RaidButton(RaidVerb.END, startedAt).toCustomId(), tr.t(loc, "raid-card-btn-end"), ButtonStyle.SUCCESS)))

fun buildRaidCard(tr: Translator, loc: Locale, i: RaidCardInput): Card {
    fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(loc, key, args)
    val what = if (i.joins != null) {
        t("raid-card-joins", mapOf("joins" to i.joins.toLong(), "window" to i.windowSecs.toLong()))
    } else {
        t("raid-card-manual", mapOf("moderator" to "<@${i.manualBy}>"))
    }
    val lockText = when {
        i.lock != null -> lockReply(tr, loc, LockReport(true, null, i.lock.locked, i.lock.alreadyLocked, i.lock.noPermission, i.lock.failed, i.lock.skippedRoles)) +
            if (isLocked(i.lock)) "" else "\n" + t("raid-card-lock-retry")
        i.lockAttempted -> t("raid-card-lock-failed")
        else -> t("raid-card-lock-off")
    }
    val rows = if (isLocked(i.lock)) {
        listOf(endRow(tr, loc, i.startedAt))
    } else {
        listOf(
            ComponentRow(
                listOf(
                    button(RaidButton(RaidVerb.LOCK, i.startedAt).toCustomId(), t("raid-card-btn-lock"), ButtonStyle.DANGER),
                    button(RaidButton(RaidVerb.DISMISS, i.startedAt).toCustomId(), t("raid-card-btn-dismiss"), ButtonStyle.SECONDARY),
                ),
            ),
        )
    }
    val ping = i.pingRoles
    return Card(
        content = ping.takeIf { it.isNotEmpty() }?.joinToString(" ") { "<@&$it>" },
        embed = CardEmbed(
            title = t(if (i.joins != null) "raid-card-title-detected" else "raid-card-title-manual"),
            color = RED,
            fields = listOf(
                EmbedFieldData(t("raid-card-field-joins"), fitUtf16(what, EMBED_FIELD_MAX)),
                EmbedFieldData(t("raid-card-field-lock"), fitUtf16(lockText, EMBED_FIELD_MAX)),
                EmbedFieldData(t("raid-card-field-since"), "<t:${i.startedAt / 1000}:R>", true),
            ),
        ),
        rows = rows,
        mentionRoles = ping,
    )
}

/** The card after a press: [rows] (the next buttons, or all disabled) and a "Handled by <@mod>: outcome" field. */
internal fun handledCard(tr: Translator, loc: Locale, embed: CardEmbed, rows: List<ComponentRow>, moderator: Long, outcome: String): Pair<CardEmbed, List<ComponentRow>> {
    val text = tr.t(loc, "raid-card-handled", mapOf("moderator" to "<@$moderator>", "outcome" to outcome))
    val fields = if (embed.fields.size < 25) embed.fields + EmbedFieldData(tr.t(loc, "raid-card-field-handled"), fitUtf16(text, EMBED_FIELD_MAX)) else embed.fields
    return embed.copy(fields = fields) to rows
}

internal fun closedRows(rows: List<ComponentRow>) = disableButtons(rows)

/** No enabled `raid:` button is left. */
fun isRaidCardHandled(rows: List<ComponentRow>): Boolean =
    rows.none { r -> r.buttons.any { !it.disabled && it.customId?.startsWith(RAID_ID_PREFIX) == true } }

/** [customId]'s button is on the card and enabled. */
internal fun isEnabled(rows: List<ComponentRow>, customId: String): Boolean =
    rows.any { r -> r.buttons.any { !it.disabled && it.customId == customId } }

/** The moderation log entry for raid mode turned on or off: who ([by] `null`: PolarBot itself) and how many channels were locked or restored. */
fun raidModlogEmbed(tr: Translator, loc: Locale, on: Boolean, by: Long?, count: Int): net.dv8tion.jda.api.entities.MessageEmbed {
    fun t(key: String) = tr.t(loc, key)
    return net.dv8tion.jda.api.EmbedBuilder()
        .setTitle(t(if (on) "modlog-title-raid-on" else "modlog-title-raid-off"))
        .setColor(if (on) RED else 0x43A047)
        .addField(t("modlog-field-moderator"), by?.let { "<@$it>" } ?: t("raid-modlog-automatic"), true)
        .addField(t(if (on) "modlog-field-channels" else "modlog-field-channels-restored"), count.toString(), true)
        .setTimestamp(java.time.Instant.now())
        .build()
}
