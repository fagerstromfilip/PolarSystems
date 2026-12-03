package net.polarsystems.polarbot.moderation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.attribute.IPermissionContainer
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.Request
import net.dv8tion.jda.api.requests.Response
import net.dv8tion.jda.api.requests.Route
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.internal.requests.RestActionImpl
import net.dv8tion.jda.internal.requests.restaction.AuditableRestActionImpl
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.commands.GuildCx
import net.polarsystems.polarbot.db.ChannelLock
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.LocksRepo
import net.polarsystems.polarbot.db.OverwriteBackup
import net.polarsystems.polarbot.db.OverwriteTarget
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.permissions.Level
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.function.BiFunction

/**
 * `/lock` and `/unlock` (0.5.0, decision D2 with rulings U1): a lock denies [LOCK_PERMISSIONS] to @everyone in a channel
 * and explicitly allows them to the roles mapped to Mod or above and to the bot, so staff can keep working. Every
 * overwrite a lock touches is stored in the database BEFORE Discord is changed ([LocksRepo.lock]); `/unlock` puts each
 * back exactly (the previous allow/deny, or deletes the overwrite if there was none) and then forgets it, so a restart,
 * a crash or a partial failure in between never loses what to restore.
 *
 * [LockService] is the reusable part (no level check, no replies): raid mode locks and unlocks the whole server through
 * [LockService.lockServer] and [LockService.unlockServer]. The `execute*` functions add the command's level check,
 * replies and modlog embed.
 */
private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.moderation.Locks")

/** What a lock takes away from @everyone. */
val LOCK_PERMISSIONS: List<Permission> = listOf(
    Permission.MESSAGE_SEND, Permission.MESSAGE_SEND_IN_THREADS, Permission.CREATE_PUBLIC_THREADS, Permission.MESSAGE_ADD_REACTION,
)
private val LOCK_BITS: Long = Permission.getRaw(LOCK_PERMISSIONS)

/** What the bot needs in a channel to change its permission overwrites. */
val LOCK_BOT_PERMISSIONS: Set<Permission> = setOf(Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL, Permission.MANAGE_PERMISSIONS)

const val LOCK_REASON_MAX = 500

/** A permission overwrite as Discord has it now: [allow]/[deny] are permission bit sets. */
data class OverwriteState(val targetId: Long, val type: OverwriteTarget, val allow: Long, val deny: Long)

/** A lockable channel: its name, what the bot may do in it and its current overwrites. */
data class LockChannel(val id: Long, val name: String, val botPermissions: Set<Permission>, val overwrites: List<OverwriteState>)

/** A write to an overwrite got a 404: the channel ([channelGone]) or the role/member the overwrite is for no longer exists. */
class OverwriteGoneException(val channelGone: Boolean) : ModException("err-internal")

/**
 * Every Discord call a lock makes. [JdaLockGateway] is the real one; tests use a fake. Failures are mapped [ModException]s
 * (or [OverwriteGoneException]); cancellation is not mapped.
 */
interface LockGateway {
    val botUserId: Long

    /** Every role of the guild with position and permissions. */
    suspend fun roles(): Map<Long, RoleInfo>

    /** `null` when the channel does not exist, is not a lockable type (text, announcement, forum, media) or the bot cannot see it. */
    suspend fun channel(channelId: Long): LockChannel?

    /** Every lockable channel the bot can see. */
    suspend fun lockableChannels(): List<LockChannel>

    /** The channel's permission overwrites as Discord has them right now (a REST read, not the cache); [OverwriteGoneException] if it is gone. */
    suspend fun freshOverwrites(channelId: Long): List<OverwriteState>

    /** Whether member [userId] can see [channelId] (a moderator may only lock or unlock channels they can see). */
    suspend fun memberCanView(channelId: Long, userId: Long): Boolean

    /** Creates or replaces the overwrite for [overwrite]'s target. */
    suspend fun putOverwrite(channelId: Long, overwrite: OverwriteState, auditReason: String)

    /** Deletes the overwrite of [targetId]; one that is not there is not an error. */
    suspend fun deleteOverwrite(channelId: Long, targetId: Long, auditReason: String)

    suspend fun postModlog(channelId: Long, embed: MessageEmbed)
}

