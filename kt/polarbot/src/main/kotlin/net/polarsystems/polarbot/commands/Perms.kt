package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.visibility.VisibilityService
import net.polarsystems.polarbot.web.OAuthState
import net.polarsystems.polarbot.web.STATE_TTL_SECS
import net.polarsystems.polarbot.web.authorizeUrl
import net.polarsystems.polarbot.web.signState
import org.slf4j.LoggerFactory

// /perms set|remove|list|authorize (Rust commands/perms.rs): map roles to bot permission levels.
// set/remove/authorize need Owner, list needs Admin (setupRequiredLevel). set and remove queue a command visibility sync;
// authorize hands out the OAuth link that enables it. With OAuth configured, replies carry a note about visibility.

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.perms")

/** Discord's message content limit. */
const val MESSAGE_MAX = 2000

/** The choices of the `level` option, in Rust's order: (shown name, value). */
val LEVEL_CHOICES: List<Pair<String, String>> =
    listOf("User" to "user", "Moderator" to "mod", "Admin" to "admin", "Owner" to "owner")

/** Rust `LevelChoice -> Level`. `null` for a value that is not one of the choices. */
fun levelFromChoice(value: String): Level? = when (value) {
    "user" -> Level.USER
    "mod" -> Level.MOD
    "admin" -> Level.ADMIN
    "owner" -> Level.OWNER
    else -> null
}

/** `@everyone` (role id == guild id) cannot get a level; it would apply to every member. */
fun validatePermsRole(guildId: Long, roleId: Long) {
    if (roleId == guildId) throw ModException("err-perms-everyone")
}

/** The role must belong to the guild (`err-perms-unknown-role`). */
fun checkRoleInGuild(belongs: Boolean, guildId: Long, roleId: Long) {
    if (!belongs) {
        log.warn("refusing role from another guild guild={} role={}", guildId, roleId)
        throw ModException("err-perms-unknown-role")
    }
}

/** A stale mapping (deleted role) can always be removed; any other role must be in the guild. */
fun removeNeedsGuildRole(mapped: List<Pair<Long, Level>>, roleId: Long): Boolean = mapped.none { it.first == roleId }

fun permsSetText(tr: Translator, loc: Locale, roleId: Long, level: Level): String =
    tr.t(loc, "perms-set", mapOf("role" to "<@&$roleId>", "level" to tr.t(loc, levelKey(level))))

fun permsRemovedText(tr: Translator, loc: Locale, roleId: Long): String =
    tr.t(loc, "perms-removed", mapOf("role" to "<@&$roleId>"))

/** The list, leaving room for [note] (appended by the caller with [withNote]). */
fun permsListText(tr: Translator, loc: Locale, mapped: List<Pair<Long, Level>>, note: String? = null): String {
    if (mapped.isEmpty()) return tr.t(loc, "perms-list-empty")
    val header = tr.t(loc, "perms-list")
    val noteLen = note?.let { it.codePointCount(0, it.length) + 2 } ?: 0
    val room = maxOf(0, MESSAGE_MAX - (header.codePointCount(0, header.length) + 1 + noteLen))
    return "$header\n${roleLevelLines(tr, loc, mapped, room)}"
}

/** `/perms authorize` without OAuth credentials: Rust's `visibility-not-configured` answer. */
fun permsAuthorizeText(tr: Translator, loc: Locale): String = tr.t(loc, "visibility-not-configured")

/** The OAuth authorize URL with a fresh signed state for ([guild], [user]), valid for [STATE_TTL_SECS] from [now]. */
fun authorizeLink(clientId: Long, publicUrl: String, key: ByteArray, guild: Long, user: Long, now: Long): String =
    authorizeUrl(clientId, publicUrl, signState(key, OAuthState(guild, user, now + STATE_TTL_SECS)), guild)

fun withNote(text: String, note: String?): String = if (note != null) "$text\n\n$note" else text

/**
 * A note about command visibility for `/perms` replies: re-authorize after a revoked token, or (with [hint]) a tip to
 * authorize once. `null` when OAuth is not configured or nothing needs saying.
 */
