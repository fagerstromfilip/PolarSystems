package net.polarsystems.polarbot.commands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.App
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.commands.`fun`.FunCommands
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.moderation.ModException
import org.slf4j.LoggerFactory
import org.slf4j.event.Level as LogLevel

/**
 * A command everyone may use, wherever PolarBot is installed (a guild, a DM, or a user install):
 * handled before any guild lookup (so also in a DM with the bot, whatever the command's registered contexts allow;
 * Discord only offers it where those say so). Mirrors the Rust modules behind `commands::is_open`.
 *
 * To add one: implement this (the definitions in [data] must match `kt/testdata/commands.json`),
 * and add an instance to [Commands.open]. The handler must acknowledge the interaction itself
 * (reply or defer); an exception that escapes it is answered with `err-internal` if it did not.
 */
interface OpenCommand {
    /** The command definitions this handler owns (slash and context-menu commands). */
    val data: List<CommandData>

    fun handles(name: String): Boolean

    suspend fun handle(app: App, event: GenericCommandInteractionEvent)
}

/** What a guild command gets: the interaction, its guild, and that guild's settings (loaded by the router). */
data class GuildCx(
    val event: GenericCommandInteractionEvent,
    val guildId: Long,
    val settings: GuildSettings,
    val locale: Locale,
) {
    val guild: Guild get() = requireNotNull(event.guild) { "guild command outside a guild" }
    val member: Member get() = requireNotNull(event.member) { "guild command without a member" }
}

/** What a DM-capable guild command gets in a DM with the bot: no guild, default settings (English). Rust `DmCx`. */
data class DmCx(val event: GenericCommandInteractionEvent, val locale: Locale)

/**
 * A command that needs a guild (Rust `CommandCx` commands): the router defers the reply ephemerally,
 * loads the guild's settings and calls [handle]. Everything is answered by editing that deferred reply
 * (`event.hook`), exactly once. To report a failure throw a [ModException]: the router logs it and answers
 * with its translated message; any other exception is answered with `err-internal`.
 *
 * To add one: implement this (the definitions in [data] must match `kt/testdata/commands.json`;
 * `Visibility.prepareCommands` adds `default_member_permissions = 0` to everything not always-visible), add an
 * instance to [Commands.guild], and add its names to `requiredLevel` in `visibility/Visibility.kt`.
 *
 * DM-capable commands (contexts include `BOT_DM`, Rust `DM_COMMANDS`: `/privacy`, `/help`) also override
 * [handleDm]; outside a guild the router then defers and calls it. [acceptsDm] is derived from the contexts.
 */
interface GuildCommand {
    val data: List<CommandData>

    fun handles(name: String): Boolean

    suspend fun handle(app: App, cx: GuildCx)

    /** Whether the command [name] of this handler runs in a DM with the bot (its registered contexts include `BOT_DM`). */
    fun acceptsDm(name: String): Boolean =
        data.any { it.name == name && InteractionContextType.BOT_DM in it.contexts }

    /** The DM path of a DM-capable command. The default is unreachable unless the contexts and the override disagree. */
    suspend fun handleDm(app: App, cx: DmCx) {
        throw IllegalStateException("command `${cx.event.name}` has BOT_DM context but no handleDm")
    }
}

internal fun findGuildCommand(commands: List<GuildCommand>, name: String): GuildCommand? = commands.firstOrNull { it.handles(name) }

/** The command registry. */
object Commands {
    /** Open commands in dispatch order. Task 10 adds its own here. */
    val open: List<OpenCommand> = listOf(About, FunCommands, GifCommands, CheckCommands)

    /** Guild commands in dispatch order; the moderation phase adds its commands here. */
    val guild: List<GuildCommand> = listOf(ModerationCommands, WarnCommands, ModLogCommand, LookupCommand, SetupCommand, PermsCommand, ConfigCommand, ScannerCommands, PrivacyCommand, HelpCommand, ChannelCommands, RaidCommand, NoteCommand, WelcomeCommand, RoleMenuCommand, TicketCommand, ServerCommand, VerifyCommand, LinkCommand)

    /** Whether [name] is an open command (visible to everyone, handled before any guild lookup). */
    /** The open commands (Rust `is_open`: the GIF commands and Fun, and from 0.5.0 `/check`); `/about` is DM-capable but not open. */
    fun isOpen(name: String): Boolean = open.any { it !== About && it.handles(name) }

    /** Every definition that gets registered with Discord (before `prepareCommands`). */
    fun all(): List<CommandData> = open.flatMap { it.data } + guild.flatMap { it.data }
}

/** Where an incoming command goes. */
enum class Route { Open, GuildOnly, Dm, Guild }

/**
 * Open commands first; outside a guild only DM-capable guild commands run (Rust `DM_COMMANDS`), everything else
 * gets the refusal (Rust `dispatch`).
 */
fun routeFor(isOpen: Boolean, inGuild: Boolean, dmCapable: Boolean = false): Route = when {
    isOpen -> Route.Open
    !inGuild -> if (dmCapable) Route.Dm else Route.GuildOnly
    else -> Route.Guild
}

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.dispatch")

/**
 * Runs one command interaction. Never throws (except cancellation): a failure is logged and, if
 * the interaction is still unanswered, answered with an ephemeral `err-internal`.
 */