enum class LockStatus { LOCKED, ALREADY_LOCKED, NO_PERMISSION, UNSUPPORTED, FAILED }

/**
 * What locking one channel did. [skippedRoles]: Mod+ roles that got no explicit allow (Discord refused: overwrites are not subject to role hierarchy, but a 403 is reported rather than fatal). [error] is set for [LockStatus.FAILED]; nothing is left changed then.
 */
data class LockResult(val channelId: Long, val status: LockStatus, val skippedRoles: List<Long> = emptyList(), val error: ModException? = null)

enum class UnlockStatus { UNLOCKED, NOT_LOCKED, CHANNEL_GONE, PARTIAL }

/** What unlocking one channel did; [failed] overwrites could not be restored and are still stored ([UnlockStatus.PARTIAL]). */
data class UnlockResult(val channelId: Long, val status: UnlockStatus, val failed: Int = 0, val error: ModException? = null)

/** What a server lock did, channel by channel counts; [skippedRoles] is the union over all channels. */
data class ServerLockResult(
    val locked: Int,
    val alreadyLocked: Int,
    val noPermission: Int,
    val failed: Int,
    val skippedRoles: List<Long>,
)

/** What a server unlock did: channels fully restored, channels deleted since, channels with leftovers ([partial]). */
data class ServerUnlockResult(val unlocked: Int, val gone: Int, val partial: Int)

class LockService(private val locks: LocksRepo, private val roles: RolesRepo) {
    /** Mod+ role ids that get an explicit allow (those Discord refuses are skipped and reported at lock time). */
    private class Context(val allowRoles: List<Long>)

    /** One lock/unlock operation at a time per guild, so a server lock and a server unlock cannot interleave. */
    private val mutexes = java.util.concurrent.ConcurrentHashMap<Long, Mutex>()
    private suspend fun <T> exclusive(guild: Long, block: suspend () -> T): T = mutexes.computeIfAbsent(guild) { Mutex() }.withLock { block() }

