package net.polarsystems.site

import java.nio.file.Path
import kotlin.system.exitProcess

private val FLAGS = setOf("site", "src", "out", "base-url", "account-url")
private const val USAGE = "usage: polar-site build --site www|docs|get --src DIR --out DIR [--base-url URL] [--account-url URL] | build --site errors --out DIR [--base-url HOME_URL] [--account-url URL]"

/** Parses `build --flag value ...`. Throws [IllegalArgumentException] for anything unexpected. */
fun parseArgs(args: Array<String>): Map<String, String> {
    require(args.firstOrNull() == "build") { USAGE }
    val opts = HashMap<String, String>()
    var i = 1
    while (i < args.size) {
        val key = args[i]
        require(key.startsWith("--") && i + 1 < args.size) { USAGE }
        require(key.removePrefix("--") in FLAGS) { "unknown option '$key'. $USAGE" }
        opts[key.removePrefix("--")] = args[i + 1]
        i += 2
    }
    return opts
}

fun main(args: Array<String>) {
    val opts = try {
        parseArgs(args)
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        exitProcess(1)
    }
    val site = opts["site"]
    val src = opts["src"]
    val out = opts["out"]
    if (site == "errors" && out != null) {
        buildErrors(Path.of(out), opts["account-url"], opts["base-url"] ?: "https://polarsystems.net/")
        return
    }
    if (site == null || src == null || out == null) {
        System.err.println(USAGE)
        exitProcess(1)
    }
    if (site !in SITES) {
        System.err.println("unknown site '$site'. $USAGE")
        exitProcess(1)
    }
    val warnings = try {
        buildSite(site, Path.of(src), Path.of(out), opts["base-url"], opts["account-url"])
    } catch (e: java.io.IOException) {
        System.err.println("polar-site: ${e.message}")
        exitProcess(1)
    } catch (e: java.io.UncheckedIOException) {
        System.err.println("polar-site: ${e.message}")
        exitProcess(1)
    }
    warnings.forEach { System.err.println("warning: $it") }
    if (warnings.isNotEmpty()) {
        System.err.println("polar-site: ${warnings.size} warning(s), failing the build")
        exitProcess(1)
    }
}
