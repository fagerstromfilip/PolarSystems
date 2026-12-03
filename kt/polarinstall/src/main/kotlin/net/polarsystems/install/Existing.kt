package net.polarsystems.install

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** Where PolarInstall records what it installed (read by uninstall; written by deploy/linux/record.sh). */
const val OWNED_MARKER = "var/lib/polarinstall/installed"

/**
 * What is already on this machine (Linux): [found] components with the file that shows it, and [ours], the
 * components an earlier PolarInstall run installed. Hand-deployed things are found but not ours.
 */
data class SystemState(val found: Map<Component, String>, val ours: Set<Component>) {
    companion object {
        val EMPTY = SystemState(emptyMap(), emptySet())

        /** [instance]: a named bot or game next to the default ones (polarbot-NAME, mc-NAME); null is the default instance. */
        fun detect(os: Os, root: Path = Paths.get("/"), instance: String? = null): SystemState {
            if (os != Os.LINUX) return EMPTY
            fun at(rel: String): Path = root.resolve(rel)
            val found = linkedMapOf<Component, String>()
            // The unit, or what a removed unit leaves behind (config and credentials must not be overwritten either).
            for ((c, rels) in listOf(
                Component.POLARBOT to (if (instance == null) listOf("etc/systemd/system/polarbot.service", "etc/polarbot")
                    else listOf("etc/systemd/system/polarbot-$instance.service", "etc/polarbot-$instance")),
                Component.POLARMANAGER to listOf("etc/systemd/system/polarmanager.service", "etc/polarmanager"),
                Component.MINECRAFT to listOf(if (instance == null) "etc/polar-games/mc1.env" else "etc/polar-games/mc-$instance.env"),
                Component.STORMWORKS to listOf("etc/polar-games/stormworks.env"),
            )) {
                rels.firstOrNull { Files.exists(at(it)) }?.let { found[c] = "/$it" }
            }
            // Marker lines: "polarbot" (the default instance), "polarbot@staging" (an instance); PolarManager is shared.
            val ours = runCatching { Files.readAllLines(at(OWNED_MARKER)) }.getOrDefault(emptyList()).mapNotNull { line ->
                val id = line.trim()
                val c = Component.entries.firstOrNull { it.id == id.substringBefore('@') } ?: return@mapNotNull null
                val inst = id.substringAfter('@', "").ifEmpty { null }
                c.takeIf { inst == instance || (c == Component.POLARMANAGER && inst == null) }
            }.toSet()
            return SystemState(found, ours)
        }
    }
}

/** Extra steps and omissions of an install run (the defaults are the plain steps). */
data class InstallPolicy(
    /** Back up what is adopted before the scripts touch it. */
    val backup: Set<Component> = emptySet(),
    /** Write the marker of what was installed. */
    val record: Boolean = false,
    /** Add the game's client to PolarManager's config (not when that manager is somebody else's). */
    val registerGames: Boolean = true,
    /** Install exactly the given components (no implied PolarManager). */
    val exact: Boolean = false,
    /** Existing components updated in place on request (--adopt); not recorded as installed by PolarInstall. */
    val adopted: Set<Component> = emptySet(),
    /** Components that keep the credentials they have (no new token is set). */
    val keepCredentials: Set<Component> = emptySet(),
    /** An existing Minecraft server or proxy folder: only PolarBridge is added to it (nothing else is installed or changed). */
    val minecraftDir: String? = null,
    /** The owner accepted the Minecraft EULA in PolarInstall: install-paper writes eula=true. */
    val acceptEula: Boolean = false,
    /** A named instance (a bot polarbot-NAME, a game mc-NAME) on a channel next to the default ones; they share PolarManager. */
    val instance: String? = null,
    val channel: String = "stable",
    val release: String = "",
    val site: String = "",
)

/** [install] is what actually runs; [skipped] maps each component left alone to why. */
data class Reconciled(val install: Set<Component>, val skipped: Map<Component, String>, val policy: InstallPolicy)