    private suspend fun <T> db(block: () -> T): T =
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ModException.Db(e)
        }

    private suspend fun context(gw: LockGateway, guild: Long): Context {
        val modRoles = db { roles.roleLevels(guild) }.filter { it.second >= Level.MOD }.map { it.first }.distinct().filter { it != guild }
        val known = gw.roles()
        return Context(modRoles.filter { it in known }) // a mapping for a role that was deleted is ignored
    }

    /** Locks one channel. [serverWide] marks the lock as part of a server lock. */
    suspend fun lockChannel(gw: LockGateway, guild: Long, channelId: Long, auditReason: String, serverWide: Boolean = false): LockResult = exclusive(guild) {
        val channel = gw.channel(channelId) ?: return@exclusive LockResult(channelId, LockStatus.UNSUPPORTED)
        lockOne(gw, guild, channel, context(gw, guild), auditReason, serverWide)
    }

    /** Unlocks one channel: every stored overwrite is restored exactly. */
    suspend fun unlockChannel(gw: LockGateway, guild: Long, channelId: Long, auditReason: String): UnlockResult = exclusive(guild) {
        val lock = db { locks.get(guild, channelId) } ?: return@exclusive UnlockResult(channelId, UnlockStatus.NOT_LOCKED)
        restore(gw, lock, auditReason)
    }

    /**
     * Locks every text, announcement, forum and media channel the bot can manage (marked server-wide). Channels it cannot
     * manage and channels that are already locked are skipped and counted; a failure in one channel does not stop the rest.
     */
    suspend fun lockServer(gw: LockGateway, guild: Long, auditReason: String): ServerLockResult = exclusive(guild) {
        val ctx = context(gw, guild)
        var locked = 0
        var already = 0
        var noPermission = 0
        var failed = 0
        val skipped = LinkedHashSet<Long>()
        for (channel in gw.lockableChannels()) {
            val r = lockOne(gw, guild, channel, ctx, auditReason, serverWide = true)
            when (r.status) {
                LockStatus.LOCKED -> { locked++; skipped += r.skippedRoles }
                LockStatus.ALREADY_LOCKED -> already++
                LockStatus.NO_PERMISSION -> noPermission++
                LockStatus.UNSUPPORTED, LockStatus.FAILED -> failed++
            }
        }
        log.info("server lock guild={} locked={} already={} no_permission={} failed={}", guild, locked, already, noPermission, failed)
        ServerLockResult(locked, already, noPermission, failed, skipped.toList())
    }

    /** Restores every server-wide lock of the guild (channels locked one by one stay locked). */
    suspend fun unlockServer(gw: LockGateway, guild: Long, auditReason: String): ServerUnlockResult = exclusive(guild) {
        var unlocked = 0
        var gone = 0
        var partial = 0
        for (lock in db { locks.list(guild, serverWideOnly = true) }) {
            when (restore(gw, lock, auditReason).status) {
                UnlockStatus.UNLOCKED -> unlocked++
                UnlockStatus.CHANNEL_GONE -> gone++
                UnlockStatus.PARTIAL -> partial++
                UnlockStatus.NOT_LOCKED -> Unit
            }
        }
        log.info("server unlock guild={} unlocked={} gone={} partial={}", guild, unlocked, gone, partial)
        ServerUnlockResult(unlocked, gone, partial)
    }

    /** Whether a server-wide lock is active (leftovers of a partly failed unlock do not count). */
    suspend fun serverLocked(guild: Long): Boolean = db { locks.serverLocked(guild) }

    private suspend fun lockOne(gw: LockGateway, guild: Long, ch: LockChannel, ctx: Context, auditReason: String, serverWide: Boolean): LockResult {
        if (!ch.botPermissions.containsAll(LOCK_BOT_PERMISSIONS)) return LockResult(ch.id, LockStatus.NO_PERMISSION)
        if (db { locks.isLocked(guild, ch.id) }) return LockResult(ch.id, LockStatus.ALREADY_LOCKED)
        // The cache can be stale right after an unlock: record the previous state from Discord itself.
        val overwrites = try {
            gw.freshOverwrites(ch.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OverwriteGoneException) {
            return LockResult(ch.id, LockStatus.UNSUPPORTED)
        } catch (e: ModException) {
            return LockResult(ch.id, LockStatus.FAILED, error = e)
        }

        // What changes where: allow for staff and the bot (only where it is not already so), deny for @everyone.
        fun current(id: Long, type: OverwriteTarget) = overwrites.firstOrNull { it.targetId == id && it.type == type }
        val allows = ArrayList<OverwriteState>()
        val backups = ArrayList<OverwriteBackup>()
        for ((id, type) in ctx.allowRoles.map { it to OverwriteTarget.ROLE } + (gw.botUserId to OverwriteTarget.MEMBER)) {
            val cur = current(id, type)
            val next = OverwriteState(id, type, (cur?.allow ?: 0) or LOCK_BITS, (cur?.deny ?: 0) and LOCK_BITS.inv())
            if (cur != null && cur.allow == next.allow && cur.deny == next.deny) continue
            allows += next
            backups += OverwriteBackup(id, type, cur != null, cur?.allow ?: 0, cur?.deny ?: 0)
        }
        val before = current(guild, OverwriteTarget.ROLE)
        val everyone = OverwriteState(guild, OverwriteTarget.ROLE, (before?.allow ?: 0) and LOCK_BITS.inv(), (before?.deny ?: 0) or LOCK_BITS)
        backups += OverwriteBackup(guild, OverwriteTarget.ROLE, before != null, before?.allow ?: 0, before?.deny ?: 0)

        // Rows first: whatever happens from here on, `/unlock` knows what to put back. Leftovers of an unfinished unlock
        // are merged (their older backups win).
        val inserted = db { locks.lockOrMerge(ChannelLock(guild, ch.id, backups, serverWide)) } ?: return LockResult(ch.id, LockStatus.ALREADY_LOCKED)

        val skipped = ArrayList<Long>()
        val unchanged = ArrayList<Long>()
        // Allows before the deny, so staff never lose access in between.
        for (o in allows) {
            try {
                gw.putOverwrite(ch.id, o, auditReason)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OverwriteGoneException) {
                if (e.channelGone) return channelGone(guild, ch.id)
                unchanged += o.targetId
            } catch (e: ModException) {
                log.warn("lock guild={} channel={}: no allow for {} {}: {}", guild, ch.id, o.type, o.targetId, e.message)
                unchanged += o.targetId
                if (o.type == OverwriteTarget.ROLE) skipped += o.targetId
            }
        }
        // Never changed: nothing to restore. Only backups this call inserted; a merged-in leftover is still owed its restore.
        val forget = unchanged.filter { it in inserted }
        if (forget.isNotEmpty()) db { locks.removeOverwrites(guild, ch.id, forget) }
        if (everyone.allow != (before?.allow ?: 0) || everyone.deny != (before?.deny ?: 0)) {
            try {
                gw.putOverwrite(ch.id, everyone, auditReason)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OverwriteGoneException) {
                return channelGone(guild, ch.id)
            } catch (e: ModException) {
                log.warn("lock guild={} channel={} failed: {}", guild, ch.id, e.message)
                // Undo the allows that did land, so a failed lock leaves nothing behind.
                db { locks.get(guild, ch.id) }?.let { restore(gw, it, auditReason) }
                return LockResult(ch.id, LockStatus.FAILED, error = e)
            }
        }
        return LockResult(ch.id, LockStatus.LOCKED, skipped)
    }

    private suspend fun channelGone(guild: Long, channel: Long): LockResult {
        db { locks.remove(guild, channel) }
        return LockResult(channel, LockStatus.UNSUPPORTED)
    }

    /** Puts every stored overwrite back and forgets the ones that went back; what could not be restored stays stored. */
    private suspend fun restore(gw: LockGateway, lock: ChannelLock, auditReason: String): UnlockResult {
        val restored = ArrayList<Long>()
        var failed = 0
        var error: ModException? = null
        // @everyone first: the channel opens before the staff exceptions are tidied up.
        for (o in lock.overwrites.sortedBy { if (it.targetId == lock.guild) 0 else 1 }) {
            try {
                if (o.hadOverwrite) gw.putOverwrite(lock.channel, OverwriteState(o.targetId, o.targetType, o.prevAllow, o.prevDeny), auditReason)
                else gw.deleteOverwrite(lock.channel, o.targetId, auditReason)
                restored += o.targetId
            } catch (e: CancellationException) {
                throw e
            } catch (e: OverwriteGoneException) {
                if (e.channelGone) {
                    db { locks.remove(lock.guild, lock.channel) }
                    return UnlockResult(lock.channel, UnlockStatus.CHANNEL_GONE)
                }
                restored += o.targetId // the role or member is gone, and its overwrite with it
            } catch (e: ModException) {
                log.warn("unlock guild={} channel={}: could not restore {} {}: {}", lock.guild, lock.channel, o.targetType, o.targetId, e.message)
                failed++
                error = error ?: e
            }
        }
        db { locks.removeOverwrites(lock.guild, lock.channel, restored) }
        return UnlockResult(lock.channel, if (failed == 0) UnlockStatus.UNLOCKED else UnlockStatus.PARTIAL, failed, error)
    }
}

