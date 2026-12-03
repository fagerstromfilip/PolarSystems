package net.polarsystems.polarbot.community

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.ROLE_MENU_DESCRIPTION_MAX
import net.polarsystems.polarbot.db.ROLE_MENU_LABEL_MAX
import net.polarsystems.polarbot.db.ROLE_MENU_MAX_ROLES
import net.polarsystems.polarbot.db.ROLE_MENU_TITLE_MAX
import net.polarsystems.polarbot.db.RoleAdd
import net.polarsystems.polarbot.db.RoleMenu
import net.polarsystems.polarbot.db.RoleMenusRepo
import net.polarsystems.polarbot.moderation.AUDIT_REASON_MAX
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.truncateChars
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.community.RoleMenu")

/** Prefix of every role menu button custom id (`rolemenu:<guild id>:<role id>`); the interaction router in `Bot` dispatches on it. */
const val ROLE_MENU_ID_PREFIX = "rolemenu:"

/** The custom id of a menu's button for [role]: it carries the guild, so a menu copied into another guild is refused. */
fun roleMenuCustomId(guild: Long, role: Long): String = "$ROLE_MENU_ID_PREFIX$guild:$role"

private fun positiveId(digits: String): Long? {
    if (digits.isEmpty() || digits.length > 19 || digits.startsWith('0') || !digits.all { it in '0'..'9' }) return null
    return digits.toLongOrNull()
}

/** The (guild id, role id) in a role menu custom id; `null` for anything that is not exactly `rolemenu:<positive decimal>:<positive decimal>`. */
fun parseRoleMenuCustomId(customId: String): Pair<Long, Long>? {
    if (!customId.startsWith(ROLE_MENU_ID_PREFIX)) return null
    val parts = customId.removePrefix(ROLE_MENU_ID_PREFIX).split(':')
    if (parts.size != 2) return null
    return (positiveId(parts[0]) ?: return null) to (positiveId(parts[1]) ?: return null)
}

private val LINK = Regex("^https?://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/channels/(\\d{1,19})/(\\d{1,19})/(\\d{1,19})$")
private val DIGITS = Regex("^\\d{1,19}$")

/** A menu's message given as its id or its jump link: the message id, plus the guild the link names (`null` for a bare id). `null`: neither. */
fun parseMessageRef(text: String): Pair<Long?, Long>? {
    val t = text.trim()
    DIGITS.matchEntire(t)?.let { m -> return t.toLongOrNull()?.takeIf { it > 0 }?.let { null to it } }
    val m = LINK.matchEntire(t) ?: return null
    val guild = m.groupValues[1].toLongOrNull() ?: return null
    val message = m.groupValues[3].toLongOrNull()?.takeIf { it > 0 } ?: return null
    return guild to message
}

/** A member can press a menu button once per this long (a role change is several Discord calls). */
const val ROLE_MENU_PRESS_COOLDOWN_MS = 3_000L

private const val PRESS_TRACK_MAX = 10_000

/** What a member's choice changed. */
data class MenuOutcome(val added: List<Long>, val removed: List<Long>, val failed: List<Long>)

/**
 * Role menus (decision R1, ruling V1). Admins make a menu (`create`), add and remove roles; the menu has one button per role (up to 25,
 * five rows of five) and a press toggles just that role for the presser: added when they lack it, removed when they have it (no other
 * role is ever touched). Roles above the bot or with a dangerous permission are refused when added, and checked again when a press adds a role.
 * The menu is addressed by guild AND message, the custom id carries the guild, and only messages written by the bot count.
 * A press is acknowledged first (Discord's 3 s), the work follows, the answer is an ephemeral follow-up. Every change has an audit reason.
 */
