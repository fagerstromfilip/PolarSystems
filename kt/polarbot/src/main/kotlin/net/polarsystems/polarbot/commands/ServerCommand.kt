package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.moderation.callerLevelFor
import net.polarsystems.polarbot.permissions.effectivePermissions
import net.polarsystems.polarbot.db.GameLogRepo
import net.polarsystems.polarbot.db.GameLogType
import net.polarsystems.polarbot.game.GameService
import net.polarsystems.polarbot.game.IconImage
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.proto.ControlAction

// /server status|start|stop|restart|setup|remove (0.8.0): the game servers PolarManager knows, controlled from Discord.

val SERVER_SUBCOMMANDS: List<String> = listOf("status", "start", "stop", "restart", "setup", "remove", "unlink", "logs", "create", "version", "channel", "icon", "address")

/** The level a `/server` subcommand needs: Mod reads the status, Admin changes anything; Owner for anything unknown (fail closed). */
fun serverRequiredLevel(sub: String?): Level = when (sub) {
    "status" -> Level.MOD
    "start", "stop", "restart", "setup", "remove", "unlink", "logs", "create", "version", "channel", "icon", "address" -> Level.ADMIN
    else -> Level.OWNER
}

val RELEASE_CHANNELS = listOf("stable", "staging", "nightly", "rawhide")
private fun channelOption(required: Boolean) = OptionData(OptionType.STRING, "channel", CommandDefs.desc("cmd-server-channel-opt-channel-desc"), required).addChoices(RELEASE_CHANNELS.map { net.dv8tion.jda.api.interactions.commands.Command.Choice(it, it) })

private fun game(required: Boolean) = OptionData(OptionType.STRING, "game", CommandDefs.desc("cmd-server-opt-game-desc"), required).setMinLength(1).setMaxLength(32)

object ServerCommand : GuildCommand {
    private fun sub(name: String, vararg options: OptionData) = SubcommandData(name, CommandDefs.desc("cmd-server-$name-desc")).addOptions(*options)