// ---- the commands ----

/** What `/lock` did, for the reply and the modlog embed. */
data class LockReport(val server: Boolean, val channelId: Long?, val locked: Int, val alreadyLocked: Int, val noPermission: Int, val failed: Int, val skippedRoles: List<Long>)

/** What `/unlock` did. */
data class UnlockReport(val server: Boolean, val channelId: Long?, val unlocked: Int, val notLocked: Int, val gone: Int, val partial: Int)

private fun lockAudit(actor: ModActor, what: String, reason: String?): String =
    auditReason(actor.name, if (reason.isNullOrBlank()) what else "$what - ${rustTrim(reason)}")

private fun lockEmbed(tr: Translator, loc: Locale, actor: ModActor, server: Boolean, channelId: Long?, count: Int, skippedRoles: List<Long>, reason: String?, unlock: Boolean): MessageEmbed {
    fun t(key: String) = tr.t(loc, key)
    val b = EmbedBuilder()
        .setTitle(t("modlog-title-${if (unlock) "unlock" else "lock"}${if (server) "-server" else ""}"))
        .setColor(if (unlock) 0x43A047 else 0xE53935)
        .addField(t("modlog-field-moderator"), "<@${actor.userId}>", true)
    if (server) b.addField(t("modlog-field-channels"), count.toString(), true) else b.addField(t("modlog-field-channel"), "<#$channelId>", true)
    if (!unlock) {
        val text = reason?.let { rustTrim(it) }?.takeIf { it.isNotEmpty() }?.let { fitUtf16(truncateChars(it, EMBED_FIELD_MAX), EMBED_FIELD_MAX) } ?: t("modlog-no-reason")
        b.addField(t("modlog-field-reason"), text, false)
        if (skippedRoles.isNotEmpty()) b.addField(t("modlog-field-roles-skipped"), fitUtf16(skippedRoles.joinToString(" ") { "<@&$it>" }, EMBED_FIELD_MAX), false)
    }
    return b.setTimestamp(Instant.now()).build()
}

