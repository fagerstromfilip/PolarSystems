package net.polarsystems.polarbot.tickets

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.community.SimplePress
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.TICKET_REASON_MAX_CHARS
import net.polarsystems.polarbot.db.Ticket
import net.polarsystems.polarbot.db.TicketOpen
import net.polarsystems.polarbot.db.TicketStatus
import net.polarsystems.polarbot.db.TicketsRepo
import net.polarsystems.polarbot.db.effectiveLogLevel
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.logging.isModActionLogged
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.truncateChars
import net.polarsystems.polarbot.permissions.PingRoles
import org.slf4j.LoggerFactory
import java.text.Normalizer
import java.time.Instant

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.tickets.Tickets")

/** Prefix of the ticket panel button's custom id (`ticket:open:<guild id>`); the interaction router in `Bot` dispatches on it. */
const val TICKET_ID_PREFIX = "ticket:"

private const val OPEN_VERB = "open"

/** The panel button's custom id: it carries the guild, so a panel copied into another guild is refused. */
fun ticketOpenCustomId(guild: Long): String = "$TICKET_ID_PREFIX$OPEN_VERB:$guild"

/** The guild id in a panel button's custom id; `null` for anything that is not exactly `ticket:open:<positive decimal>`. */
fun parseTicketOpenCustomId(customId: String): Long? {
    val parts = customId.split(':')
    if (parts.size != 3 || parts[0] + ":" != TICKET_ID_PREFIX || parts[1] != OPEN_VERB) return null
    val digits = parts[2]
    if (digits.isEmpty() || digits.length > 19 || digits.startsWith('0') || !digits.all { it in '0'..'9' }) return null
    return digits.toLongOrNull()
}

private val COMBINING_MARKS = Regex("\\p{M}+")
private const val THREAD_NAME_MAX = 100
private const val NAME_PART_MAX = 80

/**
 * The thread name `ticket-<username>`: the username lowercased, accents dropped, everything but letters, digits and `_` turned into `-`
 * (runs collapsed, ends trimmed), at most 80 characters. A name with nothing left uses the user id, so every name is plain ASCII.
 */
fun ticketThreadName(username: String, userId: Long): String {
    val folded = Normalizer.normalize(username, Normalizer.Form.NFKD).replace(COMBINING_MARKS, "").lowercase(java.util.Locale.ROOT)
    val slug = buildString {
        for (c in folded) {
            val ok = c in 'a'..'z' || c in '0'..'9' || c == '_'
            if (ok) append(c) else if (isNotEmpty() && last() != '-') append('-')
        }
    }.trim('-').take(NAME_PART_MAX).trim('-')
    return ("ticket-" + slug.ifEmpty { java.lang.Long.toUnsignedString(userId) }).take(THREAD_NAME_MAX)
}

/** The link to a thread. */
fun threadLink(guild: Long, thread: Long) = "https://discord.com/channels/$guild/$thread"

/** What the bot needs in the panel channel: post the panel, make private threads, write in them and archive/lock them. */
val TICKET_PERMISSIONS: List<Permission> = listOf(
    Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.CREATE_PRIVATE_THREADS, Permission.MESSAGE_SEND_IN_THREADS, Permission.MANAGE_THREADS,
)

/**
 * Every Discord call tickets make. [JdaTicketGateway] is the real one; tests use a fake. Implementations throw
 * [ModException] (already mapped); cancellation is not mapped.
 */
interface TicketGateway {
    val botUserId: Long

    /** The bot's raw permission bits in [channel] of [guild]; `null` when it is not a text channel of that guild the bot can see. */
    suspend fun botPermissions(guild: Long, channel: Long): Long?

    /** Posts the panel (text and one button with [buttonLabel] and [customId]) in [channel]; no mention pings. Returns the message id. */
    suspend fun postPanel(channel: Long, text: String, buttonLabel: String, customId: String): Long

    /**
     * Makes a private thread [name] in [channel], adds [opener] and posts [text] in it. Mentions in [text] are rendered but only the
     * roles in [pingRoles] are notified. A thread that cannot be completed is deleted again. Returns the thread id.
     */
    suspend fun createTicketThread(guild: Long, channel: Long, name: String, opener: Long, text: String, pingRoles: List<Long>): Long

    suspend fun deleteThread(guild: Long, thread: Long)

    /** Whether Discord says [thread] no longer exists (deleted while the bot was offline); `false` when it exists or this cannot be told. */
    suspend fun threadGone(guild: Long, thread: Long): Boolean

