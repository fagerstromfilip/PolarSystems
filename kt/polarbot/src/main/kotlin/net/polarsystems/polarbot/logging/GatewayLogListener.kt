package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.events.RawGatewayEvent
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent
import net.dv8tion.jda.api.events.guild.GuildLeaveEvent
import net.dv8tion.jda.api.events.guild.invite.GuildInviteCreateEvent
import net.dv8tion.jda.api.events.guild.invite.GuildInviteDeleteEvent
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent
import net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent
import net.dv8tion.jda.api.events.message.MessageBulkDeleteEvent
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.message.MessageUpdateEvent
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import net.dv8tion.jda.api.hooks.ListenerAdapter
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.polarsystems.polarbot.db.nowUnix
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Most event tasks in flight at once (a settings read for a guild whose settings are not cached, or an invite list on a
 * join); beyond it events are dropped, so a flood cannot pile up coroutines.
 */
const val MAX_PENDING_EVENT_TASKS = 1000

/**
 * The glue between gateway events and the log (Rust `prepare` + `log_event`), without any JDA entity so it can be tested
 * with fakes. Every method may be called on a JDA event thread and never blocks: it reads the settings with
 * [LogSettingsCache.peek]; only when the guild's settings are not cached does a coroutine in [scope] call `get` (database)
 * and finish the work there. Invite lists (REST) always run in [scope]. "Before" snapshots are taken on the calling thread
 * first, so a later lookup cannot see a newer state.
 *
 * Message text lives only in [messages] (memory) and in the embeds it ends up in; it is never logged by the application.
 */