/**
 * Level (Mod) -> single channel: the channel is lockable, the invoker can see it and the bot may manage it; Discord calls
 * with audit reason -> modlog embed when something was locked. With [server] the whole server is locked as
 * [LockService.lockServer] does. A single channel that cannot be locked is a [ModException].
 */
suspend fun executeLock(
    deps: ModDeps,
    service: LockService,
    gw: LockGateway,
    actor: ModActor,
    settings: GuildSettings,
    channelId: Long?,
    reason: String?,
    server: Boolean,
): LockReport {
    requireMod(deps, settings.guildId, actor)
    if (server && channelId != null) throw ModException("err-lock-server-and-channel")
    if (reason != null && reason.codePointCount(0, reason.length) > LOCK_REASON_MAX) throw ModException.Discord("lock reason too long")
    val guild = settings.guildId
    val report: LockReport
    if (server) {
        val r = service.lockServer(gw, guild, lockAudit(actor, "lock server", reason))
        report = LockReport(true, null, r.locked, r.alreadyLocked, r.noPermission, r.failed, r.skippedRoles)
    } else {
        val id = channelId ?: throw ModException.Discord("lock without a channel")
        if (!gw.memberCanView(id, actor.userId)) throw ModException("err-lock-channel-unsupported")
        val r = service.lockChannel(gw, guild, id, lockAudit(actor, "lock", reason))
        when (r.status) {
            LockStatus.UNSUPPORTED -> throw ModException("err-lock-channel-unsupported")
            LockStatus.NO_PERMISSION -> throw ModException("err-lock-bot-permissions")
            LockStatus.FAILED -> throw r.error ?: ModException.Discord("lock failed")
            LockStatus.LOCKED, LockStatus.ALREADY_LOCKED -> Unit
        }
        report = LockReport(false, id, if (r.status == LockStatus.LOCKED) 1 else 0, if (r.status == LockStatus.ALREADY_LOCKED) 1 else 0, 0, 0, r.skippedRoles)
    }
    log.info("lock guild={} user={} server={} channel={} locked={} already={} no_permission={} failed={}", guild, actor.userId, server, channelId, report.locked, report.alreadyLocked, report.noPermission, report.failed)
    if (report.locked > 0) {
        postInBackground(deps, settings, lockEmbed(deps.tr, settings.locale, actor, server, channelId, report.locked, report.skippedRoles, reason, unlock = false), gw::postModlog)
    }
    return report
}

/** Level (Mod) -> restore the channel's (or every server-wide) lock -> modlog embed when something was restored. */
suspend fun executeUnlock(
    deps: ModDeps,
    service: LockService,
    gw: LockGateway,
    actor: ModActor,
    settings: GuildSettings,
    channelId: Long?,
    server: Boolean,
): UnlockReport {
    requireMod(deps, settings.guildId, actor)
    if (server && channelId != null) throw ModException("err-lock-server-and-channel")
    val guild = settings.guildId
    val report: UnlockReport
    if (server) {
        val r = service.unlockServer(gw, guild, lockAudit(actor, "unlock server", null))
        report = UnlockReport(true, null, r.unlocked, 0, r.gone, r.partial)
    } else {
        val id = channelId ?: throw ModException.Discord("unlock without a channel")
        if (!gw.memberCanView(id, actor.userId)) throw ModException("err-lock-channel-unsupported")
        val r = service.unlockChannel(gw, guild, id, lockAudit(actor, "unlock", null))
        report = UnlockReport(
            false, id, if (r.status == UnlockStatus.UNLOCKED) 1 else 0, if (r.status == UnlockStatus.NOT_LOCKED) 1 else 0,
            if (r.status == UnlockStatus.CHANNEL_GONE) 1 else 0, if (r.status == UnlockStatus.PARTIAL) 1 else 0,
        )
    }
    log.info("unlock guild={} user={} server={} channel={} unlocked={} not_locked={} gone={} partial={}", guild, actor.userId, server, channelId, report.unlocked, report.notLocked, report.gone, report.partial)
    if (report.unlocked > 0) {
        postInBackground(deps, settings, lockEmbed(deps.tr, settings.locale, actor, server, channelId, report.unlocked, emptyList(), null, unlock = true), gw::postModlog)
    }
    return report
}

