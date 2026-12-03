package net.polarsystems.install

import java.nio.file.Path
import java.nio.file.Paths
import java.util.jar.JarFile

data class Options(
    val release: String,
    val sumsFile: Path?,
    val choice: Choice?,
    val components: Set<Component>?,
    val tokenFile: Path?,
    val yes: Boolean,
    val uninstall: Boolean,
    val purge: Boolean,
    val adopt: Boolean = false,
    val acceptMinecraftEula: Boolean = false,
    val minecraftDir: String? = null,
    val instance: String? = null,
    val channel: String = "stable",
    val site: String = "https://get.polarsystems.net",
)

sealed interface Parsed {
    data class Run(val o: Options) : Parsed
    data class Usage(val error: String?) : Parsed
}

val USAGE_TEXT = """
    Usage: polarinstall [options]
      --release V          release to install (default: the one this installer was built for)
      --sums FILE          local SHA256SUMS file instead of downloading one
      --express            install the recommended set without asking
      --plan               only show what would be done
      --components a,b     comma-separated: polarbot, polarmanager, tesseract, minecraft, stormworks
      --token-file FILE    read the bot token from FILE
      --yes                do not ask for confirmation
      --uninstall          remove PolarBot (and PolarManager if present)
      --purge              with --uninstall: also delete configuration and data
      --accept-minecraft-eula
                           accept the Minecraft EULA (https://aka.ms/MinecraftEULA) without asking; needed with --yes
      --minecraft-dir DIR  an existing Minecraft server or proxy folder: PolarInstall finds its platform (Paper, Purpur,
                           Spigot, Folia, Fabric, NeoForge, Velocity) and adds the matching PolarBridge jar; with --components minecraft
      --instance NAME      a bot (polarbot-NAME) and/or Minecraft server (mc-NAME) next to the default ones, with its own config,
                           user, database and ports; all instances share one PolarManager (see `polarmanager list`)
      --adopt              update components that are already installed but were not installed by PolarInstall,
                           in place (config, credentials and data are kept; a backup is made first)
      --version            show the release this installer was built for
      -h, --help           show this help
""".trimIndent()

/** The release this jar was built for (`Polarinstall-Release` manifest attribute), or "dev" when run from classes. */
fun manifestRelease(): String = try {
    val location = Paths.get(Options::class.java.protectionDomain.codeSource.location.toURI())
    if (location.toString().endsWith(".jar")) {
        JarFile(location.toFile()).use { it.manifest?.mainAttributes?.getValue("Polarinstall-Release") }
    } else {
        null
    } ?: "dev"
} catch (_: Exception) {
    "dev"
}

fun parseArgs(
    args: List<String>,
    interactive: Boolean,
    os: Os,
    defaultRelease: String = manifestRelease(),
): Parsed {
    var release: String? = null
    var sums: Path? = null
    var choice: Choice? = null
    var components: Set<Component>? = null
    var tokenFile: Path? = null
    var yes = false
    var uninstall = false
    var purge = false
    var express = false
    var adopt = false
    var eula = false
    var minecraftDir: String? = null
    var instance: String? = null
    var channel = "stable"
    var site = "https://get.polarsystems.net"
    var plan = false

    var i = 0
    fun value(): String? = args.getOrNull(++i)
    while (i < args.size) {
        val a = args[i]
        when (a) {
            "-h", "--help" -> return Parsed.Usage(null)
            "--release" -> release = value() ?: return Parsed.Usage("$a needs a value")
            "--sums" -> sums = Paths.get(value() ?: return Parsed.Usage("$a needs a value"))
            "--token-file" -> tokenFile = Paths.get(value() ?: return Parsed.Usage("$a needs a value"))
            "--express" -> { express = true; choice = Choice.EXPRESS }
            "--plan" -> { plan = true; choice = Choice.PLAN }
            "--yes" -> yes = true
            "--adopt" -> adopt = true
            "--instance" -> {
                instance = value() ?: return Parsed.Usage("$a needs a value")
                if (!Regex("[a-z][a-z0-9]{0,15}").matches(instance)) return Parsed.Usage("--instance takes 1-16 lowercase letters and digits")
            }
            "--channel" -> channel = value() ?: return Parsed.Usage("$a needs a value") // given by install.sh/install.ps1
            "--site" -> {
                site = value() ?: return Parsed.Usage("$a needs a value")
                // root later runs what the site serves (polarmanager update): https, or this machine for tests
                if (!Regex("https://[A-Za-z0-9.:-]+|http://(127\\.0\\.0\\.1|localhost)(:[0-9]+)?").matches(site)) return Parsed.Usage("--site must be an https:// address")
            }
            "--minecraft-dir" -> minecraftDir = value() ?: return Parsed.Usage("$a needs a value")
            "--accept-minecraft-eula" -> eula = true
            "--uninstall" -> uninstall = true
            "--purge" -> purge = true
            "--components" -> {
                val raw = value() ?: return Parsed.Usage("$a needs a value")
                val chosen = linkedSetOf<Component>()
                for (id in raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                    val c = Component.entries.firstOrNull { it.id == id }
                        ?: return Parsed.Usage("unknown component: $id")
                    when (val av = availability(c, os)) {
                        is Availability.Unavailable -> return Parsed.Usage("${c.id} is not available: ${av.reason}")
                        Availability.Available -> chosen += c
                    }
                }
                components = chosen
            }
            else -> return Parsed.Usage("unknown option: $a")
        }
        i++
    }

    if (express && plan) return Parsed.Usage("--express and --plan cannot be combined")
    if (purge && !uninstall) return Parsed.Usage("--purge only makes sense together with --uninstall")
    if (!interactive && !yes && choice != Choice.PLAN) {
        return Parsed.Usage("no terminal: pass --yes and --components (see --help)")
    }
    return Parsed.Run(Options(release ?: defaultRelease, sums, choice, components, tokenFile, yes, uninstall, purge, adopt, eula, minecraftDir, instance, channel, site))
}
