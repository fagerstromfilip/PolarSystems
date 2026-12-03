package net.polarsystems.polarbot.community

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.WELCOME_MESSAGE_MAX_CHARS
import net.polarsystems.polarbot.db.WelcomeRepo
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.community.Welcome")

/** The audit log reason of the welcome auto-role. */
const val WELCOME_AUDIT_REASON = "PolarBot welcome auto-role"

/** Discord's message length limit. */
private const val MESSAGE_MAX = 2000

/** A pending member is remembered this long (until they pass Membership Screening), at most [PENDING_MAX] of them. */
const val PENDING_TTL_MS = 24L * 60 * 60 * 1000
const val PENDING_MAX = 10_000

/** A welcome failure is logged at warn at most once per guild per this long; the rest at debug. */
const val WELCOME_FAILURE_LOG_INTERVAL_MS = 60L * 60 * 1000

private val PLACEHOLDER = Regex("\\{(user|server|count)}")

/** A rendered welcome message; [mentionsUser] is whether the template used `{user}` (then, and only then, the new member is pinged). */
data class RenderedWelcome(val text: String, val mentionsUser: Boolean)

/**
 * Fills the placeholders `{user}` (a mention of the member), `{server}` (the server's name) and `{count}` (the member count) in one
 * pass, so a server name containing `{user}` stays as it is. The text is cut to Discord's length.
 */
fun renderWelcome(template: String, user: Long, guildName: String, memberCount: Int): RenderedWelcome {
    val text = PLACEHOLDER.replace(template) {
        when (it.groupValues[1]) {
            "user" -> "<@$user>"
            "server" -> guildName
            else -> memberCount.toString()
        }
    }
    return RenderedWelcome(fitUtf16(text, MESSAGE_MAX), mentionsUser = PLACEHOLDER.findAll(template).any { it.groupValues[1] == "user" })
}

/** At most one warn per key per [intervalMs]. */
class FailureLimiter(private val intervalMs: Long = WELCOME_FAILURE_LOG_INTERVAL_MS, private val clock: () -> Long = System::currentTimeMillis) {
    private val last = ConcurrentHashMap<Long, Long>()

    /** True when [key] may be logged loudly now (and starts the quiet interval). */
    fun shouldLog(key: Long): Boolean {
        val now = clock()
        var allowed = false
        last.compute(key) { _, at ->
            if (at == null || now - at >= intervalMs) {
                allowed = true
                now
            } else {
                at
            }
        }
        return allowed
    }

    fun forget(key: Long) {
        last.remove(key)
    }
}

/**
 * Welcome message and auto-role (decision W1). On a member join (bots are skipped, and so is everything while raid mode is on:
 * no welcome spam and no role for raiders) the message is posted in the configured channel (the new member is pinged only when
 * the text uses `{user}`, nobody else ever) and the auto-role is given if the bot may (role checked against the bot's own
 * position and Manage Roles, never a role with a dangerous permission). A member still in Membership Screening (pending) gets the
 * message at once but the role only when they pass the screening ([onScreeningPassed]). A failure is never retried and logged at most once
 * per guild per hour. Everything slow runs in the caller's coroutine, never on the JDA thread.
 */
