package net.polarsystems.polarbot.game

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.polarsystems.polarbot.permissions.Level
import net.dv8tion.jda.api.entities.IPermissionHolder
import net.dv8tion.jda.api.entities.channel.concrete.Category
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.restaction.ChannelAction
import net.polarsystems.polarbot.db.GameChannels
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16

class JdaGameGateway(private val jda: JDA, private val levelOf: (Member) -> Level = { Level.USER }) : GameGateway {
    override suspend fun ranks(guild: Long, user: Long): List<String> {
        val member = try { jda.getGuildById(guild)?.retrieveMemberById(user)?.submit()?.await() } catch (e: ErrorResponseException) { null } ?: return emptyList()
        return when (levelOf(member)) { Level.OWNER, Level.ADMIN -> listOf(RANK_ADMIN); Level.MOD -> listOf(RANK_MODERATOR); Level.USER -> emptyList() }
    }

    private fun guild(id: Long): Guild = jda.getGuildById(id) ?: throw ModException("err-guild-only")

    private fun <T : net.dv8tion.jda.api.entities.channel.attribute.IPermissionContainer> ChannelAction<T>.with(guild: Guild, ow: List<Overwrite>): ChannelAction<T> {
        var a = this
        for (o in ow) holder(guild, o)?.let { a = a.addPermissionOverride(it, o.allow, o.deny) }
        return a
    }

    private fun holder(guild: Guild, o: Overwrite): IPermissionHolder? = if (o.role) guild.getRoleById(o.id) else guild.selfMember.takeIf { it.idLong == o.id }

    override suspend fun ensure(guild: Long, title: String, existing: GameChannels, siblings: List<GameChannels>, mods: List<Long>, admins: List<Long>): GameChannels {
        val g = guild(guild)
        val me = g.selfMember
        if (!me.hasPermission(Permission.MANAGE_CHANNEL, Permission.MANAGE_ROLES, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY, Permission.MANAGE_WEBHOOKS)) throw ModException("err-game-bot-permissions")
        val modRoles = mods.filter { g.getRoleById(it) != null }
        val adminRoles = admins.filter { g.getRoleById(it) != null }
        fun ows(kind: ChannelKind) = overwrites(kind, existing.public, g.publicRole.idLong, me.idLong, modRoles, adminRoles)

        // Reuse only what the setup itself stored (by id): a community's own category or channel with the same name is never adopted,
        // so `/server remove delete-channels` can never delete one either. A lost database row makes a fresh set.
        val built = try {
            val ownCategories = (listOf(existing) + siblings).mapNotNull { it.category }
            val picked = pickShared(ownCategories, title) { g.getCategoryById(it)?.name }
            val category: Category = picked.first?.let { g.getCategoryById(it) }?.also { if (picked.second) it.manager.setName(title).submit().await() }
                ?: g.createCategory(title).addPermissionOverride(me, setOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MANAGE_CHANNEL), emptySet()).submit().await()

            suspend fun channel(id: Long?, kind: ChannelKind, name: String): TextChannel {
                val found = id?.let { g.getTextChannelById(it) }
                if (found != null) {
                    if (found.name != name) found.manager.setName(name).submit().await()
                    if (found.parentCategoryIdLong != category.idLong) found.manager.setParent(category).submit().await()
                    val wanted = ows(kind)
                    // Replace, don't merge: an overwrite that is not in the set (an old Mod role, a member someone added) is removed.
                    for (stale in found.permissionOverrides.filter { po -> wanted.none { it.id == po.idLong } }) stale.delete().submit().await()
                    for (o in wanted) holder(g, o)?.let { found.upsertPermissionOverride(it).setAllowed(o.allow).setDenied(o.deny).submit().await() }
                    return found
                }
                return category.createTextChannel(name).with(g, ows(kind)).submit().await()
            }
            val sid = existing.game.lowercase().filter { it.isLetterOrDigit() || it == '-' }
            // `#status` is shared: one that lives in the category already (any sibling's) is used; else this server's old own one moves in.
            val shared = (listOf(existing) + siblings).mapNotNull { it.status }.firstOrNull { g.getTextChannelById(it)?.parentCategoryIdLong == category.idLong }
            existing.copy(
                category = category.idLong,
                console = channel(existing.console, ChannelKind.CONSOLE, "console-$sid").idLong,
                logs = channel(existing.logs, ChannelKind.LOGS, "logs-$sid").idLong,
                chat = channel(existing.chat, ChannelKind.CHAT, "chat-$sid").idLong,
                status = channel(shared ?: existing.status, ChannelKind.STATUS, "status").idLong,
            )
        } catch (e: ErrorResponseException) { throw ModException("err-game-bot-permissions") }
        // A webhook problem (no Manage Webhooks in that channel, a hiccup) must not fail the setup nor drop a good stored id: chat then goes by the bot.
        return built.copy(chatWebhook = try { webhook(g, built.chat!!, existing.chatWebhook) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { existing.chatWebhook })
    }

    private val webhooks = java.util.concurrent.ConcurrentHashMap<Long, net.dv8tion.jda.api.entities.Webhook>()

    /** The bot's own webhook in [channel]: the stored one if it still exists, else a new one (a deleted webhook is re-created on the next setup). */
    private suspend fun webhook(g: Guild, channel: Long, stored: Long?): Long? {
        val ch = g.getTextChannelById(channel) ?: return null
        val mine = ch.retrieveWebhooks().submit().await().filter { it.token != null && (it.owner?.idLong == g.selfMember.idLong || it.idLong == stored) } // a token only for the ones this bot made
        val found = mine.firstOrNull { it.idLong == stored } ?: mine.firstOrNull()
        val wh = found ?: ch.createWebhook("PolarBot game chat").submit().await()
        webhooks[wh.idLong] = wh
        return wh.idLong
    }