private fun roleMentions(ids: List<Long>) = ids.joinToString(" ") { "<@&$it>" }

/** The `/lock` confirmation for the moderator. */
fun lockReply(tr: Translator, loc: Locale, r: LockReport): String {
    val sb = StringBuilder()
    if (!r.server) {
        val args = mapOf("channel" to "<#${r.channelId}>")
        sb.append(tr.t(loc, if (r.locked > 0) "lock-done" else "lock-already", args))
    } else {
        sb.append(tr.t(loc, "lock-server-done", mapOf("locked" to r.locked)))
        if (r.alreadyLocked > 0) sb.append('\n').append(tr.t(loc, "lock-server-already", mapOf("n" to r.alreadyLocked)))
        if (r.noPermission > 0) sb.append('\n').append(tr.t(loc, "lock-server-no-permission", mapOf("n" to r.noPermission)))
        if (r.failed > 0) sb.append('\n').append(tr.t(loc, "lock-server-failed", mapOf("n" to r.failed)))
    }
    if (r.skippedRoles.isNotEmpty()) sb.append('\n').append(tr.t(loc, "lock-skipped-roles", mapOf("roles" to roleMentions(r.skippedRoles))))
    return sb.toString()
}

/** The `/unlock` confirmation for the moderator. */
fun unlockReply(tr: Translator, loc: Locale, r: UnlockReport): String {
    val sb = StringBuilder()
    if (!r.server) {
        val args = mapOf("channel" to "<#${r.channelId}>")
        sb.append(
            tr.t(
                loc,
                when {
                    r.unlocked > 0 -> "unlock-done"
                    r.gone > 0 -> "unlock-channel-gone"
                    r.partial > 0 -> "unlock-partial"
                    else -> "unlock-not-locked"
                },
                args,
            ),
        )
    } else {
        if (r.unlocked + r.gone + r.partial == 0) sb.append(tr.t(loc, "unlock-server-none"))
        else sb.append(tr.t(loc, "unlock-server-done", mapOf("unlocked" to r.unlocked)))
        if (r.gone > 0) sb.append('\n').append(tr.t(loc, "unlock-server-gone", mapOf("n" to r.gone)))
        if (r.partial > 0) sb.append('\n').append(tr.t(loc, "unlock-server-partial", mapOf("n" to r.partial)))
    }
    return sb.toString()
}

private val PUT_OVERWRITE = Route.put("channels/{channel_id}/permissions/{overwrite_id}")
private val DELETE_OVERWRITE = Route.delete("channels/{channel_id}/permissions/{overwrite_id}")

private val GET_CHANNEL = Route.get("channels/{channel_id}")

private const val UNKNOWN_CHANNEL = 10003

/** The JDA implementation for [guild]. */
class JdaLockGateway(private val jda: JDA, private val guild: Guild, private val member: Member? = null) : LockGateway {
    override val botUserId: Long get() = jda.selfUser.idLong

    override suspend fun roles(): Map<Long, RoleInfo> = guild.roleCache.associate { it.idLong to RoleInfo(it.positionRaw.toLong(), it.permissionsRaw) }

    private fun lockChannelOf(channel: GuildChannel): LockChannel? {
        if (channel !is IPermissionContainer) return null
        val overwrites = channel.permissionOverrides.map {
            OverwriteState(it.idLong, if (it.isRoleOverride) OverwriteTarget.ROLE else OverwriteTarget.MEMBER, it.allowedRaw, it.deniedRaw)
        }
        return LockChannel(channel.idLong, channel.name, guild.selfMember.getPermissions(channel), overwrites)
    }

    override suspend fun channel(channelId: Long): LockChannel? =
        (guild.getTextChannelById(channelId) ?: guild.getNewsChannelById(channelId) ?: guild.getForumChannelById(channelId) ?: guild.getMediaChannelById(channelId))
            ?.let { lockChannelOf(it) }