class RoleMenuService(
    private val repo: RoleMenusRepo,
    private val gateway: CommunityGateway,
    private val tr: Translator,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** When each user last pressed a menu button (at most [PRESS_TRACK_MAX] entries; old ones are dropped). */
    private val lastPress = LinkedHashMap<Long, Long>()

    /** True (and records the press) when [user] may press now; false inside the [ROLE_MENU_PRESS_COOLDOWN_MS] after their last allowed press. */
    private fun pressAllowed(user: Long): Boolean = synchronized(lastPress) {
        val now = clock()
        val last = lastPress[user]
        if (last != null && now - last < ROLE_MENU_PRESS_COOLDOWN_MS) return false
        lastPress.remove(user)
        lastPress[user] = now
        if (lastPress.size > PRESS_TRACK_MAX) {
            // Oldest first; entries past their cooldown mean nothing, and the rest go only while the map is over its bound.
            val it = lastPress.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (lastPress.size > PRESS_TRACK_MAX || now - e.value >= ROLE_MENU_PRESS_COOLDOWN_MS) it.remove() else break
            }
        }
        true
    }

    private suspend fun <T> io(block: () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModException.Db(e)
    }

    /** The menu of [guild] on [message]; `err-rolemenu-not-found` when there is none. */
    private suspend fun loadMenu(guild: Long, message: Long): RoleMenu = io { repo.menu(guild, message) } ?: throw ModException("err-rolemenu-not-found")

    /** Re-renders the menu's message from the database; a message that is gone deletes the menu. */
    private suspend fun rerender(guild: Long, message: Long) {
        val m = loadMenu(guild, message)
        if (!gateway.editMenu(m)) {
            io { repo.deleteMenu(guild, message) }
            throw ModException("err-rolemenu-message-gone")
        }
    }

    /** `/rolemenu create`: posts an (empty) menu in [channel] and stores it; returns the reply text. */
    suspend fun create(guild: Long, channel: Long, title: String, description: String?, loc: Locale = Locale.EN): String {
        val t = title.trim()
        val d = description?.trim()?.takeIf { it.isNotEmpty() }
        if (t.isEmpty() || t.codePointCount(0, t.length) > ROLE_MENU_TITLE_MAX) throw ModException("err-rolemenu-text")
        if (d != null && d.codePointCount(0, d.length) > ROLE_MENU_DESCRIPTION_MAX) throw ModException("err-rolemenu-text")
        if (!gateway.canPost(guild, channel)) throw ModException("err-rolemenu-channel-no-access")
        val posted = gateway.postMenu(channel, RoleMenu(guild, channel, 0, t, d, emptyList()))
        try {
            io { repo.create(guild, channel, posted, t, d) }
        } catch (e: ModException) {
            log.warn("a role menu was posted but not stored guild={} channel={} message={}", guild, channel, posted)
            throw e
        }
        log.info("role menu created guild={} channel={} message={}", guild, channel, posted)
        return tr.t(loc, "rolemenu-created", mapOf("link" to "https://discord.com/channels/$guild/$channel/$posted", "id" to posted.toString()))
    }

    /**
     * `/rolemenu add`: adds [role] (named [roleName]) to the menu on [message]; an existing entry only gets the new label and emoji.
     * [emoji] is already normalized (a Unicode emoji or `<:name:id>`). Returns the reply text.
     */
    suspend fun add(guild: Long, message: Long, role: Long, roleName: String, label: String?, emoji: String?, loc: Locale = Locale.EN): String {
        val before = loadMenu(guild, message)
        val view = gateway.rolesView(guild, fresh = true) ?: throw ModException.Discord("guild $guild is not available")
        requireAssignable(guild, role, view)
        val text = label?.trim()?.takeIf { it.isNotEmpty() } ?: roleName.trim().ifEmpty { "role" }
        val shown = truncateChars(text, ROLE_MENU_LABEL_MAX)
        val result = io { repo.addRole(guild, message, role, shown, emoji) }
        when (result) {
            RoleAdd.NO_MENU -> throw ModException("err-rolemenu-not-found")
            RoleAdd.FULL -> throw ModException("err-rolemenu-full")
            RoleAdd.ADDED, RoleAdd.UPDATED -> Unit
        }
        rerender(guild, message)
        log.info("role menu changed guild={} message={} role={} change={}", guild, message, role, result)
        return if (result == RoleAdd.UPDATED) {
            tr.t(loc, "rolemenu-updated", mapOf("role" to "<@&$role>"))
        } else {
            tr.t(loc, "rolemenu-added", mapOf("role" to "<@&$role>", "n" to (before.roles.size + 1).toLong(), "max" to ROLE_MENU_MAX_ROLES.toLong()))
        }
    }

    /** `/rolemenu remove`: takes [role] out of the menu on [message]. Returns the reply text. */
    suspend fun remove(guild: Long, message: Long, role: Long, loc: Locale = Locale.EN): String {
        loadMenu(guild, message)
        if (!io { repo.removeRole(guild, message, role) }) throw ModException("err-rolemenu-role-not-in-menu")
        rerender(guild, message)
        log.info("role menu changed guild={} message={} role={} change=removed", guild, message, role)
        return tr.t(loc, "rolemenu-removed", mapOf("role" to "<@&$role>"))
    }

    /** Handles one button press; never throws except for cancellation. Errors go to the member as an ephemeral follow-up. */
    suspend fun handlePress(press: SimplePress) {
        if (!press.acknowledge()) return
        try {
            val presser = press.userId
            if (presser != null && !pressAllowed(presser)) {
                press.followup(tr.t(Locale.EN, "rolemenu-slow-down"))
                return
            }
            val outcome = apply(press)
            press.followup(summary(outcome))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val mod = e as? ModException ?: ModException.Db(e)
            if (mod is ModException.Discord || mod is ModException.Db) {
                log.error("role menu press failed guild={}", press.guildId, e)
            } else {
                log.info("role menu press rejected guild={} user={} key={}", press.guildId, press.userId, mod.key)
            }
            try {
                press.followup(tr.t(Locale.EN, mod.key, mod.args))
            } catch (e2: CancellationException) {
                throw e2
            } catch (e2: Exception) {
                log.warn("could not answer a role menu press: {}", e2.toString())
            }
        }
    }

    /** Toggles the pressed button's role for the presser: added when they lack it, removed when they have it. No other role is touched. */
    private suspend fun apply(press: SimplePress): MenuOutcome {
        val guild = press.guildId ?: throw ModException("err-guild-only")
        val user = press.userId ?: throw ModException("err-guild-only")
        val (idGuild, role) = parseRoleMenuCustomId(press.customId) ?: throw ModException("err-rolemenu-invalid")
        if (idGuild != guild) throw ModException("err-rolemenu-wrong-guild")
        if (press.messageAuthorId != gateway.botUserId) throw ModException("err-rolemenu-invalid")
        val menu = loadMenu(guild, press.messageId)
        // Only roles of this menu count: a button of a role that has been taken out of the menu does nothing.
        if (menu.roles.none { it.role == role }) throw ModException("err-rolemenu-role-not-in-menu")
        val current = gateway.memberRoleIds(guild, user) ?: return MenuOutcome(emptyList(), emptyList(), emptyList())
        val reason = truncateChars("PolarBot role menu \"${menu.title}\" used by ${press.userName}", AUDIT_REASON_MAX)
        val added = ArrayList<Long>()
        val removed = ArrayList<Long>()
        val failed = ArrayList<Long>()
        if (role in current) {
            if (attempt(guild, role) { gateway.removeRole(guild, user, role, reason) }) removed += role else failed += role
        } else {
            // The role was checked when it was added; it may have changed since (new permissions, the bot's role moved).
            val view = gateway.rolesView(guild, fresh = false)
            if (view == null || roleProblem(guild, role, view) != null) {
                failed += role
            } else if (attempt(guild, role) { gateway.addRole(guild, user, role, reason) }) {
                added += role
            } else {
                failed += role
            }
        }
        log.info("role menu used guild={} message={} user={} added={} removed={} failed={}", guild, menu.message, user, added.size, removed.size, failed.size)
        return MenuOutcome(added, removed, failed)
    }

    private suspend fun attempt(guild: Long, role: Long, call: suspend () -> Unit): Boolean = try {
        call()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("role menu change refused guild={} role={} error={}", guild, role, e.toString())
        false
    }

    private fun summary(o: MenuOutcome, loc: Locale = Locale.EN): String {
        fun roles(ids: List<Long>) = ids.joinToString(" ") { "<@&$it>" }
        val lines = ArrayList<String>()
        if (o.added.isNotEmpty()) lines += tr.t(loc, "rolemenu-result-added", mapOf("roles" to roles(o.added)))
        if (o.removed.isNotEmpty()) lines += tr.t(loc, "rolemenu-result-removed", mapOf("roles" to roles(o.removed)))
        if (o.failed.isNotEmpty()) lines += tr.t(loc, "rolemenu-result-failed", mapOf("roles" to roles(o.failed)))
        if (lines.isEmpty()) lines += tr.t(loc, "rolemenu-result-nothing")
        return lines.joinToString("\n")
    }
}