class GatewayLogHandler(
    private val settings: LogSettingsCache,
    private val messages: MessageCache,
    private val invites: InviteTracker,
    private val state: GatewayState,
    private val submit: (Long, LogEvent) -> Unit,
    private val scope: CoroutineScope,
    private val botId: () -> Long,
    private val clock: () -> Long = ::nowUnix,
) {
    private val log = LoggerFactory.getLogger(GatewayLogHandler::class.java)
    private val pending = AtomicInteger()

    /**
     * Runs [action] with the guild's settings unless the event is dropped early. Cached settings: right here. Not cached:
     * in [scope] after the lookup (while a guild's settings are not cached, i.e. at first and after the TTL or an invalidate,
     * events take this slower path and may be posted slightly later than newer cached ones; at most [MAX_PENDING_EVENT_TASKS] at once, the rest is dropped).
     */
    private fun withTarget(guild: Long, min: GatewayHint, channel: Long?, author: Long?, action: suspend (LogTarget) -> Unit, sync: ((LogTarget) -> Unit)? = null) {
        val bot = botId()
        val cached = settings.peek(guild)
        // The bot's own doings are dropped, unless the guild logs everything (or is not known yet: looked up below).
        if (author == bot && cached != null && !cached.everythingActive) return
        if (cached != null && sync != null) {
            if (!dropEarly(cached, min, channel, author, bot)) sync(cached)
            return
        }
        if (cached != null && dropEarly(cached, min, channel, author, bot)) return
        if (pending.incrementAndGet() > MAX_PENDING_EVENT_TASKS) {
            pending.decrementAndGet()
            log.debug("log event dropped: too many settings lookups running guild={}", guild)
            return
        }
        scope.launch {
            try {
                val target = cached ?: settings.get(guild)
                if (!dropEarly(target, min, channel, author, bot)) action(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("gateway log handling failed guild={} error={}", guild, e.toString())
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    private fun send(guild: Long, target: LogTarget, events: List<LogEvent>) {
        val bot = botId()
        for (e in gate(target.effectiveLevel, events)) {
            // Log everything: what the bot did itself is posted too, marked as its own (the dispatcher drops it otherwise).
            submit(guild, if (target.everythingActive && e.actorId == bot) LogEvent.Own(e) else e)
        }
    }

    private fun sync(guild: Long, min: GatewayHint, channel: Long?, author: Long?, action: (LogTarget) -> Unit) =
        withTarget(guild, min, channel, author, { action(it) }, action)

    // --- messages (level 6) ---

    /** A message by another bot or a webhook without text or attachments: an embed-only post, likely another bot's log. */
    private fun echo(automated: Boolean, content: String, attachments: List<String>) = automated && content.isBlank() && attachments.isEmpty()

    private fun cacheable(t: LogTarget, channel: Long) = t.effectiveLevel >= GatewayHint.MESSAGE_CHANGE.level && t.channel != channel

    /**
     * A new guild message: remembered for a later edit or delete if the guild logs message changes, and logged itself at
     * level 10 ([attachmentUrls] are the attachments' URLs). Rust's cache kept every message; to bound the work this skips
     * guilds known to log less than level 6 (their settings are read, in [scope], when not cached yet).
     */
    fun onMessageCreate(message: CachedMessage, attachmentUrls: List<String> = emptyList(), extras: MessageExtras? = null) {
        val bot = botId()
        fun handle(t: LogTarget) {
            // The bot's own messages are remembered too, without their text, so a delete of one carries the bot as author and
            // is dropped by actor (otherwise it would be posted as "author unknown"). They are logged only with log everything.
            val stored = if (message.authorId == bot && !t.everythingActive) message.copy(content = "", attachmentNames = emptyList()) else message
            if (cacheable(t, stored.channelId)) messages.put(stored)
            if ((stored.authorId != bot || t.everythingActive) && t.effectiveLevel >= GatewayHint.EVERYTHING.level && t.channel != stored.channelId && !echo(message.automated, message.content, message.attachmentNames)) {
                send(
                    stored.guildId, t,
                    listOf(if (t.everythingActive) fullMessage(message, extras ?: MessageExtras(attachmentUrls.map { AttachmentInfo(it.substringAfterLast('/').substringBefore('?'), 0, it) })) else messageCreate(message, attachmentUrls)),
                )
            }
        }
        val m = message
        val t = settings.peek(m.guildId)
        if (t != null) {
            handle(t)
            return
        }
        withTarget(m.guildId, GatewayHint.MESSAGE_CHANGE, m.channelId, null, { handle(it) })
    }

    /** MESSAGE_UPDATE of a guild message. */
    fun onMessageUpdate(m: MessageUpdateInput) {
        val bot = m.authorId == botId()
        val known = settings.peek(m.guildId)
        // The bot's own edits only count with log everything (settings not cached yet: decided in the lookup below).
        if (bot && known != null && !known.everythingActive) return
        val before = messages.get(m.messageId)
        val updated = CachedMessage(m.messageId, m.channelId, m.guildId, m.authorId, m.content, m.attachmentNames)
            .let { if (bot && known?.everythingActive != true) it.copy(content = "", attachmentNames = emptyList()) else it }
        // The next edit compares with this text.
        if (before != null) messages.put(updated)
        val now = clock()
        sync(m.guildId, GatewayHint.MESSAGE_CHANGE, m.channelId, m.authorId) { t ->
            if (before == null && cacheable(t, m.channelId)) messages.put(updated)
            // Level 10 skips other bots' text-less (embed-only) posts, so two logging bots cannot copy each other's log posts forever.
            if (t.effectiveLevel >= GatewayHint.EVERYTHING.level && echo(m.automated, m.content, m.attachmentNames)) return@sync
            val events = messageEdit(m, before, now)
            send(m.guildId, t, if (t.everythingActive) events.map { fullEdit(it, m.extras) } else events)
        }
    }

    fun onMessageDelete(guild: Long, channel: Long, messageId: Long) {
        val before = messages.remove(messageId)
        // A cached author (the bot's own messages are cached without text) lets the early drop skip the bot's deletes.
        sync(guild, GatewayHint.MESSAGE_CHANGE, channel, before?.authorId) { t -> send(guild, t, listOf(messageDelete(channel, messageId, before))) }
    }

    fun onMessageBulkDelete(guild: Long, channel: Long, ids: List<Long>) {
        messages.removeAll(ids)
        sync(guild, GatewayHint.MESSAGE_CHANGE, channel, null) { t -> send(guild, t, listOf(messageBulkDelete(channel, ids.size))) }
    }

    fun onChannelDelete(channel: Long) = messages.removeChannel(channel)

    // --- members and invites (level 5) ---

    /**
     * A member joined; [memberState] seeds the nickname/avatar snapshot for later updates, unless the guild is known to
     * log less than level 8 (then there is nothing to compare later).
     */
    fun onMemberJoin(guild: Long, userId: Long, memberState: MemberState?) {
        val known = settings.peek(guild)
        if (memberState != null && (known == null || known.effectiveLevel >= GatewayHint.MEMBER_UPDATE.level)) {
            state.swapMember(guild, userId, memberState)
        }
        withTarget(guild, GatewayHint.MEMBER_JOIN_LEAVE, null, null, { t ->
            val events = ArrayList<LogEvent>(2)
            events += memberJoin(userId)
            // The bot being added is not a member join worth a REST call.
            if (t.effectiveLevel >= GatewayHint.MEMBER_JOIN_LEAVE.level && userId != botId()) {
                invites.onJoin(guild)?.let { events += LogEvent.InviteUse(it, userId) }
            }
            send(guild, t, events)
        })
    }

    fun onMemberLeave(guild: Long, userId: Long) {
        state.swapMember(guild, userId, null)
        sync(guild, GatewayHint.MEMBER_JOIN_LEAVE, null, null) { t -> send(guild, t, listOf(memberLeave(userId))) }
    }

    fun onInviteCreate(guild: Long, code: String, channel: Long, inviter: Long?, maxUses: Long, maxAgeSecs: Long) {
        invites.created(guild, code) // tracked whatever the level, as Rust
        sync(guild, GatewayHint.INVITE, channel, null) { t ->
            send(guild, t, listOf(inviteCreate(code, channel, inviter, maxUses, maxAgeSecs)))
        }
    }

    fun onInviteDelete(guild: Long, code: String, channel: Long) {
        invites.deleted(guild, code)
        sync(guild, GatewayHint.INVITE, channel, null) { t -> send(guild, t, listOf(inviteDelete(code, channel))) }
    }

    // --- member updates and voice (level 8) ---

    /**
     * GUILD_MEMBER_UPDATE. The state is tracked unless the guild is known to log less than level 8; then a stale snapshot
     * is dropped (a later raise starts with no "before", which logs nothing once, as Rust for an uncached member).
     */
    fun onMemberUpdate(u: MemberUpdateInput) {
        val t = settings.peek(u.guildId)
        if (t != null && t.effectiveLevel < GatewayHint.MEMBER_UPDATE.level) {
            state.swapMember(u.guildId, u.userId, null)
            return
        }
        val before = state.swapMember(u.guildId, u.userId, u.state)
        sync(u.guildId, GatewayHint.MEMBER_UPDATE, null, null) { target ->
            send(u.guildId, target, memberUpdate(u.userId, before, u.state))
        }
    }

    fun onVoiceUpdate(u: VoiceUpdateInput) {
        val t = settings.peek(u.guildId)
        if (t != null && t.effectiveLevel < GatewayHint.VOICE.level) {
            // Not logged, but keep the state in step so a later raise sees the right channel.
            state.swapVoice(u.guildId, u.userId, u.state)
            return
        }
        val before = state.swapVoice(u.guildId, u.userId, u.state)
        sync(u.guildId, GatewayHint.VOICE, u.state?.channel ?: before?.channel, null) { target ->
            send(u.guildId, target, listOfNotNull(voiceUpdate(u.userId, before, u.state)))
        }
    }

    /** `GUILD_CREATE`: voice states already present (twilight's cache took them from there too). */
    fun seedVoice(guild: Long, states: List<VoiceUpdateInput>) {
        state.clearVoice(guild) // a reconnect's GUILD_CREATE is the full truth; users who left meanwhile must not linger
        for (s in states) state.swapVoice(s.guildId, s.userId, s.state)
    }

    // --- moderation (level 4) ---

    /** An audit-log entry: ban, unban, kick or timeout, with the moderator (the bot's own are dropped by actor, as Rust). */
    fun onAudit(guild: Long, entry: AuditEntryInput) {
        val e = auditEvent(entry) ?: return
        sync(guild, GatewayHint.MODERATION, null, entry.moderatorId) { t -> send(guild, t, listOf(e)) }
    }

    fun onAutoMod(guild: Long, userId: Long, channel: Long?, ruleId: Long, actionType: Int, matched: String?) {
        sync(guild, GatewayHint.MODERATION, channel, null) { t ->
            send(guild, t, listOf(autoModExecution(userId, channel, ruleId, actionType, matched)))
        }
    }

    // --- server changes (level 7) ---

    /** False if the guild is known to log less than level 7: nothing is tracked, and what was is forgotten. */
    private fun tracksServer(guild: Long): Boolean {
        val t = settings.peek(guild)
        if (t != null && t.effectiveLevel < GatewayHint.SERVER_CHANGE.level) {
            state.server.removeGuild(guild)
            return false
        }
        return true
    }

    /** `GUILD_CREATE`: the roles, channels, name, emojis and stickers later changes are compared with. */
    fun seedServer(guild: Long, seed: ServerSeed) {
        if (tracksServer(guild)) state.server.seed(guild, seed)
    }

    fun onRoleCreate(guild: Long, id: Long, now: RoleState) {
        if (tracksServer(guild)) state.server.swapRole(guild, id, now)
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, listOf(roleCreate(id, now))) }
    }

    fun onRoleUpdate(guild: Long, id: Long, now: RoleState) {
        val before = if (tracksServer(guild)) state.server.swapRole(guild, id, now) else null
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, roleUpdate(id, now, before)) }
    }

    fun onRoleDelete(guild: Long, id: Long) {
        val before = if (tracksServer(guild)) state.server.swapRole(guild, id, null) else null
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, listOf(roleDelete(id, before))) }
    }

    fun onChannelCreated(guild: Long, id: Long, now: ChannelState) {
        if (tracksServer(guild)) state.server.swapChannel(guild, id, now)
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, listOf(channelCreate(id, now))) }
    }

    fun onChannelUpdated(guild: Long, id: Long, now: ChannelState) {
        val before = if (tracksServer(guild)) state.server.swapChannel(guild, id, now) else null
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, channelUpdate(id, now, before)) }
    }

    fun onChannelDeleted(guild: Long, id: Long, now: ChannelState) {
        if (tracksServer(guild)) state.server.swapChannel(guild, id, null)
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, listOf(channelDelete(id, now))) }
    }

    fun onGuildUpdate(guild: Long, name: String) {
        val before = if (tracksServer(guild)) state.server.swapName(guild, name) else null
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, listOf(guildUpdate(name, before))) }
    }

    fun onEmojisUpdate(guild: Long, now: List<Pair<Long, String>>) {
        val before = if (tracksServer(guild)) state.server.swapEmojis(guild, now) else null
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, itemsDiff(GuildObject.EMOJI, before, now)) }
    }

    fun onStickersUpdate(guild: Long, now: List<Pair<Long, String>>) {
        val before = if (tracksServer(guild)) state.server.swapStickers(guild, now) else null
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, itemsDiff(GuildObject.STICKER, before, now)) }
    }

    fun onWebhooksUpdate(guild: Long, channel: Long) {
        sync(guild, GatewayHint.SERVER_CHANGE, null, null) { t -> send(guild, t, listOf(webhooksUpdate(channel))) }
    }

    // --- reactions, threads, pins (level 9) ---

    fun onReaction(guild: Long, channel: Long, message: Long, user: Long, emoji: String, emojiId: Long?, added: Boolean) {
        sync(guild, GatewayHint.ACTIVITY, channel, user) { t ->
            send(guild, t, listOf(reaction(channel, message, user, emoji, emojiId, added)))
        }
    }

    fun onThread(guild: Long, thread: Long, parent: Long?, change: ChangeKind, name: String?) {
        sync(guild, GatewayHint.ACTIVITY, null, null) { t -> send(guild, t, listOf(threadChange(thread, parent, change, name))) }
    }

    fun onPins(guild: Long, channel: Long) {
        sync(guild, GatewayHint.ACTIVITY, channel, null) { t -> send(guild, t, listOf(LogEvent.PinsUpdate(channel))) }
    }

    // --- presence, typing, interactions and everything else (level 10) ---

    fun onPresence(guild: Long, user: Long, status: String, activity: String?) {
        sync(guild, GatewayHint.EVERYTHING, null, user) { t -> send(guild, t, listOf(presence(user, status, activity))) }
    }

    fun onTyping(guild: Long, channel: Long, user: Long) {
        sync(guild, GatewayHint.EVERYTHING, channel, user) { t -> send(guild, t, listOf(LogEvent.Typing(channel, user))) }
    }

    fun onInteraction(guild: Long, user: Long, channel: Long?, name: String) {
        sync(guild, GatewayHint.EVERYTHING, null, user) { t -> send(guild, t, listOf(LogEvent.Interaction(user, channel, name))) }
    }

    /** A guild event nothing maps: "event X" ([kind] is the gateway event name; [channel] only for the log-channel drop). */
    fun onOtherGateway(guild: Long, kind: String, channel: Long?) {
        sync(guild, GatewayHint.EVERYTHING, channel, null) { t -> send(guild, t, listOf(gatewayEvent(kind))) }
    }

    /** A raw event no mapping covers, in log-everything mode: name, channel and ids only. */
    fun onEverythingGateway(guild: Long, kind: String, channel: Long?, ids: List<Pair<String, Long>>) {
        sync(guild, GatewayHint.EVERYTHING, channel, null) { t ->
            if (t.everythingActive) send(guild, t, listOf(LogEvent.EverythingGateway(kind, channel, ids)))
            else if (kind in OTHER_GATEWAY_EVENTS) send(guild, t, listOf(gatewayEvent(kind)))
        }
    }

    /** False if the guild's cached settings show log everything is off (unknown settings: maybe on, decided in the lookup). */
    fun mayLogEverything(guild: Long): Boolean = settings.peek(guild)?.everythingActive ?: true

    /** True if the guild's cached settings show it posts nothing of [min]: a cheap check before a payload is parsed. */
    fun cannotLog(guild: Long, min: GatewayHint): Boolean = settings.peek(guild)?.let { it.effectiveLevel < min.level } ?: false

    fun onGuildLeave(guild: Long) {
        messages.removeGuild(guild)
        invites.forget(guild)
        state.removeGuild(guild)
    }
}

