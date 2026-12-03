package net.polarsystems.polarbot.moderation

import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.ModAction
import net.polarsystems.polarbot.db.ModActionKind
import java.time.Instant

private const val RED = 0xE53935
private const val ORANGE = 0xFB8C00
private const val YELLOW = 0xFDD835
private const val GREEN = 0x43A047

private fun colour(kind: ModActionKind): Int = when (kind) {
    ModActionKind.BAN -> RED
    ModActionKind.KICK, ModActionKind.TIMEOUT -> ORANGE
    ModActionKind.WARN -> YELLOW
    ModActionKind.UNBAN, ModActionKind.UNTIMEOUT -> GREEN
}

/** Fluent key of the embed title: `modlog-title-<kind>`. */
fun modlogTitleKey(kind: ModActionKind): String = "modlog-title-${kind.asStr()}"

/**
 * Title `modlog-title-<kind>`; fields target `<@id>`, moderator, reason (<= 1024), duration (only with one); timestamp
 * `createdAt`; colour red ban, orange kick/timeout, yellow warn, green un* (Rust `mod_action_embed`).
 */
fun modActionEmbed(a: ModAction, loc: Locale, tr: Translator): MessageEmbed {
    fun t(key: String) = tr.t(loc, key)
    val reason = a.reason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }
        ?.let { fitUtf16(truncateChars(it, EMBED_FIELD_MAX), EMBED_FIELD_MAX) } // JDA counts UTF-16 units, Rust code points
        ?: t("modlog-no-reason")
    val b = EmbedBuilder()
        .setTitle(t(modlogTitleKey(a.kind)))
        .setColor(colour(a.kind))
        .addField(t("modlog-field-target"), "<@${a.target}>", true)
        .addField(t("modlog-field-moderator"), "<@${a.moderator}>", true)
        .addField(t("modlog-field-reason"), reason, false)
    a.duration?.let { b.addField(t("modlog-field-duration"), formatDuration(it, loc, tr), true) }
    try {
        b.setTimestamp(Instant.ofEpochSecond(a.createdAt))
    } catch (_: java.time.DateTimeException) {
        // Out of range: no timestamp (Rust `Timestamp::from_secs` error).
    }
    return b.build()
}