    /**
     * The non-cached members holding any of [roles] in [guild] (bots flagged); Discord does not add a mentioned role's members to a
     * private thread, so the service adds them itself. Throws on failure or when it takes longer than the lookup timeout.
     */
    suspend fun roleMembers(guild: Long, roles: List<Long>): List<RoleMember>

    /** Adds [user] to the just made [thread] over REST, without needing the thread in a cache. */
    suspend fun addThreadMember(guild: Long, thread: Long, user: Long)

    /** Adds [user] to [thread]. */
    suspend fun addMember(guild: Long, thread: Long, user: Long)

    /** Posts [text] (no pings) in [thread], then archives and locks it. */
    suspend fun closeThread(guild: Long, thread: Long, text: String)

    suspend fun postModlog(channel: Long, embed: MessageEmbed)
}

/** A member found by [TicketGateway.roleMembers]. */
data class RoleMember(val id: Long, val bot: Boolean)

/** At most this many staff members are added to one new ticket thread. */
const val TICKET_STAFF_CAP = 50

private const val RED = 0xE53935
private const val GREEN = 0x43A047

/**
 * The moderation log entry of a ticket being opened or closed: who, the thread and (for a close) who closed it and why. Never any
 * message content. [closer] `null` on a close: the thread was deleted.
 */
fun ticketModlogEmbed(tr: Translator, loc: Locale, guild: Long, ticket: Ticket, closer: Long?, reason: String?, opened: Boolean, deleted: Boolean = false): MessageEmbed {
    fun t(key: String) = tr.t(loc, key)
    val b = EmbedBuilder()
        .setTitle(t(if (opened) "modlog-title-ticket-open" else "modlog-title-ticket-close"))
        .setColor(if (opened) GREEN else RED)
        .addField(t("modlog-field-target"), "<@${ticket.opener}>", true)
    if (!opened) b.addField(t("modlog-field-ticket-closed-by"), closer?.let { "<@$it>" } ?: t("modlog-ticket-deleted"), true)
    if (!deleted) b.addField(t("modlog-field-ticket"), threadLink(guild, ticket.thread), false)
    val r = reason?.trim()?.takeIf { it.isNotEmpty() }
    if (!opened && r != null) b.addField(t("modlog-field-reason"), fitUtf16(r, 1024), false)
    b.setTimestamp(Instant.now())
    return b.build()
}

/**
 * Tickets (decision T1). A panel in a channel has an "Open a ticket" button; a press makes a private thread `ticket-<username>` in that
 * channel, adds the member and pings the mod role (the scanner's `/scanner mod-role`) once; the only mention that ever notifies.
 * At most one open ticket per member and server: a second press is refused with a link to the open one. The opener or a Mod closes it
 * (`/ticket close`): the thread is archived and locked and the close recorded; a Mod adds people with `/ticket add`. A thread deleted by
 * hand closes its ticket. Opening and closing are logged in the moderation log without any message content. The bot needs Create Private
 * Threads, Manage Threads and Send Messages in Threads in the panel channel (checked, with the missing ones named).
 */
