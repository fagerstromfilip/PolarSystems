package net.polarsystems.manager

import net.polarsystems.manager.config.Config
import net.polarsystems.manager.config.ConfigException
import net.polarsystems.manager.platform.defaultConfigPath
import java.nio.file.Path
import kotlin.system.exitProcess

// PolarManager: the PolarSystems hub (Rust `main.rs`). See `kt/polarmanager/README.md`.

const val USAGE = "usage: polarmanager [--config <path>] [--list-clients [--json|--plain]] | help [topic] | manual\n       polarmanager link bot|server [--bot wss://URL | --local] [--grant LIST] [--console] [--name NAME]\n       polarmanager links | polarmanager unlink [LINK_ID]\n       polarmanager log [--client NAME] [--since 30m|12h|7d] [--limit N] [--follow] [--export FILE]\n       polarmanager debug on|off|status\n       polarmanager server list|status|start|stop|restart ID | server create ID [--type paper] [--version latest|X] [--memory 4G] [--port auto|N] [--channel stable|staging|nightly|rawhide] [--icon FILE] [--accept-eula]\n       polarmanager server set ID [--version latest|X] [--channel stable|staging|nightly|rawhide] [--icon FILE] [--address HOST[:PORT]|none] [--no-backup]\n       polarmanager backup list [TARGET] | backup now [TARGET] | backup restore TARGET TIMESTAMP [--yes]"

/** Configuration problem a restart cannot fix (systemd `RestartPreventExitStatus=78`). */
const val EXIT_CONFIG = 78

data class Args(
    val config: Path? = null,
    val listClients: Boolean = false,
    /** `link`, `links` or `unlink` and the words after it (`polarmanager link bot`). */
    val cmd: String? = null,
    val rest: List<String> = emptyList(),
    val bot: String? = null,
    val local: Boolean = false,
    val grant: List<net.polarsystems.proto.Capability>? = null,
    val console: Boolean = false,
    val name: String? = null,
    val client: String? = null,
    val since: String? = null,
    val limit: Int? = null,
    val type: String? = null,
    val version: String? = null,
    val memory: String? = null,
    val port: String? = null,
    val channel: String? = null,
    val icon: String? = null,
    val address: String? = null,
    val noBackup: Boolean = false,
    val acceptEula: Boolean = false,
    val yes: Boolean = false,
    val json: Boolean = false,
    val plain: Boolean = false,
    val follow: Boolean = false,
    val export: String? = null,
)

class UsageException(message: String) : Exception(message)

/** `--config <path>` / `--config=<path>`, `--list-clients`. */
fun parseArgs(args: List<String>): Args {
    var a = Args()
    val it = args.iterator()
    while (it.hasNext()) {
        val arg = it.next()
        a = when {
            arg == "--config" -> a.copy(config = Path.of(if (it.hasNext()) it.next() else throw UsageException("--config needs a path")))
            arg.startsWith("--config=") -> a.copy(config = Path.of(arg.removePrefix("--config=")))
            arg == "--list-clients" -> a.copy(listClients = true)
            arg == "--bot" -> a.copy(bot = if (it.hasNext()) it.next() else throw UsageException("--bot needs a URL"))
            arg == "--json" -> a.copy(json = true)
            arg == "--plain" -> a.copy(plain = true)
            arg == "--follow" || arg == "-f" -> a.copy(follow = true)
            arg == "--export" -> a.copy(export = if (it.hasNext()) it.next() else throw UsageException("--export needs a file"))
            arg == "--local" -> a.copy(local = true)
            arg == "--client" -> a.copy(client = if (it.hasNext()) it.next() else throw UsageException("--client needs a name"))
            arg == "--since" -> a.copy(since = if (it.hasNext()) it.next() else throw UsageException("--since needs a duration"))
            arg == "--limit" -> a.copy(limit = (if (it.hasNext()) it.next() else throw UsageException("--limit needs a number")).toIntOrNull() ?: throw UsageException("--limit needs a number"))
            arg == "--type" -> a.copy(type = if (it.hasNext()) it.next() else throw UsageException("--type needs a value"))
            arg == "--version" -> a.copy(version = if (it.hasNext()) it.next() else throw UsageException("--version needs a value"))
            arg == "--memory" -> a.copy(memory = if (it.hasNext()) it.next() else throw UsageException("--memory needs a value"))
            arg == "--port" -> a.copy(port = if (it.hasNext()) it.next() else throw UsageException("--port needs a value"))
            arg == "--channel" -> a.copy(channel = if (it.hasNext()) it.next() else throw UsageException("--channel needs a value"))
            arg == "--icon" -> a.copy(icon = if (it.hasNext()) it.next() else throw UsageException("--icon needs a file"))
            arg == "--address" -> a.copy(address = if (it.hasNext()) it.next() else throw UsageException("--address needs HOST[:PORT] or none"))
            arg == "--no-backup" -> a.copy(noBackup = true)
            arg == "--accept-eula" -> a.copy(acceptEula = true)
            arg == "--yes" -> a.copy(yes = true)
            arg == "--console" -> a.copy(console = true)
            arg == "--name" -> a.copy(name = if (it.hasNext()) it.next() else throw UsageException("--name needs a name"))
            arg == "--grant" -> a.copy(grant = (if (it.hasNext()) it.next() else throw UsageException("--grant needs a list")).split(',').filter { c -> c.isNotEmpty() }.map { c ->
                net.polarsystems.proto.Capability.entries.firstOrNull { e -> e.wire == c } ?: throw UsageException("unknown capability `$c`")
            })
            a.cmd == null && arg in setOf("link", "links", "unlink", "log", "debug", "server", "backup") -> a.copy(cmd = arg)
            a.cmd != null && !arg.startsWith("-") -> a.copy(rest = a.rest + arg)
            arg == "-h" || arg == "--help" -> throw UsageException(USAGE)
            else -> throw UsageException("unknown argument `$arg`\n$USAGE")
        }
    }
    return a
}