class WelcomeService(
    private val repo: WelcomeRepo,
    private val gateway: CommunityGateway,
    private val tr: Translator,
    /** Whether raid mode is on for the guild. */
    private val raidActive: suspend (Long) -> Boolean,
    private val limiter: FailureLimiter = FailureLimiter(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Members who joined while pending, (guild, user) to the time they stop counting; in insertion order, so the oldest go first. */
    private val pendingJoins = LinkedHashMap<Pair<Long, Long>, Long>()

    private fun rememberPending(guild: Long, user: Long) = synchronized(pendingJoins) {
        val now = clock()
        val key = guild to user
        pendingJoins.remove(key)
        pendingJoins[key] = now + PENDING_TTL_MS
        val it = pendingJoins.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (pendingJoins.size > PENDING_MAX || e.value <= now) it.remove() else break
        }
    }

    /**
     * A raw member update said [user]'s `pending` is now [pending]. True exactly once for a member remembered from a pending join whose
     * screening is now passed (the single-shot guard: they are forgotten). Memory only, so it is safe on JDA's thread.
     */
    fun screeningPassedUpdate(guild: Long, user: Long, pending: Boolean): Boolean {
        if (pending) return false
        val until = synchronized(pendingJoins) { pendingJoins.remove(guild to user) } ?: return false
        return until > clock()
    }

    private suspend fun <T> io(block: () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModException.Db(e)
    }

    private fun failure(guild: Long, what: String, e: Throwable) {
        if (limiter.shouldLog(guild)) {
            log.warn("welcome {} failed guild={} error={} (further failures in this server are logged quietly for an hour)", what, guild, e.toString())
        } else {
            log.debug("welcome {} failed guild={} error={}", what, guild, e.toString())
        }
    }

    /** The bot left [guild]. */
    fun forget(guild: Long) = limiter.forget(guild)

    /** A member joined [guild]; [pending] is whether they still have to pass Membership Screening. Never throws except for cancellation. */
    suspend fun onJoin(guild: Long, user: Long, isBot: Boolean, pending: Boolean = false) {
        if (isBot) return
        if (pending) rememberPending(guild, user)
        val settings = try {
            io { repo.settings(guild) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(guild, "settings read", e)
            return
        }
        val target = settings.postTarget
        val autorole = settings.autoroleId?.takeUnless { pending }
        if (target == null && autorole == null) return
        if (!raidAllows(guild)) return
        if (target != null) {
            try {
                val info = gateway.guildInfo(guild)
                if (info != null) {
                    val r = renderWelcome(target.second, user, info.name, info.memberCount)
                    gateway.postWelcome(target.first, r.text, if (r.mentionsUser) user else null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(guild, "message", e)
            }
        }
        if (autorole != null) giveAutorole(guild, user, autorole)
    }

    /** A pending member of [guild] passed Membership Screening: they get the auto-role now (same raid mode, hierarchy and dangerous-permission checks as a join). */
    suspend fun onScreeningPassed(guild: Long, user: Long, isBot: Boolean) {
        if (isBot) return
        val autorole = try {
            io { repo.settings(guild).autoroleId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(guild, "settings read", e)
            return
        } ?: return
        if (!raidAllows(guild)) return
        giveAutorole(guild, user, autorole)
    }

    /** False when raid mode is on, or unknown (fails closed: nobody is welcomed on a guess). */
    private suspend fun raidAllows(guild: Long): Boolean {
        try {
            if (raidActive(guild)) {
                log.debug("welcome skipped: raid mode is on guild={}", guild)
                return false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Unknown whether raid mode is on: do nothing rather than welcome a raider.
            failure(guild, "raid mode check", e)
            return false
        }
        return true
    }

    private suspend fun giveAutorole(guild: Long, user: Long, autorole: Long) {
        try {
            val view = gateway.rolesView(guild, fresh = false)
            if (view != null) {
                val problem = roleProblem(guild, autorole, view)
                if (problem != null) throw IllegalStateException("the auto-role cannot be given: $problem")
                gateway.addRole(guild, user, autorole, WELCOME_AUDIT_REASON)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(guild, "auto-role", e)
        }
    }

    // ---- /welcome ----

    /** `/welcome set`: stores [message] for [channel] and turns the welcome message on. Returns the reply text. */
    suspend fun set(guild: Long, channel: Long, message: String, loc: Locale = Locale.EN): String {
        val m = message.trim()
        if (m.isEmpty() || m.codePointCount(0, m.length) > WELCOME_MESSAGE_MAX_CHARS) throw ModException("err-welcome-message-length")
        if (!gateway.canPost(guild, channel)) throw ModException("err-welcome-channel-no-access")
        io { repo.set(guild, channel, m) }
        val head = tr.t(loc, "welcome-set-done", mapOf("channel" to "<#$channel>"))
        return if (PLACEHOLDER.findAll(m).any { it.groupValues[1] == "user" }) head + " " + tr.t(loc, "welcome-set-ping") else head
    }

    /** `/welcome off`. */
    suspend fun off(guild: Long, loc: Locale = Locale.EN): String =
        tr.t(loc, if (io { repo.disable(guild) }) "welcome-off-done" else "welcome-off-already")

    /**
     * `/welcome test`: how the message looks for [user], for the caller only (nothing is posted), and what is configured.
     * Mentions in the reply never ping (the caller sends it with mentions disabled).
     */
    suspend fun test(guild: Long, user: Long, loc: Locale = Locale.EN): String {
        val s = io { repo.settings(guild) }
        val info = gateway.guildInfo(guild) ?: throw ModException.Discord("guild $guild is not available")
        val lines = ArrayList<String>()
        if (s.channelId != null && s.message != null) {
            val r = renderWelcome(s.message, user, info.name, info.memberCount)
            lines += tr.t(loc, "welcome-test-header")
            lines += r.text
            lines += tr.t(loc, if (s.enabled) "welcome-test-target" else "welcome-test-off", mapOf("channel" to "<#${s.channelId}>"))
            if (s.enabled && !gateway.canPost(guild, s.channelId)) lines += tr.t(loc, "welcome-test-no-access", mapOf("channel" to "<#${s.channelId}>"))
        } else {
            lines += tr.t(loc, "welcome-test-none")
        }
        lines += if (s.autoroleId != null) tr.t(loc, "welcome-test-autorole", mapOf("role" to "<@&${s.autoroleId}>")) else tr.t(loc, "welcome-test-no-autorole")
        return lines.joinToString("\n")
    }

    /** `/welcome autorole`: [role] must be a role the bot may hand out (see [roleProblem]). */
    suspend fun setAutorole(guild: Long, role: Long, loc: Locale = Locale.EN): String {
        val view = gateway.rolesView(guild, fresh = true) ?: throw ModException.Discord("guild $guild is not available")
        requireAssignable(guild, role, view)
        io { repo.setAutorole(guild, role) }
        return tr.t(loc, "welcome-autorole-done", mapOf("role" to "<@&$role>"))
    }

    /** `/welcome autorole-off`. */
    suspend fun clearAutorole(guild: Long, loc: Locale = Locale.EN): String {
        val had = io { repo.settings(guild).autoroleId != null }
        io { repo.setAutorole(guild, null) }
        return tr.t(loc, if (had) "welcome-autorole-off-done" else "welcome-autorole-off-already")
    }
}
