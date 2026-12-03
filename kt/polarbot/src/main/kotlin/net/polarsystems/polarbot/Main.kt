package net.polarsystems.polarbot

import net.polarsystems.polarbot.config.Config
import net.polarsystems.polarbot.config.ConfigException
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.platform.defaultConfigPath
import net.polarsystems.polarbot.platform.readSecret
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.system.exitProcess

const val USAGE: String =
    "usage: polarbot [--config <path>]\n" +
        "       polarbot export-training --out <file.jsonl> [--config <path>]"

sealed interface Cli {
    data class Run(val config: Path?) : Cli
    data class ExportTraining(val out: Path, val config: Path?) : Cli

    /** [error] is null for an explicit `--help`. */
    data class Usage(val error: String?) : Cli
}

/** Mirrors the Rust CLI: `[export-training --out <file>] [--config <path>]`. */
fun parseArgs(args: Array<String>): Cli {
    if (args.firstOrNull() != "export-training") return parseConfig(args.asList())
    var out: Path? = null
    val rest = mutableListOf<String>()
    val it = args.drop(1).iterator()
    while (it.hasNext()) {
        val arg = it.next()
        when {
            arg == "--out" ->
                out = Path.of(if (it.hasNext()) it.next() else return Cli.Usage("--out needs a path"))
            arg.startsWith("--out=") -> out = Path.of(arg.removePrefix("--out="))
            else -> rest += arg
        }
    }
    val outPath = out ?: return Cli.Usage("export-training needs --out <file>\n$USAGE")
    return when (val parsed = parseConfig(rest)) {
        is Cli.Run -> Cli.ExportTraining(outPath, parsed.config)
        else -> parsed
    }
}

/** `--config <path>` / `--config=<path>` => [Cli.Run]; anything else => [Cli.Usage]. */
private fun parseConfig(args: List<String>): Cli {
    var config: Path? = null
    val it = args.iterator()
    while (it.hasNext()) {
        val arg = it.next()
        when {
            arg == "--config" ->
                config = Path.of(if (it.hasNext()) it.next() else return Cli.Usage("--config needs a path"))
            arg.startsWith("--config=") -> config = Path.of(arg.removePrefix("--config="))
            arg == "-h" || arg == "--help" -> return Cli.Usage(null)
            else -> return Cli.Usage("unknown argument `$arg`\n$USAGE")
        }
    }
    return Cli.Run(config)
}

fun main(args: Array<String>) {
    // Generated pictures (the /ping egg, later /gif) use Java2D on a server without a display.
    System.setProperty("java.awt.headless", "true")
    if (args.singleOrNull() == "--version" || args.singleOrNull() == "-V") {
        println("polarbot ${BuildInfo.VERSION}")
        return
    }
    when (val cli = parseArgs(args)) {
        is Cli.Usage -> {
            if (cli.error == null) {
                println(USAGE)
            } else {
                System.err.println(cli.error)
                if (!cli.error.endsWith(USAGE)) System.err.println(USAGE)
                exitProcess(2)
            }
        }
        is Cli.Run -> exitProcess(runBot(cli.config))
        is Cli.ExportTraining -> exitProcess(runExport(cli.out, cli.config))
    }
}

/** `export-training`: config, logging, then the export. 0 on success, 1 if the export failed (rows kept). */
private fun runExport(out: Path, configArg: Path?): Int {
    val path = configArg ?: defaultConfigPath()
    val config = try {
        Config.load(path)
    } catch (e: ConfigException) {
        System.err.println("polarbot: ${e.message}")
        return EXIT_CONFIG
    }
    configureLogging(config.log)
    val log = LoggerFactory.getLogger("net.polarsystems.polarbot.Main")
    return try {
        val n = net.polarsystems.polarbot.cli.exportTraining(config, out)
        log.info("exported training examples count={} out={}", n, out)
        0
    } catch (e: net.polarsystems.polarbot.cli.ExportException) {
        log.error("export-training failed error={}", e.message)
        1
    }
}

/** Config, logging, token and database, then the bot. Returns the exit status. */
private fun runBot(configArg: Path?): Int {
    val path = configArg ?: defaultConfigPath()
    val config = try {
        Config.load(path)
    } catch (e: ConfigException) {
        System.err.println("polarbot: ${e.message}")
        return EXIT_CONFIG
    }
    configureLogging(config.log)
    val log = LoggerFactory.getLogger("net.polarsystems.polarbot.Main")
    log.info(
        "starting polarbot version={} rev={} built={} channel={} config={}",
        BuildInfo.VERSION, BuildInfo.GIT_REV, BuildInfo.BUILD_DATE, BuildInfo.CHANNEL, path,
    )
    val token = try {
        readSecret("discord_token")
    } catch (e: IOException) {
        log.error("fatal error: {}", e.message)
        return 1
    }
    if (token == null) {
        log.error(
            "fatal error: secret `discord_token` is missing: provide it as a systemd credential " +
                "(\$CREDENTIALS_DIRECTORY/discord_token) or set the environment variable POLARBOT_DISCORD_TOKEN",
        )
        return EXIT_CONFIG
    }
    val db = try {
        Db.open(config.database.path)
    } catch (e: Exception) {
        log.error("fatal error: could not open the database: {}", e.message)
        return 1
    }
    return Bot(config, token, db).run()
}