suspend fun dispatch(
    app: App,
    event: GenericCommandInteractionEvent,
    open: List<OpenCommand> = Commands.open,
    guildCommands: List<GuildCommand> = Commands.guild,
) {
    val locale = Locale.fromDiscordOrDefault(event.userLocale.locale)
    try {
        val handler = open.firstOrNull { it.handles(event.name) }
        val guildCommand = findGuildCommand(guildCommands, event.name)
        val route = routeFor(
            isOpen = handler != null,
            inGuild = event.isFromGuild,
            dmCapable = guildCommand?.acceptsDm(event.name) == true,
        )
        val responder = JdaResponder(event)
        when (route) {
            Route.Open -> handler!!.handle(app, event)
            Route.GuildOnly -> refuseOutsideGuild(responder, app.tr, locale)
            Route.Dm -> runDmCommand(event.name, locale, responder, app.tr) {
                guildCommand!!.handleDm(app, DmCx(event, locale))
            }
            Route.Guild -> {
                val guildId = event.guild?.idLong
                if (guildCommand == null || guildId == null) {
                    log.error("no handler for command `{}`", event.name)
                    replyInternalError(app, event, locale)
                } else {
                    val fallback = Locale.fromDiscordOrDefault(event.guildLocale.locale)
                    runGuildCommand(
                        event.name, guildId, fallback, responder, app.tr,
                        loadSettings = { app.guilds.settings(it) },
                    ) { settings -> guildCommand.handle(app, GuildCx(event, guildId, settings, settings.locale)) }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        log.error("command `{}` failed", event.name, e)
        try {
            replyInternalError(app, event, locale)
        } catch (e2: CancellationException) {
            throw e2
        } catch (e2: Throwable) {
            log.warn("could not report the failure of command `{}`: {}", event.name, e2.toString())
        }
    }
}

/** How a failure is reported: a first reply, or an edit of the response the handler already sent or deferred. */
enum class ErrorReply { Reply, EditOriginal }

fun errorReplyFor(acknowledged: Boolean): ErrorReply = if (acknowledged) ErrorReply.EditOriginal else ErrorReply.Reply

private suspend fun replyInternalError(app: App, event: GenericCommandInteractionEvent, locale: Locale) {
    val text = app.tr.t(locale, "err-internal")
    when (errorReplyFor(event.isAcknowledged)) {
        ErrorReply.Reply -> replyEphemeral(event, text)
        ErrorReply.EditOriginal -> event.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}

/** Immediate ephemeral reply with mentions disabled. */
suspend fun replyEphemeral(event: GenericCommandInteractionEvent, content: String) {
    event.reply(content).setEphemeral(true).setAllowedMentions(emptyList()).submit().await()
}

/** The ways the router talks to Discord, so the routing logic runs without a connection in tests. */
internal interface Responder {
    /** Acknowledges ephemerally; `false` when Discord refused (nothing more to do). */
    suspend fun deferEphemeral(): Boolean

    /** Sets the content of the deferred response. */
    suspend fun editReply(text: String)

    /** A first, immediate ephemeral reply (no defer happened). */
    suspend fun replyNow(text: String)
}

internal class JdaResponder(private val event: GenericCommandInteractionEvent) : Responder {
    override suspend fun deferEphemeral(): Boolean = try {
        event.deferReply(true).submit().await()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("could not acknowledge command `{}`: {}", event.name, e.toString())
        false
    }

    override suspend fun editReply(text: String) {
        event.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }

    override suspend fun replyNow(text: String) = replyEphemeral(event, text)
}

/** Outside a guild a guild command gets only this refusal (`err-guild-only`). */
internal suspend fun refuseOutsideGuild(responder: Responder, tr: Translator, locale: Locale) {
    responder.replyNow(tr.t(locale, "err-guild-only"))
}

/**
 * Rust `dispatch` for a guild command: acknowledge first (Discord drops interactions unanswered after 3 s), load the
 * guild's settings, run [handler]. [fallbackLocale] is used for the error if the settings cannot be loaded.
 * Failures edit the deferred reply; this never throws except for cancellation.
 */
internal suspend fun runGuildCommand(
    command: String,
    guildId: Long,
    fallbackLocale: Locale,
    responder: Responder,
    tr: Translator,
    loadSettings: suspend (Long) -> GuildSettings,
    handler: suspend (GuildSettings) -> Unit,
) {
    if (!responder.deferEphemeral()) return
    val settings = try {
        loadSettings(guildId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        reportFailure(responder, tr, fallbackLocale, command, guildId, e)
        return
    }
    try {
        handler(settings)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        reportFailure(responder, tr, settings.locale, command, guildId, e)
    }
}

/** A DM-capable command outside a guild: defer, run [handler], same error mapping. */
internal suspend fun runDmCommand(
    command: String,
    locale: Locale,
    responder: Responder,
    tr: Translator,
    handler: suspend () -> Unit,
) {
    if (!responder.deferEphemeral()) return
    try {
        handler()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        reportFailure(responder, tr, locale, command, null, e)
    }
}

/** Rust `reply_error`: logs by kind and edits the deferred reply with the translated message. */
private suspend fun reportFailure(
    responder: Responder,
    tr: Translator,
    locale: Locale,
    command: String,
    guildId: Long?,
    e: Throwable,
) {
    val mod = e as? ModException ?: ModException("err-internal", cause = e)
    when (mod.logLevel) {
        LogLevel.ERROR -> log.error("command failed command={} guild={}", command, guildId, e)
        LogLevel.INFO -> log.info("level check denied command={} guild={}", command, guildId)
        else -> log.debug("command rejected command={} key={}", command, mod.key)
    }
    try {
        responder.editReply(tr.t(locale, mod.key, mod.args))
    } catch (e2: CancellationException) {
        throw e2
    } catch (e2: Throwable) {
        log.warn("could not report the failure of command `{}`: {}", command, e2.toString())
    }
}