    override suspend fun lockableChannels(): List<LockChannel> =
        (guild.textChannels + guild.newsChannels + guild.forumChannels + guild.mediaChannels).mapNotNull { lockChannelOf(it) }

    /** [member] is the invoker (the member cache is off, so it cannot be looked up by id); without one (raid mode) there is nothing to check. */
    override suspend fun memberCanView(channelId: Long, userId: Long): Boolean {
        val m = member ?: return true
        val channel = guild.getGuildChannelById(channelId) ?: return false
        return m.hasPermission(channel, Permission.VIEW_CHANNEL)
    }

    override suspend fun freshOverwrites(channelId: Long): List<OverwriteState> = mapDiscord {
        val json = try {
            RestActionImpl<DataObject>(jda, GET_CHANNEL.compile(channelId.toString()), BiFunction { response, _ -> response.getObject() }).submit().await()
        } catch (e: ErrorResponseException) {
            if (e.response.code == 404) throw OverwriteGoneException(channelGone = true)
            throw e
        }
        val array = json.optArray("permission_overwrites").orElse(null)
        if (array == null) emptyList() else List(array.length()) {
            val o = array.getObject(it)
            OverwriteState(o.getUnsignedLong("id"), if (o.getInt("type") == 0) OverwriteTarget.ROLE else OverwriteTarget.MEMBER, o.getString("allow").toLong(), o.getString("deny").toLong())
        }
    }

    override suspend fun putOverwrite(channelId: Long, overwrite: OverwriteState, auditReason: String) = mapDiscord {
        val body = DataObject.empty()
            .put("allow", overwrite.allow.toString())
            .put("deny", overwrite.deny.toString())
            .put("type", if (overwrite.type == OverwriteTarget.ROLE) 0 else 1)
        try {
            AuditableRestActionImpl(
                jda, PUT_OVERWRITE.compile(channelId.toString(), overwrite.targetId.toString()), body,
                BiFunction<Response, Request<Unit>, Unit> { _, _ -> },
            ).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        } catch (e: ErrorResponseException) {
            if (e.response.code == 404) throw OverwriteGoneException(channelGone = e.errorCode == UNKNOWN_CHANNEL)
            throw e
        }
        Unit
    }

    override suspend fun deleteOverwrite(channelId: Long, targetId: Long, auditReason: String) = mapDiscord {
        try {
            AuditableRestActionImpl(
                jda, DELETE_OVERWRITE.compile(channelId.toString(), targetId.toString()),
                BiFunction<Response, Request<Unit>, Unit> { _, _ -> },
            ).reason(fitUtf16(auditReason, AUDIT_REASON_MAX)).submit().await()
        } catch (e: ErrorResponseException) {
            if (e.response.code != 404) throw e // the channel or the overwrite is already gone: restored either way
        }
        Unit
    }

    override suspend fun postModlog(channelId: Long, embed: MessageEmbed) {
        val channel = jda.getChannelById(MessageChannel::class.java, channelId)
            ?: throw IllegalStateException("log channel $channelId is not visible to the bot")
        channel.sendMessageEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
    }
}

private fun actorOf(cx: GuildCx) = ModActor(
    cx.member.idLong, cx.member.user.name, cx.member.roles.map { it.idLong }, net.polarsystems.polarbot.permissions.effectivePermissions(cx.member),
)

/** [executeLock] for the member who ran [cx]. */
suspend fun runLock(app: App, cx: GuildCx, channelId: Long?, reason: String?, server: Boolean): LockReport =
    executeLock(
        ModDeps(app.roles, app.modLog, app.tr, app.background), app.lockService, JdaLockGateway(app.jda, cx.guild, cx.member),
        actorOf(cx),
        cx.settings, channelId, reason, server,
    )

/** [executeUnlock] for the member who ran [cx]. */
suspend fun runUnlock(app: App, cx: GuildCx, channelId: Long?, server: Boolean): UnlockReport =
    executeUnlock(
        ModDeps(app.roles, app.modLog, app.tr, app.background), app.lockService, JdaLockGateway(app.jda, cx.guild, cx.member),
        actorOf(cx),
        cx.settings, channelId, server,
    )
