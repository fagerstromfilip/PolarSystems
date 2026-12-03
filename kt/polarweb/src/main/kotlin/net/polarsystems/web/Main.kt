package net.polarsystems.web

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.web.audit.AuditLog
import net.polarsystems.web.audit.auditVerifyExitCode
import net.polarsystems.web.config.ConfigException
import net.polarsystems.web.config.loadConfig
import net.polarsystems.web.db.Store
import net.polarsystems.botapi.BotApiClient
import net.polarsystems.botapi.BotProtocol
import net.polarsystems.web.dash.gateway
import net.polarsystems.web.docs.DocsSearch
import net.polarsystems.web.link.DiscordOAuth
import net.polarsystems.web.manager.ManagerClient
import net.polarsystems.web.platform.SecretException
import net.polarsystems.web.platform.SecretNames
import net.polarsystems.web.cli.runAccountCli
import net.polarsystems.web.platform.readSecret
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.system.exitProcess

const val USAGE = "usage: polarweb [--config <path>] | polarweb audit verify | account make-owner|demote-owner|recover <email> | role grant|revoke <email> game_admin [--game ID]"

/** Configuration problem a restart cannot fix (systemd `RestartPreventExitStatus=78`). */
const val EXIT_CONFIG = 78

fun main(args: Array<String>) {
    var path = Path.of("/etc/polarweb/config.toml")
    val words = ArrayList<String>()
    val it = args.iterator()
    while (it.hasNext()) {
        val arg = it.next()
        when {
            arg == "--config" && it.hasNext() -> path = Path.of(it.next())
            arg.startsWith("--config=") -> path = Path.of(arg.removePrefix("--config="))
            else -> words += arg // `audit verify`, or the words of an account or role command (with `--game ID`)
        }
    }
    val auditVerify = words == listOf("audit", "verify")
    val cli = words.firstOrNull() == "account" || words.firstOrNull() == "role"
    if (words.isNotEmpty() && !auditVerify && !cli) {
        System.err.println("polarweb: unknown argument `${words.first()}`\n$USAGE")
        exitProcess(2)
    }
    try {
        val config = loadConfig(path)
        val store = try {
            Store.open(config.dataDir.resolve("polarweb.db"))
        } catch (e: Exception) {
            // MigrationException, SQLException or IOException; the message never carries a secret.
            System.err.println("polarweb: cannot open the database: ${e.message?.lineSequence()?.firstOrNull() ?: e.javaClass.simpleName}")
            exitProcess(EXIT_CONFIG)
        }
        store.use { store ->
            if (auditVerify) {
                val code = auditVerifyExitCode(AuditLog(store, System::currentTimeMillis, auditKey()), System.out)
                store.close()
                exitProcess(code)
            }
            val deps = Deps(config, System::currentTimeMillis, Translator(Resources.NAMES + Resources.WEB_NAMES), store,
                Keys(sessionKey(), deviceKey(), auditKey(), pepperKey(), totpKey()),
                // Without a [bot] or [discord] table the feature is off, and its secret is not required.
                discord = config.discord?.let { DiscordOAuth(it, discordClientSecret()) },
                botApi = config.bot?.let { BotApiClient(it.socket, botApiKey()).gateway() },
                manager = config.manager?.let { ManagerClient(it, managerToken()) },
                docsSearch = config.docsIndex?.let { DocsSearch(it) })
            if (cli) {
                val code = runBlocking { runAccountCli(deps, words, System.out, System.err) }
                store.close()
                exitProcess(code)
            }
            runBlocking { deps.hasher.dummyVerify() } // pay the one-off cost before the first request
            Jobs(store, deps.clock, deps.audit).start(CoroutineScope(SupervisorJob() + Dispatchers.IO))
            embeddedServer(CIO, host = config.bind.address.hostAddress, port = config.bind.port) { polarweb(deps) }
                .start(wait = true)
        }
    } catch (e: ConfigException) {
        System.err.println("polarweb: ${e.message}")
        exitProcess(EXIT_CONFIG)
    } catch (e: SecretException) {
        System.err.println("polarweb: ${e.message}")
        exitProcess(EXIT_CONFIG)
    }
}

private fun sessionKey(): ByteArray = readSecret(SecretNames.SESSION_KEY).also {
    if (it.size < 32) throw SecretException("secret `session_key` must be at least 32 bytes")
}

private fun deviceKey(): ByteArray = readSecret(SecretNames.DEVICE_KEY).also {
    if (it.size < 32) throw SecretException("secret `device_key` must be at least 32 bytes")
}

private fun auditKey(): ByteArray = readSecret("audit_key").also {
    if (it.size < 32) throw SecretException("secret `audit_key` must be at least 32 bytes")
}

private fun pepperKey(): ByteArray = readSecret(SecretNames.PEPPER).also {
    if (it.size < 32) throw SecretException("secret `pepper` must be at least 32 bytes")
}

private fun totpKey(): ByteArray = readSecret(SecretNames.TOTP_KEY).also {
    if (it.size < 32) throw SecretException("secret `totp_key` must be at least 32 bytes")
}

private fun botApiKey(): ByteArray = readSecret(SecretNames.BOT_API_KEY).also {
    if (it.size < BotProtocol.MIN_KEY_BYTES) throw SecretException("secret `bot_api_key` must be at least ${BotProtocol.MIN_KEY_BYTES} bytes")
}

private fun discordClientSecret(): ByteArray = readSecret(SecretNames.DISCORD_CLIENT_SECRET).also {
    if (it.size < 16) throw SecretException("secret `discord_client_secret` must be at least 16 bytes")
}

/** Printable ASCII, 32 to 256 bytes: what the manager protocol accepts as a token. */
private fun managerToken(): ByteArray = readSecret(SecretNames.MANAGER_TOKEN).also { t ->
    if (t.size !in 32..256 || t.any { it < '!'.code.toByte() || it > '~'.code.toByte() }) {
        throw SecretException("secret `manager_token` must be 32 to 256 printable ASCII characters")
    }
}