    override val data: List<CommandData> = listOf(
        Jda.slash("server", CommandDefs.desc("cmd-server-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                sub("status", game(false)),
                sub("start", game(true)),
                sub("stop", game(true)),
                sub("restart", game(true)),
                sub("setup", game(false), OptionData(OptionType.BOOLEAN, "public", CommandDefs.desc("cmd-server-setup-opt-public-desc"), false)),
                sub("remove", game(false), OptionData(OptionType.BOOLEAN, "delete-channels", CommandDefs.desc("cmd-server-remove-opt-delete-desc"), false)),
                sub("unlink"),
                sub(
                    "logs",
                    OptionData(OptionType.STRING, "event", CommandDefs.desc("cmd-server-logs-opt-event-desc"), false)
                        .addChoices(GameLogType.entries.map { net.dv8tion.jda.api.interactions.commands.Command.Choice(it.id, it.id) }),
                    OptionData(OptionType.BOOLEAN, "enabled", CommandDefs.desc("cmd-server-logs-opt-enabled-desc"), false),
                ),
                sub(
                    "create",
                    OptionData(OptionType.STRING, "name", CommandDefs.desc("cmd-server-create-opt-name-desc"), true).setMinLength(1).setMaxLength(32),
                    OptionData(OptionType.STRING, "type", CommandDefs.desc("cmd-server-create-opt-type-desc"), false).addChoice("Paper (Minecraft)", "paper"),
                    OptionData(OptionType.STRING, "version", CommandDefs.desc("cmd-server-create-opt-version-desc"), false).setMaxLength(16),
                    OptionData(OptionType.INTEGER, "memory", CommandDefs.desc("cmd-server-create-opt-memory-desc"), false).setRequiredRange(1, 16),
                    channelOption(false),
                    OptionData(OptionType.ATTACHMENT, "image", CommandDefs.desc("cmd-server-create-opt-image-desc"), false),
                ),
                sub("version", game(true), OptionData(OptionType.STRING, "version", CommandDefs.desc("cmd-server-version-opt-version-desc"), true).setMaxLength(16)),
                sub("channel", game(true), channelOption(true)),
                sub("address", game(true), OptionData(OptionType.STRING, "address", CommandDefs.desc("cmd-server-address-opt-address-desc"), true).setMinLength(1).setMaxLength(64)),
                sub("icon", game(true), OptionData(OptionType.ATTACHMENT, "image", CommandDefs.desc("cmd-server-icon-opt-image-desc"), true)),
            ),
    )

    override fun handles(name: String): Boolean = name == "server"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName ?: throw ModException.Discord("no subcommand")
        val roles = requireLevel(app, cx, serverRequiredLevel(sub))
        val service: GameService = app.game ?: throw ModException("err-game-disabled")
        val game = e.getOption("game")?.asString
        val version = e.getOption("version")?.asString?.trim()?.lowercase()
        val channel = e.getOption("channel")?.asString?.takeIf { it in RELEASE_CHANNELS }
        fun confirm(key: String, args: Map<String, String>, button: String, action: ServerAction) {
            val id = pendingAction(cx.guildId, e.user.idLong, action)
            e.hook.editOriginal(app.tr.t(cx.locale, key, args)).setComponents(ActionRow.of(Button.danger(id, app.tr.t(cx.locale, button)))).setAllowedMentions(emptyList()).submit()
        }
        when (sub) {
            "create" -> {
                // Nothing is created yet: the Admin sees what will be created and confirms with the button (which also accepts the EULA).
                val name = e.getOption("name")!!.asString.trim().lowercase()
                val v = version ?: "latest"
                val gb = e.getOption("memory")?.asInt ?: 4
                if (!CREATE_NAME.matches(name) || !CREATE_VERSION.matches(v)) throw ModException("err-game-create-bad")
                val icon = e.getOption("image")?.asAttachment?.let { IconImage.decode(IconImage.download(it.url, it.contentType, it.size)) }
                confirm("game-create-confirm", mapOf("name" to name, "version" to v, "memory" to gb.toString(), "channel" to (channel ?: "-"), "icon" to if (icon != null) "yes" else "no"), "game-create-button") { s, g, u, n -> s.create(g, u, n, name, v, gb, channel, icon) }
                return
            }
            "version" -> {
                val v = version!!
                if (!CREATE_VERSION.matches(v)) throw ModException("err-game-create-bad")
                confirm("game-version-confirm", mapOf("game" to game!!, "version" to v), "game-version-button") { s, g, u, n -> s.setVersion(g, u, n, game, v) }
                return
            }
            "channel" -> {
                val c = channel ?: throw ModException("err-game-create-bad")
                confirm("game-channel-confirm", mapOf("game" to game!!, "channel" to c), "game-channel-button") { s, g, u, n -> s.setChannel(g, u, n, game, c) }
                return
            }
        }
        val text = when (sub) {
            "status" -> service.status(cx.guildId, game)
            "start" -> service.control(cx.guildId, game!!, ControlAction.START)
            "stop" -> service.control(cx.guildId, game!!, ControlAction.STOP)
            "restart" -> service.control(cx.guildId, game!!, ControlAction.RESTART)
            "setup" -> service.setup(
                cx.guildId, game, e.getOption("public")?.asBoolean,
                roles.filter { it.second >= Level.MOD }.map { it.first }, roles.filter { it.second >= Level.ADMIN }.map { it.first },
            )
            "logs" -> service.logSettings(
                cx.guildId, e.getOption("event")?.asString?.let { GameLogType.of(it) }, e.getOption("enabled")?.asBoolean, GameLogRepo(app.db),
            )
            "unlink" -> (app.links ?: throw ModException("err-link-not-enabled")).unlink(cx.guildId, e.user.idLong)
                ?.let { app.tr.t(cx.locale, "game-unlink-done", mapOf("manager" to it)) } ?: app.tr.t(cx.locale, "game-unlink-none")
            "icon" -> e.getOption("image")!!.asAttachment.let { a ->
                service.setIcon(cx.guildId, e.user.idLong, e.user.effectiveName, game!!, IconImage.decode(IconImage.download(a.url, a.contentType, a.size)))
            }
            "address" -> service.setAddress(cx.guildId, e.user.idLong, e.user.effectiveName, game!!, e.getOption("address")!!.asString)
            "remove" -> service.remove(cx.guildId, game, e.getOption("delete-channels")?.asBoolean ?: false)
            else -> throw ModException.Discord("unknown /server subcommand `$sub`")
        }
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}

const val SERVER_ACT_PREFIX = "srvact:"
private val CREATE_NAME = Regex("[a-z0-9][a-z0-9-]{0,31}")
private val CREATE_VERSION = Regex("latest|[0-9]{1,3}(\\.[0-9]{1,3}){1,2}")

/** What a confirm button does once an Admin presses it (already validated; the uploaded icon, if any, is inside). */
typealias ServerAction = suspend (GameService, Long, Long, String) -> String

private class Pending(val guild: Long, val user: Long, val expires: Long, val action: ServerAction)
private val pending = java.util.concurrent.ConcurrentHashMap<String, Pending>()
private val rng = java.security.SecureRandom()
private const val PENDING_PER_GUILD = 20
private const val PENDING_MAX = 500
private const val PENDING_MS = 10 * 60_000L

/** Remembers [action] for [user] for ten minutes; the button carries only `srvact:<user>:<token>`. */
internal fun pendingAction(guild: Long, user: Long, action: ServerAction, now: Long = System.currentTimeMillis()): String {
    pending.entries.removeIf { it.value.expires < now }
    // Over a cap, the oldest go (never everything): one guild's spam can only push out its own buttons first.
    fun trim(max: Int, mine: Boolean) {
        val all = pending.entries.filter { !mine || it.value.guild == guild }
        all.sortedBy { it.value.expires }.take((all.size - max + 1).coerceAtLeast(0)).forEach { pending.remove(it.key) }
    }
    trim(PENDING_PER_GUILD, true)
    trim(PENDING_MAX, false)
    val token = java.math.BigInteger(64, rng).toString(36)
    pending[token] = Pending(guild, user, now + PENDING_MS, action)
    return "$SERVER_ACT_PREFIX$user:$token"
}

/** The press of a confirm button: only the Admin who ran the command, only once, and only still an Admin, does it. */
suspend fun handleServerPress(app: App, event: ButtonInteractionEvent) {
    val guild = event.guild ?: return
    val member = event.member ?: return
    val locale = Locale.fromDiscordOrDefault(event.guildLocale.locale)
    fun reply(key: String) = event.reply(app.tr.t(locale, key)).setEphemeral(true).submit()
    val p = event.componentId.removePrefix(SERVER_ACT_PREFIX).split(":")
    val user = p.getOrNull(0)?.toLongOrNull()
    if (p.size != 2 || user == null) { reply("err-game-create-bad").await(); return }
    if (event.user.idLong != user) { reply("game-create-not-yours").await(); return }
    val action = pending.remove(p[1])?.takeIf { it.user == user && it.expires >= System.currentTimeMillis() }?.action
    if (action == null) { reply("game-action-expired").await(); return }
    event.deferEdit().submit().await()
    val text = try {
        val (level, _) = callerLevelFor(app.roles, guild.idLong, effectivePermissions(member), member.roles.map { it.idLong })
        checkRequiredLevel(level, Level.ADMIN)
        action(app.game ?: throw ModException("err-game-disabled"), guild.idLong, user, event.user.effectiveName)
    } catch (e: ModException) {
        app.tr.t(locale, e.key, e.args)
    }
    event.hook.editOriginal(text).setComponents().setAllowedMentions(emptyList()).submit().await()
}

// /verify code: and /unverify (0.8.0): `/verify` finishes the link a game started (the game shows a code), `/unverify` removes the link of
// the user's Discord account; everyone may use both. /link polarmanager code: (Admin) redeems the code `polarmanager link bot` printed on the
// server: that PolarManager and this Discord server then talk directly.

/** The level a `/link` subcommand needs; Owner for anything unknown (fail closed). */
fun linkRequiredLevel(sub: String?): Level = when (sub) {
    "polarmanager" -> Level.ADMIN
    else -> Level.OWNER
}

object VerifyCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("verify", CommandDefs.desc("cmd-verify-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addOptions(OptionData(OptionType.STRING, "code", CommandDefs.desc("cmd-verify-opt-code-desc"), true).setMinLength(10).setMaxLength(10)),
        Jda.slash("unverify", CommandDefs.desc("cmd-unverify-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL),
    )

    override fun handles(name: String): Boolean = name == "verify" || name == "unverify"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val game = app.game ?: throw ModException("err-game-disabled")
        val text = if (e.name == "verify") {
            game.link(cx.guildId, e.user.idLong, e.user.effectiveName, e.getOption("code")?.asString ?: throw ModException.Discord("missing option `code`"))
        } else game.unlink(cx.guildId, e.user.idLong)
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}

object LinkCommand : GuildCommand {
    override val data: List<CommandData> = listOf(
        Jda.slash("link", CommandDefs.desc("cmd-link-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(SubcommandData("polarmanager", CommandDefs.desc("cmd-link-polarmanager-desc"))
                .addOptions(OptionData(OptionType.STRING, "code", CommandDefs.desc("cmd-link-polarmanager-opt-code-desc"), true).setMinLength(12).setMaxLength(20))),
    )

    override fun handles(name: String): Boolean = name == "link"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName ?: throw ModException.Discord("no subcommand")
        requireLevel(app, cx, linkRequiredLevel(sub))
        val code = e.getOption("code")?.asString ?: throw ModException.Discord("missing option `code`")
        val text = when (sub) {
            "polarmanager" -> {
                val links = app.links ?: throw ModException("err-link-not-enabled")
                if (links.linked(cx.guildId)) throw ModException("err-link-already")
                val hook = e.hook
                when (val r = links.pairings.redeem(cx.guildId, cx.guild.name, e.user.idLong, code) { later ->
                    hook.editOriginal(later).setAllowedMentions(emptyList()).submit().await()
                }) {
                    is net.polarsystems.polarbot.link.Redeem.Ok -> app.tr.t(cx.locale, "game-pair-waiting", mapOf("manager" to r.managerName, "caps" to r.grant.joinToString(", ") { it.wire }.ifEmpty { "nothing" }))
                    net.polarsystems.polarbot.link.Redeem.Invalid -> throw ModException("err-pair-invalid")
                    net.polarsystems.polarbot.link.Redeem.TooMany -> throw ModException("err-pair-toomany")
                }
            }
            else -> throw ModException.Discord("unknown /link subcommand `$sub`")
        }
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}
