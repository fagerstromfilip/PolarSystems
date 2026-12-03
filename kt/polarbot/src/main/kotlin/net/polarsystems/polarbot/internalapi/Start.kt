package net.polarsystems.polarbot.internalapi

import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.logging.JdaLogGateway
import net.polarsystems.polarbot.settings.SettingsRegistry
import net.polarsystems.botapi.BotProtocol
import net.polarsystems.polarbot.platform.readSecret
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.internalapi.Start")

/**
 * Starts the internal API when `[internal_api] socket` is set. A missing or short `bot_api_key`, or a socket that cannot be
 * bound, is logged and the API stays off; the bot keeps running. The key is the credential's text as UTF-8 bytes (at least 32).
 */
fun startInternalApi(app: App): InternalApiServer? {
    val socket = app.config.internalApi.socket ?: return null
    return try {
        val key = readSecret("bot_api_key")?.toByteArray(Charsets.UTF_8)
        if (key == null || key.size < BotProtocol.MIN_KEY_BYTES) {
            log.error("internal API off: credential `bot_api_key` is missing or shorter than {} bytes", BotProtocol.MIN_KEY_BYTES)
            return null
        }
        val guildInfo = JdaGuildInfo(app.jda)
        val registry = SettingsRegistry(app.db, guildInfo) { guild, keys ->
            app.scanner.invalidate(guild)
            app.logSettings.invalidate(guild)
            app.raid.invalidate(guild)
            if ("perms.role-levels" in keys) app.visibility.requestSync(guild)
        }
        val dashboardLog = DashboardLog({ guild -> app.guilds.settings(guild).logChannelId }, JdaLogGateway { app.jda }, app.tr)
        val handlers = Handlers(JdaDirectory(app.jda, app.roles), registry, app.privacy, app.notes, app.tickets, dashboardLog, guildInfo)
        InternalApiServer(socket, key, handlers, group = app.config.internalApi.socketGroup).also { it.start() }
    } catch (e: Exception) {
        log.error("internal API off: could not start type={}", e.javaClass.simpleName)
        null
    }
}