/**
 * The default is to leave existing components alone: a found component that PolarInstall did not install is
 * skipped unless [adopt] (then it is updated in place, backed up first). A game needs PolarManager, so a foreign
 * manager that is left alone also means the game is not registered in it.
 */
fun reconcile(wanted: Set<Component>, state: SystemState, adopt: Boolean, repair: Boolean = false, minecraftDir: String? = null, instance: String? = null): Reconciled {
    val skipped = linkedMapOf<Component, String>()
    val install = linkedSetOf<Component>()
    val backup = linkedSetOf<Component>()
    // For an existing server only PolarBridge goes in: no PolarManager is implied and nothing is registered.
    val full = if (minecraftDir != null && Component.MINECRAFT in wanted) wanted else withImplied(wanted)
    // The game parts are shared (polar-game@.service, /usr/local/lib/polar-games): a foreign game blocks the other one too.
    val games = setOf(Component.MINECRAFT, Component.STORMWORKS)
    val foreignGame = state.found.keys.firstOrNull { it in games && it !in state.ours }
    val adoptedNow = linkedSetOf<Component>()
    for (c in full) {
        if (c == Component.MINECRAFT && minecraftDir != null) { install += c; continue }
        if (c == Component.POLARMANAGER && state.found[c] != null && (instance != null || (c !in wanted && c in state.ours))) {
            skipped[c] = "PolarManager is shared by all instances and stays as it is" // an instance run, or a game update that only implies it, never updates it
            continue
        }
        val where = state.found[c] ?: if (c in games) foreignGame?.let { state.found[it] } else null
        when {
            where == null || c == Component.TESSERACT -> install += c
            c in state.ours -> { install += c; backup += c } // an update: backed up first, credentials kept
            adopt -> { install += c; backup += c; adoptedNow += c }
            else -> skipped[c] = "$where exists and was not installed by PolarInstall; left alone (--adopt updates it in place, with a backup)"
        }
    }
    // A manager that exists but is not PolarInstall's: its config is not touched (an instance's own manager skip is not that).
    val managerLeftAlone = Component.POLARMANAGER in skipped && !(Component.POLARMANAGER in state.ours)
    val needsManager = full.any { it == Component.MINECRAFT || it == Component.STORMWORKS }
    return Reconciled(
        install, skipped,
        InstallPolicy(instance = instance, minecraftDir = minecraftDir, backup = backup, adopted = adoptedNow, keepCredentials = if (repair) emptySet() else backup, record = true, registerGames = !(managerLeftAlone && needsManager), exact = true),
    )
}

/**
 * Minecraft servers and proxies that are already here (not PolarInstall's own under /srv/polar-games): the
 * WorkingDirectory of systemd units, and a few usual folders, kept when they hold server.properties or velocity.toml.
 * Best effort: folders this user cannot read are not found; the user can always give a path.
 */
fun findMinecraftServers(root: Path = Paths.get("/"), home: Path? = System.getProperty("user.home")?.let { Paths.get(it) }): List<String> {
    val dirs = linkedSetOf<Path>()
    runCatching {
        Files.newDirectoryStream(root.resolve("etc/systemd/system"), "*.service").use { units ->
            for (u in units) runCatching {
                Files.readAllLines(u)
                    .filter { it.startsWith("WorkingDirectory=") }
                    .forEach { dirs.add(Paths.get(it.removePrefix("WorkingDirectory=").trim())) }
            }
        }
    }
    for (rel in listOf("srv/minecraft", "opt/minecraft", "srv/mc", "srv/minecraft-server")) dirs.add(root.resolve(rel))
    home?.let { h -> listOf("minecraft", "server", "mc").forEach { dirs.add(h.resolve(it)) } }
    return dirs.filter { d ->
        !d.startsWith(root.resolve("srv/polar-games")) &&
            (Files.exists(d.resolve("server.properties")) || Files.exists(d.resolve("velocity.toml")))
    }.map { it.toString() }
}