/** [InviteSource] over JDA: `GET /guilds/{id}/invites` (needs Manage Server; without it joins are simply not attributed). */
class JdaInviteSource(private val jda: () -> JDA) : InviteSource {
    private val log = LoggerFactory.getLogger(JdaInviteSource::class.java)

    override suspend fun fetch(guild: Long): InviteFetch {
        val g = jda().getGuildById(guild) ?: return InviteFetch.Failed(INVITE_ERROR_BACKOFF_MS)
        return try {
            val list = g.retrieveInvites().submit().await()
            InviteFetch.Ok(list.take(MAX_INVITES_PER_GUILD).associate { it.code to it.uses.toLong() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: InsufficientPermissionException) {
            log.debug("cannot list invites; joins not attributed guild={}", guild)
            InviteFetch.Failed(INVITE_NO_ACCESS_BACKOFF_MS)
        } catch (e: ErrorResponseException) {
            log.debug("cannot list invites; joins not attributed guild={} error={}", guild, e.meaning)
            InviteFetch.Failed(if (e.response.code == 403) INVITE_NO_ACCESS_BACKOFF_MS else INVITE_ERROR_BACKOFF_MS)
        } catch (e: Exception) {
            log.debug("invite list unavailable guild={} error={}", guild, e.toString())
            InviteFetch.Failed(INVITE_ERROR_BACKOFF_MS)
        }
    }
}

private fun Message.cachedForLog(guild: Long) =
    CachedMessage(idLong, channel.idLong, guild, author.idLong, contentRaw, attachments.map { it.fileName }, author.isBot || isWebhookMessage)

private fun Message.extrasForLog() = MessageExtras(
    attachments.map { AttachmentInfo(it.fileName, it.size.toLong(), it.url) },
    embeds.map { it.title },
    stickers.map { it.name },
    poll?.question?.text,
    poll?.answers?.map { it.text }.orEmpty(),
)

private fun Member.logState() = MemberState(nickname, avatarId, roles.map { it.idLong }, user.name, user.avatarId)

/**
 * JDA events => [GatewayLogHandler] (all levels; the raw gateway events go through `routeRaw`). Only converts; the rules are in the handler and in
 * `GatewayLog.kt`. [stopping] turns everything off during shutdown.
 */
class GatewayLogListener(private val handler: GatewayLogHandler, private val stopping: () -> Boolean) : ListenerAdapter() {
    private val log = LoggerFactory.getLogger(GatewayLogListener::class.java)

    private inline fun guarded(what: String, block: () -> Unit) {
        if (stopping()) return
        try {
            block()
        } catch (e: Exception) {
            log.warn("gateway log failed event={} error={}", what, e.toString())
        }
    }

    override fun onMessageReceived(event: MessageReceivedEvent) = guarded("message create") {
        if (!event.isFromGuild) return
        handler.onMessageCreate(event.message.cachedForLog(event.guild.idLong), event.message.attachments.map { it.url }, event.message.extrasForLog())
    }

    override fun onMessageUpdate(event: MessageUpdateEvent) = guarded("message update") {
        if (!event.isFromGuild) return
        val m = event.message
        handler.onMessageUpdate(
            MessageUpdateInput(
                event.guild.idLong, event.channel.idLong, m.idLong, m.author.idLong, m.contentRaw,
                m.timeEdited?.toEpochSecond(), m.attachments.map { it.fileName }, m.extrasForLog(), m.author.isBot || m.isWebhookMessage,
            ),
        )
    }

    override fun onMessageDelete(event: MessageDeleteEvent) = guarded("message delete") {
        if (!event.isFromGuild) return
        handler.onMessageDelete(event.guild.idLong, event.channel.idLong, event.messageIdLong)
    }

    override fun onMessageBulkDelete(event: MessageBulkDeleteEvent) = guarded("message bulk delete") {
        handler.onMessageBulkDelete(event.guild.idLong, event.channel.idLong, event.messageIds.map { it.toLong() })
    }

    override fun onGuildMemberJoin(event: GuildMemberJoinEvent) = guarded("member join") {
        handler.onMemberJoin(event.guild.idLong, event.user.idLong, event.member.logState())
    }

    override fun onGuildMemberRemove(event: GuildMemberRemoveEvent) = guarded("member leave") {
        handler.onMemberLeave(event.guild.idLong, event.user.idLong)
    }

    override fun onGuildInviteCreate(event: GuildInviteCreateEvent) = guarded("invite create") {
        val i = event.invite
        handler.onInviteCreate(event.guild.idLong, i.code, event.channel.idLong, i.inviter?.idLong, i.maxUses.toLong(), i.maxAge.toLong())
    }

    override fun onGuildInviteDelete(event: GuildInviteDeleteEvent) = guarded("invite delete") {
        handler.onInviteDelete(event.guild.idLong, event.code, event.channel.idLong)
    }

    override fun onGuildLeave(event: GuildLeaveEvent) = guarded("guild leave") { handler.onGuildLeave(event.guild.idLong) }

    override fun onChannelDelete(event: ChannelDeleteEvent) = guarded("channel delete") {
        if (event.isFromGuild) handler.onChannelDelete(event.channel.idLong)
    }

    // JDA has no member or voice cache here (MemberCachePolicy.NONE, createLight), and no typed event carries the old value of
    // everything else Rust logs: member, voice, server-change, moderation, reaction, thread, presence and every other guild
    // event come from the raw events (parsed in RawGateway.kt) and are compared with GatewayState.
    override fun onRawGateway(event: RawGatewayEvent) = guarded(event.type) { routeRaw(handler, event.type, event.payload) }
}