fun visibilityNote(vis: VisibilityService, oauth: OAuthRepo, tr: Translator, loc: Locale, guild: Long, hint: Boolean): String? {
    vis.secrets ?: return null
    if (vis.isRevoked(guild)) return tr.t(loc, "visibility-reauthorize")
    if (!hint) return null
    return try {
        if (oauth.guildOAuth(guild) == null) tr.t(loc, "visibility-hint-authorize") else null
    } catch (e: Exception) {
        log.warn("cannot read OAuth authorization guild={} error={}", guild, e.toString())
        null
    }
}

object PermsCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("perms", CommandDefs.desc("cmd-perms-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                SubcommandData("set", CommandDefs.desc("cmd-perms-set-desc")).addOptions(
                    OptionData(OptionType.ROLE, "role", CommandDefs.desc("cmd-perms-set-opt-role-desc"), true),
                    OptionData(OptionType.STRING, "level", CommandDefs.desc("cmd-perms-set-opt-level-desc"), true).also { o ->
                        for ((name, value) in LEVEL_CHOICES) o.addChoice(name, value)
                    },
                ),
                SubcommandData("remove", CommandDefs.desc("cmd-perms-remove-desc")).addOptions(
                    OptionData(OptionType.ROLE, "role", CommandDefs.desc("cmd-perms-remove-opt-role-desc"), true),
                ),
                SubcommandData("list", CommandDefs.desc("cmd-perms-list-desc")),
                SubcommandData("authorize", CommandDefs.desc("cmd-perms-authorize-desc")),
            ),
    )

    override fun handles(name: String): Boolean = name == "perms"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName
        val mapped = requireLevel(app, cx, setupRequiredLevel("perms", sub))
        val tr = app.tr
        val loc = cx.locale
        val text = when (sub) {
            "set" -> {
                val role = e.getOption("role")?.asLong ?: throw ModException.Discord("missing option `role`")
                val level = e.getOption("level")?.asString?.let(::levelFromChoice)
                    ?: throw ModException.Discord("invalid or missing option `level`")
                validatePermsRole(cx.guildId, role)
                checkRoleInGuild(cx.guild.getRoleById(role) != null, cx.guildId, role)
                dbIo { app.roles.setRoleLevel(cx.guildId, role, level) }
                log.info("role level changed guild={} user={} command=perms set role={} level={}", cx.guildId, e.user.idLong, role, level)
                app.visibility.requestSync(cx.guildId)
                withNote(permsSetText(tr, loc, role, level), dbIo { visibilityNote(app.visibility, app.oauth, tr, loc, cx.guildId, true) })
            }
            "remove" -> {
                val role = e.getOption("role")?.asLong ?: throw ModException.Discord("missing option `role`")
                if (removeNeedsGuildRole(mapped, role)) checkRoleInGuild(cx.guild.getRoleById(role) != null, cx.guildId, role)
                dbIo { app.roles.setRoleLevel(cx.guildId, role, null) }
                log.info("role level changed guild={} user={} command=perms remove role={}", cx.guildId, e.user.idLong, role)
                app.visibility.requestSync(cx.guildId)
                withNote(permsRemovedText(tr, loc, role), dbIo { visibilityNote(app.visibility, app.oauth, tr, loc, cx.guildId, true) })
            }
            "list" -> {
                val note = visibilityNote(app.visibility, app.oauth, tr, loc, cx.guildId, false)
                withNote(permsListText(tr, loc, mapped, note), note)
            }
            "authorize" -> when (val secrets = app.visibility.secrets) {
                null -> permsAuthorizeText(tr, loc)
                else -> {
                    val user = e.user.idLong
                    val url = authorizeLink(e.jda.selfUser.applicationIdLong, app.visibility.web.publicUrl, secrets.oauthKey, cx.guildId, user, nowUnix())
                    // The link (it carries the signed state) is never logged.
                    log.info("OAuth authorize link issued guild={} user={}", cx.guildId, user)
                    tr.t(loc, "visibility-authorize", mapOf("url" to url))
                }
            }
            else -> throw ModException.Discord("unknown /perms subcommand `$sub`")
        }
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}
