package net.polarsystems.polarbot.community

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.entities.emoji.Emoji
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.RoleMenu
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.RoleInfo
import net.polarsystems.polarbot.moderation.fetchMemberRoleIds
import net.polarsystems.polarbot.moderation.fetchRoles
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.mapDiscord

private const val COLOUR = 0x4FA3D1
private const val UNKNOWN_MESSAGE = 10008

private val CUSTOM_EMOJI = Regex("^<a?:[A-Za-z0-9_]{2,32}:\\d{1,19}>$")
private val KEYCAP = Regex("^[0-9#*]\\uFE0F?\\u20E3$")

/** Whether [t] looks like one Unicode emoji (one grapheme, no letters, digits or ASCII text). Discord has the last word when the menu is posted. */
private fun looksLikeUnicodeEmoji(t: String): Boolean {
    if (t.isEmpty() || t.length > 16) return false
    if (KEYCAP.matches(t)) return true
    if (t.codePoints().anyMatch { Character.isLetterOrDigit(it) || Character.isWhitespace(it) || it < 0x80 }) return false
    val breaks = java.text.BreakIterator.getCharacterInstance()
    breaks.setText(t)
    var graphemes = 0
    while (breaks.next() != java.text.BreakIterator.DONE) graphemes++
    return graphemes == 1
}

/**
 * A user-given emoji as stored: one Unicode emoji or a custom emoji (`<:name:id>`, `<a:name:id>`). Anything else is `err-rolemenu-bad-emoji`.
 */
fun normalizeEmoji(text: String): String {
    val t = text.trim()
    if (CUSTOM_EMOJI.matches(t)) {
        return try {
            Emoji.fromFormatted(t).formatted
        } catch (e: IllegalArgumentException) {
            throw ModException("err-rolemenu-bad-emoji")
        }
    }
    if (!looksLikeUnicodeEmoji(t)) throw ModException("err-rolemenu-bad-emoji")
    return Emoji.fromUnicode(t).formatted
}

/** The embed of a menu: title, description, one line per role and a footer saying how the buttons work. */
fun menuEmbed(tr: Translator, menu: RoleMenu, loc: Locale = Locale.EN): MessageEmbed {
    val lines = menu.roles.joinToString("\n") { r -> (r.emoji?.let { "$it " } ?: "") + r.label }
    val body = buildString {
        menu.description?.let { append(it) }
        if (isNotEmpty()) append("\n\n")
        append(if (lines.isEmpty()) tr.t(loc, "rolemenu-empty") else lines)
    }
    return EmbedBuilder()
        .setTitle(fitUtf16(menu.title, MessageEmbed.TITLE_MAX_LENGTH))
        .setColor(COLOUR)
        .setDescription(fitUtf16(body, MessageEmbed.DESCRIPTION_MAX_LENGTH))
        .setFooter(tr.t(loc, "rolemenu-footer"))
        .build()
}

/** Buttons in one action row, and rows in one message (Discord's limits: 5 by 5 = 25, the most roles a menu holds). */
private const val BUTTONS_PER_ROW = 5
private const val BUTTON_LABEL_MAX = 80

/** The buttons of [menu], one per role in display order, five to a row; no components at all while it has no roles. */
fun menuComponents(menu: RoleMenu): List<ActionRow> =
    menu.roles.map { r ->
        val button = Button.secondary(roleMenuCustomId(menu.guild, r.role), fitUtf16(r.label, BUTTON_LABEL_MAX))
        r.emoji?.let { button.withEmoji(Emoji.fromFormatted(it)) } ?: button
    }.chunked(BUTTONS_PER_ROW).map { ActionRow.of(it) }

/** The JDA implementation: every call is mapped to a [ModException] like the moderation gateways do. */
class JdaCommunityGateway(private val jda: JDA, private val tr: Translator) : CommunityGateway {
    override val botUserId: Long get() = jda.selfUser.idLong

    override fun guildInfo(guild: Long): GuildInfo? = jda.getGuildById(guild)?.let { GuildInfo(it.name, it.memberCount) }

    override suspend fun rolesView(guild: Long, fresh: Boolean): RolesView? {
        if (fresh) {
            return mapDiscord {
                val roles = fetchRoles(jda, guild)
                val bot = fetchMemberRoleIds(jda, guild, botUserId) ?: emptyList()
                RolesView(bot, roles)
            }
        }
        val g = jda.getGuildById(guild) ?: return null
        val roles = g.roleCache.associate { it.idLong to RoleInfo(it.positionRaw.toLong(), it.permissionsRaw, it.isManaged) }
        return RolesView(g.selfMember.roles.map { it.idLong }, roles)
    }

    override suspend fun memberRoleIds(guild: Long, user: Long): List<Long>? = mapDiscord { fetchMemberRoleIds(jda, guild, user) }

    override suspend fun addRole(guild: Long, user: Long, role: Long, reason: String) = mapDiscord {
        val g = jda.getGuildById(guild) ?: throw ModException("err-role-missing")
        val r = g.getRoleById(role) ?: throw ModException("err-role-missing")
        g.addRoleToMember(UserSnowflake.fromId(user), r).reason(fitUtf16(reason, 512)).submit().await()
        Unit
    }

    override suspend fun removeRole(guild: Long, user: Long, role: Long, reason: String) = mapDiscord {
        val g = jda.getGuildById(guild) ?: throw ModException("err-role-missing")
        val r = g.getRoleById(role) ?: throw ModException("err-role-missing")
        g.removeRoleFromMember(UserSnowflake.fromId(user), r).reason(fitUtf16(reason, 512)).submit().await()
        Unit
    }

    private fun channel(channel: Long): GuildMessageChannel? = jda.getChannelById(GuildMessageChannel::class.java, channel)

    override suspend fun canPost(guild: Long, channel: Long): Boolean {
        val c = channel(channel) ?: return false
        if (c.guild.idLong != guild) return false
        return c.guild.selfMember.hasPermission(c, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)
    }

    override suspend fun postWelcome(channel: Long, text: String, mention: Long?) = mapDiscord {
        val c = channel(channel) ?: throw IllegalStateException("welcome channel $channel is not visible to the bot")
        val action = c.sendMessage(text).setAllowedMentions(emptyList())
        if (mention != null) action.mentionUsers(mention)
        action.submit().await()
        Unit
    }

    override suspend fun postMenu(channel: Long, menu: RoleMenu): Long = mapDiscord {
        val c = channel(channel) ?: throw IllegalStateException("channel $channel is not visible to the bot")
        val message = MessageCreateBuilder()
            .setEmbeds(menuEmbed(tr, menu))
            .setComponents(menuComponents(menu))
            .setAllowedMentions(emptyList())
            .build()
        c.sendMessage(message).submit().await().idLong
    }

    override suspend fun editMenu(menu: RoleMenu): Boolean = mapDiscord {
        val c = channel(menu.channel) ?: return@mapDiscord false
        val edit = MessageEditBuilder()
            .setEmbeds(menuEmbed(tr, menu))
            .setComponents(menuComponents(menu))
            .setAllowedMentions(emptyList())
            .build()
        try {
            c.editMessageById(menu.message, edit).submit().await()
            true
        } catch (e: ErrorResponseException) {
            if (e.errorCode == UNKNOWN_MESSAGE) false else throw e
        }
    }
}