class TicketService(
    private val repo: TicketsRepo,
    private val guilds: GuildsRepo,
    private val pingRoles: PingRoles,
    private val gateway: TicketGateway,
    private val tr: Translator,
    private val now: () -> Long = ::nowUnix,
) {
    /** One lock per (guild, member) stripe: two presses of one member never create two threads. */
    private val stripes = Array(64) { Mutex() }

    private fun stripe(guild: Long, user: Long): Mutex = stripes[Math.floorMod(java.util.Objects.hash(guild, user), stripes.size)]

    private suspend fun <T> io(block: () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModException.Db(e)
    }

    /** Refuses a channel the bot lacks permissions in, naming them. */
    private suspend fun requireBotPermissions(guild: Long, channel: Long) {
        val bits = gateway.botPermissions(guild, channel) ?: throw ModException("err-ticket-channel-no-access")
        val admin = bits and Permission.ADMINISTRATOR.rawValue != 0L
        val missing = TICKET_PERMISSIONS.filter { !admin && bits and it.rawValue == 0L }
        if (missing.isNotEmpty()) throw ModException("err-ticket-bot-permissions", mapOf("missing" to missing.joinToString(", ") { it.getName() }))
    }

    /** `/ticket panel`: posts the panel in [channel]; returns the reply text. */
    suspend fun panel(guild: Long, channel: Long, loc: Locale = Locale.EN): String {
        requireBotPermissions(guild, channel)
        val message = gateway.postPanel(channel, tr.t(loc, "ticket-panel-text"), tr.t(loc, "ticket-panel-button"), ticketOpenCustomId(guild))
        log.info("ticket panel posted guild={} channel={} message={}", guild, channel, message)
        val modRoles = pingRoles.pingRoles(guild)
        val link = "https://discord.com/channels/$guild/$channel/$message"
        val done = tr.t(loc, "ticket-panel-done", mapOf("link" to link))
        return if (modRoles.isEmpty()) done + "\n" + tr.t(loc, "ticket-panel-no-mod-role") else done
    }

    /** Handles one press of a panel button; never throws except for cancellation. Errors go to the member as an ephemeral follow-up. */
    suspend fun handlePress(press: SimplePress) {
        if (!press.acknowledge()) return
        try {
            press.followup(open(press))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val mod = e as? ModException ?: ModException.Db(e)
            if (mod is ModException.Discord || mod is ModException.Db) {
                log.error("ticket open failed guild={}", press.guildId, e)
            } else {
                log.info("ticket open rejected guild={} user={} key={}", press.guildId, press.userId, mod.key)
            }
            try {
                press.followup(tr.t(Locale.EN, mod.key, mod.args))
            } catch (e2: CancellationException) {
                throw e2
            } catch (e2: Exception) {
                log.warn("could not answer a ticket press: {}", e2.toString())
            }
        }
    }

    private suspend fun open(press: SimplePress): String {
        val guild = press.guildId ?: throw ModException("err-guild-only")
        val user = press.userId ?: throw ModException("err-guild-only")
        val idGuild = parseTicketOpenCustomId(press.customId) ?: throw ModException("err-ticket-invalid")
        if (idGuild != guild) throw ModException("err-ticket-wrong-guild")
        if (press.messageAuthorId != gateway.botUserId) throw ModException("err-ticket-invalid")
        return stripe(guild, user).withLock {
            val existing = io { repo.openFor(guild, user) }
            if (existing != null) {
                // A thread deleted while the bot was offline never produced a delete event: close that ticket and go on.
                if (!gateway.threadGone(guild, existing.thread)) throw alreadyOpen(guild, existing.thread)
                onThreadDeleted(guild, existing.thread)
            }
            requireBotPermissions(guild, press.channelId)
            val modRoles = pingRoles.pingRoles(guild)
            val opening = openingText(user, modRoles)
            val thread = gateway.createTicketThread(guild, press.channelId, ticketThreadName(press.userName, user), user, opening, modRoles)
            val result = try {
                io { repo.open(guild, press.channelId, thread, user, now()) }
            } catch (e: Throwable) {
                deleteQuietly(guild, thread)
                throw e
            }
            if (result is TicketOpen.AlreadyOpen) {
                deleteQuietly(guild, thread)
                throw alreadyOpen(guild, result.thread)
            }
            log.info("ticket opened guild={} thread={}", guild, thread)
            addStaff(guild, thread, user, modRoles)
            val ticket = Ticket(
                (result as TicketOpen.Opened).id, guild, press.channelId, thread, user, TicketStatus.OPEN, now(), null, null,
            )
            modlog(guild, ticketModlogEmbed(tr, Locale.EN, guild, ticket, null, null, opened = true))
            tr.t(Locale.EN, "ticket-opened", mapOf("link" to threadLink(guild, thread)))
        }
    }

    /** Adds the people holding [modRoles] to the new [thread] (the mention alone does not); every failure is logged, never thrown. */
    private suspend fun addStaff(guild: Long, thread: Long, opener: Long, modRoles: List<Long>) {
        if (modRoles.isEmpty()) return
        val ids = try {
            gateway.roleMembers(guild, modRoles).filter { !it.bot && it.id != opener && it.id != gateway.botUserId }.map { it.id }.distinct()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("could not look up the staff of a new ticket guild={} thread={} error={}", guild, thread, e.toString())
            return
        }
        if (ids.size > TICKET_STAFF_CAP) log.warn("more staff than fit in a ticket thread, adding {} of {} guild={} thread={}", TICKET_STAFF_CAP, ids.size, guild, thread)
        var failed = 0
        for (id in ids.take(TICKET_STAFF_CAP)) {
            try {
                gateway.addThreadMember(guild, thread, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failed++ == 0) log.warn("could not add a staff member to a ticket thread guild={} thread={} error={}", guild, thread, e.toString())
            }
        }
        if (failed > 1) log.warn("could not add {} staff members to a ticket thread guild={} thread={}", failed, guild, thread)
    }

    private fun alreadyOpen(guild: Long, thread: Long) = ModException("err-ticket-already-open", mapOf("link" to threadLink(guild, thread)))

    private fun openingText(user: Long, modRoles: List<Long>): String {
        val head = if (modRoles.isNotEmpty()) {
            tr.t(Locale.EN, "ticket-open-message", mapOf("user" to "<@$user>", "mods" to modRoles.joinToString(" ") { "<@&$it>" }))
        } else {
            tr.t(Locale.EN, "ticket-open-message-no-mods", mapOf("user" to "<@$user>"))
        }
        return head + "\n" + tr.t(Locale.EN, "ticket-open-hint")
    }

    private suspend fun deleteQuietly(guild: Long, thread: Long) {
        try {
            gateway.deleteThread(guild, thread)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("could not delete an unused ticket thread guild={} thread={} error={}", guild, thread, e.toString())
        }
    }

    /**
     * `/ticket close` in [thread]: [closer] must be the opener or a Mod ([closerIsMod]). The close is recorded first, then [reply] is
     * called with the answer (an archived thread may refuse further replies), then the thread gets a closing line and is archived and locked.
     */
    suspend fun close(guild: Long, thread: Long, closer: Long, closerIsMod: Boolean, reason: String?, reply: suspend (String) -> Unit, loc: Locale = Locale.EN) {
        val r = reason?.trim()?.takeIf { it.isNotEmpty() }
        if (r != null && r.codePointCount(0, r.length) > TICKET_REASON_MAX_CHARS) throw ModException("err-ticket-reason-length")
        val ticket = io { repo.byThread(guild, thread) } ?: throw ModException("err-ticket-not-ticket")
        if (ticket.status != TicketStatus.OPEN) throw ModException("err-ticket-already-closed")
        if (closer != ticket.opener && !closerIsMod) throw ModException("err-ticket-close-denied")
        val closed = io { repo.close(guild, thread, r, now()) } ?: throw ModException("err-ticket-already-closed")
        log.info("ticket closed guild={} thread={}", guild, thread)
        reply(tr.t(loc, "ticket-close-done"))
        modlog(guild, ticketModlogEmbed(tr, Locale.EN, guild, closed, closer, r, opened = false))
        val line = tr.t(Locale.EN, "ticket-closing-message", mapOf("closer" to "<@$closer>")) +
            (r?.let { "\n" + tr.t(Locale.EN, "ticket-closing-reason", mapOf("reason" to truncateChars(it, TICKET_REASON_MAX_CHARS))) } ?: "")
        try {
            gateway.closeThread(guild, thread, line)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("ticket closed but the thread was not archived guild={} thread={} error={}", guild, thread, e.toString())
        }
    }

    /** `/ticket add` in [thread] (a Mod's command): adds [user] to the open ticket; returns the reply text. */
    suspend fun add(guild: Long, thread: Long, user: Long, loc: Locale = Locale.EN): String {
        val ticket = io { repo.byThread(guild, thread) } ?: throw ModException("err-ticket-not-ticket")
        if (ticket.status != TicketStatus.OPEN) throw ModException("err-ticket-already-closed")
        gateway.addMember(guild, thread, user)
        log.info("ticket member added guild={} thread={}", guild, thread)
        return tr.t(loc, "ticket-add-done", mapOf("user" to "<@$user>"))
    }

    /** A ticket thread was deleted by hand: closes its ticket (recorded as deleted) and logs it. */
    suspend fun onThreadDeleted(guild: Long, thread: Long) {
        val closed = try {
            io { repo.close(guild, thread, "thread deleted", now()) }
        } catch (e: ModException) {
            log.warn("could not close the ticket of a deleted thread guild={} thread={} error={}", guild, thread, e.message)
            return
        } ?: return
        log.info("ticket closed because its thread was deleted guild={} thread={}", guild, thread)
        modlog(guild, ticketModlogEmbed(tr, Locale.EN, guild, closed, null, null, opened = false, deleted = true))
    }

    /** A moderation log entry (needs a log channel and a log level covering moderator actions); failures are logged, never thrown. */
    private suspend fun modlog(guild: Long, embed: MessageEmbed) {
        try {
            val settings = io { guilds.settings(guild) }
            val channel = settings.logChannelId ?: return
            if (!isModActionLogged(settings.effectiveLogLevel)) return
            gateway.postModlog(channel, embed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to post the ticket modlog entry guild={} error={}", guild, e.toString())
        }
    }
}