/** `--list-clients --plain`, parsed by install.sh: one line per client: `name kind game credential` (tab-separated, `-` for no game). Never reads a token. */
fun clientList(config: Config): String = buildString {
    for (c in config.clients) append("${c.name}\t${c.kind.wire}\t${c.game?.value ?: "-"}\t${c.tokenCredential}\n")
}

/** `polarmanager 0.5.0 (rev abc1234, built 2026-11-17)` from the jar's manifest ("dev" when run from classes). */
fun versionLine(): String = try {
    val loc = Path.of(Args::class.java.protectionDomain.codeSource.location.toURI())
    val a = java.util.jar.JarFile(loc.toFile()).use { it.manifest.mainAttributes }
    "polarmanager ${a.getValue("Implementation-Version")} (rev ${a.getValue("Polarmanager-Git-Rev")}, built ${a.getValue("Polarmanager-Build-Date")})"
} catch (_: Exception) {
    "polarmanager dev"
}

fun main(args: Array<String>) {
    if (args.singleOrNull() == "--version" || args.singleOrNull() == "-V") {
        println(versionLine())
        exitProcess(0)
    }
    if (args.firstOrNull() == "manual" && args.size == 1) {
        println(manualText())
        exitProcess(0)
    }
    if (args.firstOrNull() == "help" && args.size <= 2) {
        val text = helpText(args.getOrNull(1))
        if (text == null) System.err.println("polarmanager: no help topic `${args[1]}`; try `polarmanager help`")
        else println(text)
        exitProcess(if (text == null) 2 else 0)
    }
    val parsed = try {
        parseArgs(args.toList())
    } catch (e: UsageException) {
        System.err.println(e.message)
        exitProcess(2)
    }
    val path = parsed.config ?: defaultConfigPath()
    val config = try {
        Config.load(path)
    } catch (e: ConfigException) {
        System.err.println("polarmanager: ${e.message}")
        exitProcess(EXIT_CONFIG)
    }
    if (parsed.listClients) {
        print(if (parsed.plain) clientList(config) else if (parsed.json) clientJson(clientRows(config)) else clientTable(clientRows(config)))
        exitProcess(0)
    }
    parsed.cmd?.let { if (it == "server") exitProcess(net.polarsystems.manager.games.runServerCommand(parsed.rest, config, parsed.type, parsed.version, parsed.memory, parsed.port, parsed.acceptEula, channel = parsed.channel, icon = parsed.icon, address = parsed.address, noBackup = parsed.noBackup)); if (it == "backup") exitProcess(net.polarsystems.manager.backup.runBackupCommand(parsed.rest, config, parsed.yes)); if (it == "log") exitProcess(net.polarsystems.manager.link.runLogCommand(config, parsed.client, parsed.since, parsed.limit, follow = parsed.follow, export = parsed.export)); if (it == "debug") exitProcess(net.polarsystems.manager.link.runDebugCommand(config, net.polarsystems.manager.app.debugFlagPath(config), parsed.rest.firstOrNull())); exitProcess(net.polarsystems.manager.link.runLinkCommand(it, parsed.rest, config, parsed.bot, parsed.local, parsed.grant, parsed.console, parsed.name)) }
    configureLogging(config.log)
    exitProcess(net.polarsystems.manager.app.run(config, path))
}