    override suspend fun chat(channel: Long, webhook: Long?, name: String, avatarUrl: String?, text: String): Boolean {
        val id = webhook ?: return false
        return try {
            val wh = webhooks[id] ?: jda.retrieveWebhookById(id).submit().await().also { webhooks[id] = it }
            if (wh.token == null || wh.channel.idLong != channel) return false
            val m = wh.sendMessage(fitUtf16(text, 2000)).setUsername(name).setAllowedMentions(emptyList()).setSuppressEmbeds(true)
            (if (avatarUrl != null) m.setAvatarUrl(avatarUrl) else m).submit().await()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            webhooks.remove(id) // deleted or not usable: the bot posts it, `/server setup` makes a new webhook
            false
        }
    }

    override suspend fun post(channel: Long, text: String): Long? {
        val ch = jda.getTextChannelById(channel) ?: return null
        return try {
            ch.sendMessage(fitUtf16(text, 2000)).setAllowedMentions(emptyList()).setSuppressEmbeds(true).submit().await().idLong
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { // no permission, channel gone, rate limit: the relay goes on without this message
            null
        }
    }

    private fun build(e: Embed): Pair<net.dv8tion.jda.api.entities.MessageEmbed, List<net.dv8tion.jda.api.utils.FileUpload>> {
        val b = net.dv8tion.jda.api.EmbedBuilder().setTitle(fitUtf16(e.title.ifBlank { "-" }, 256)).setColor(e.color)
        val files = mutableListOf<net.dv8tion.jda.api.utils.FileUpload>()
        e.description?.takeIf { it.isNotBlank() }?.let { b.setDescription(fitUtf16(it, 2000)) }
        if (e.icon != null) { files += net.dv8tion.jda.api.utils.FileUpload.fromData(e.icon, "icon.png"); b.setThumbnail("attachment://icon.png") } else e.thumbnail?.let { b.setThumbnail(it) }
        if (e.chart != null) { files += net.dv8tion.jda.api.utils.FileUpload.fromData(e.chart, "chart.png"); b.setImage("attachment://chart.png") }
        for ((k, v) in e.fields.take(10)) b.addField(fitUtf16(k.ifBlank { "-" }, 256), fitUtf16(v.ifBlank { "-" }, 1000), true)
        e.footer?.takeIf { it.isNotBlank() }?.let { b.setFooter(fitUtf16(it, 200)) }
        return b.build() to files
    }

    override suspend fun embed(channel: Long, e: Embed): Long? {
        val ch = jda.getTextChannelById(channel) ?: return null
        return try {
            val (embed, files) = build(e)
            ch.sendMessageEmbeds(embed).setFiles(files).setAllowedMentions(emptyList()).submit().await().idLong
        } catch (x: kotlinx.coroutines.CancellationException) {
            throw x
        } catch (x: Exception) {
            null
        }
    }

    override suspend fun editEmbed(channel: Long, message: Long, e: Embed): Boolean {
        val ch = jda.getTextChannelById(channel) ?: return false
        return try {
            val (embed, files) = build(e)
            // Replacing the attachments too: the old chart is dropped, the new one shown. The text of an old status message is cleared.
            ch.editMessageById(message, net.dv8tion.jda.api.utils.messages.MessageEditBuilder().setContent("").setEmbeds(embed).setAttachments(files).build()).setAllowedMentions(emptyList()).submit().await()
            true
        } catch (x: kotlinx.coroutines.CancellationException) {
            throw x
        } catch (x: ErrorResponseException) {
            // Only a message that is really gone is posted again; a hiccup or a missing permission must not fill the channel with copies.
            x.errorResponse != net.dv8tion.jda.api.requests.ErrorResponse.UNKNOWN_MESSAGE && x.errorResponse != net.dv8tion.jda.api.requests.ErrorResponse.UNKNOWN_CHANNEL
        } catch (x: Exception) {
            true
        }
    }

    override suspend fun cleanStatus(channel: Long, keep: Set<Long>) {
        val ch = jda.getTextChannelById(channel) ?: return
        try {
            val mine = ch.history.retrievePast(100).submit().await().filter { it.author.idLong == jda.selfUser.idLong && it.idLong !in keep }
            for (m in mine) try { m.delete().submit().await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { } // no history permission: the strays stay
    }

    override suspend fun file(channel: Long, name: String, bytes: ByteArray, text: String): Boolean {
        val ch = jda.getTextChannelById(channel) ?: return false
        return try {
            ch.sendMessage(fitUtf16(text, 2000)).addFiles(net.dv8tion.jda.api.utils.FileUpload.fromData(bytes, name)).setAllowedMentions(emptyList()).submit().await()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun delete(guild: Long, ids: List<Long>) {
        val g = guild(guild)
        // Only this guild's channels, the ones the setup stored; children come before the category. One that is already gone or can't be deleted doesn't stop the rest.
        for (id in ids) try { g.getGuildChannelById(id)?.delete()?.submit()?.await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { }
    }
}

/**
 * Which of the stored [candidates] (ids, this server's own first) is the shared channel called [wanted]: the first whose current name
 * ([nameOf], `null` when it no longer exists) is [wanted]; else the first one that still exists, which then is to be renamed (second
 * value true: the old layout had one per server, the first becomes the shared one); else none.
 */
internal fun pickShared(candidates: List<Long>, wanted: String, nameOf: (Long) -> String?): Pair<Long?, Boolean> {
    candidates.firstOrNull { nameOf(it).equals(wanted, ignoreCase = true) }?.let { return it to false }
    return candidates.firstOrNull { nameOf(it) != null }.let { it to (it != null) }
}
