package net.polarsystems.install

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** Stands in for the token file path in [Step.command]; [Runner], [ElevatedRunner] and [renderPlan] substitute it. */
const val TOKEN_PLACEHOLDER = "@TOKEN_FILE@"

data class Step(val description: String, val command: List<String>, val needsToken: Boolean)

private fun step(description: String, command: List<String>) =
    Step(description, command, TOKEN_PLACEHOLDER in command)

private val MANAGER_UNIT: Path = Paths.get("/etc/systemd/system/polarmanager.service")

/** What a plain uninstall keeps of PolarManager (config, data, backups); a later purge must still remove it. */
private val MANAGER_LEFTOVERS: List<Path> =
    listOf("/etc/polarmanager", "/var/lib/polarmanager", "/var/backups/polarmanager").map { Paths.get(it) }

/**
 * Whether the PolarManager uninstall step is needed: its unit exists, or (for a purge) anything an earlier
 * plain uninstall left behind. "Cannot tell" (no permission) counts as present.
 */
internal fun managerPresent(purge: Boolean, notExists: (Path) -> Boolean = { Files.notExists(it) }): Boolean =
    !notExists(MANAGER_UNIT) || (purge && MANAGER_LEFTOVERS.any { !notExists(it) })

fun installSteps(
    platform: Platform,
    wanted: Set<Component>,
    stageDir: Path,
    isRoot: Boolean,
    policy: InstallPolicy = InstallPolicy(),
): List<Step> {
    val components = if (policy.exact) wanted else withImplied(wanted)
    fun p(vararg parts: String): String = parts.fold(stageDir) { acc, s -> acc.resolve(s) }.toString()
    val jre = p("jre")
    return when (platform.os) {
        Os.LINUX -> {
            val sudo = if (isRoot) emptyList() else listOf("sudo")
            if (components.isEmpty()) return emptyList()
            buildList {
                fun script(name: String, vararg args: String) = sudo + listOf("/bin/bash", p("deploy", "linux", name)) + args
                if (policy.backup.isNotEmpty()) {
                    add(step("Back up what is adopted (/var/backups/polarinstall)", script("backup.sh", *policy.backup.map { it.id }.toTypedArray())))
                }
                add(step(
                    "Install Java and system dependencies",
                    sudo + listOf("/bin/bash", p("deploy", "linux", "deps.sh"), "--java") +
                        (if (Component.TESSERACT in components) listOf("--tesseract") else emptyList()) +
                        listOf("--jre", jre),
                ))
                // Recorded before the install steps: a step that fails midway leaves parts that are still ours.
                val inst = policy.instance
                fun markerId(c: Component) = if (inst != null && (c == Component.POLARBOT || c == Component.MINECRAFT)) "${c.id}@$inst" else c.id
                val recorded = components.filter { it != Component.TESSERACT && it !in policy.adopted && !(it == Component.MINECRAFT && policy.minecraftDir != null) }
                if (policy.record && recorded.isNotEmpty()) {
                    add(step("Record what PolarInstall installs", script("record.sh", "add", *recorded.map { markerId(it) }.toTypedArray())))
                }
                // The instances list (polarmanager list): name, kind, instance, channel, release, site (the game's port is read from the server).
                fun listed(name: String, kind: String) = step(
                    "List $name for polarmanager list",
                    script("instances.sh", "add", name, kind, inst ?: "-", policy.channel, policy.release, policy.site),
                )
                if (Component.POLARBOT in components) {
                    // An adopted bot keeps the credential it has: without --token-file install.sh leaves it alone.
                    val tokenArgs = if (Component.POLARBOT in policy.keepCredentials) emptyList() else listOf("--token-file", TOKEN_PLACEHOLDER)
                    add(step(
                        "Install PolarBot",
                        sudo + listOf("/bin/bash", p("deploy", "install.sh"), "--no-oauth") + tokenArgs +
                            (if (inst != null) listOf("--instance", inst) else emptyList()),
                    ))
                    if (inst != null && policy.registerGames) {
                        add(step("Connect the bot instance $inst to PolarManager", sudo + listOf("/bin/bash", p("deploy", "games", "register-game.sh"), "bot", "polarbot-$inst")))
                    }
                    if (policy.record) add(listed(if (inst != null) "polarbot-$inst" else "polarbot", "bot"))
                }
                if (Component.POLARMANAGER in components) {
                    add(step(
                        "Install PolarManager",
                        sudo + listOf(
                            "/bin/bash", p("deploy", "polarmanager", "install.sh"),
                            "--config-template", p("deploy", "polarmanager", "config-standalone.toml"),
                        ),
                    ))
                    if (policy.record) add(listed("polarmanager", "manager"))
                }
                fun games(script: String, vararg args: String) = sudo + listOf("/bin/bash", p("deploy", "games", script)) + args
                if (Component.MINECRAFT in components && policy.minecraftDir != null) {
                    // A server that is already there: only the matching PolarBridge jar goes in; nothing else is touched.
                    add(step("Add PolarBridge to the Minecraft server in ${policy.minecraftDir}", games("install-polarbridge-existing.sh", policy.minecraftDir, p("polarbridge"))))
                } else if (Component.MINECRAFT in components) {
                    // --accept-eula only after an explicit yes in PolarInstall (or --accept-minecraft-eula); else the owner accepts it later.
                    val gid = if (inst != null) "mc-$inst" else "mc1"
                    add(step("Install the Minecraft server (Paper)", games("install-paper.sh", "--no-start", "--jre", jre) +
                        (if (inst != null) listOf("--id", gid, "--port", "auto") else emptyList()) +
                        (if (policy.acceptEula) listOf("--accept-eula") else emptyList())))
                    add(step("Install PolarBridge", games("install-polarbridge.sh", gid, p("polarbridge"))))
                    if (policy.registerGames) add(step("Connect the Minecraft server to PolarManager", games("register-game.sh", "minecraft") + (if (inst != null) listOf("--id", gid) else emptyList())))
                    if (policy.record) add(listed(gid, "minecraft"))
                    add(step("Restart the Minecraft server if it is running", sudo + listOf("systemctl", "try-restart", "polar-game@$gid")))
                }
                if (Component.STORMWORKS in components) {
                    add(step("Set up the Stormworks server and PolarScript", games("install-stormworks.sh")))
                }
            }
        }
        // PolarBot is the only component available on macOS and Windows.
        Os.MAC -> {
            if (Component.POLARBOT !in components) return emptyList()
            val sudo = if (isRoot) emptyList() else listOf("sudo")
            listOf(step(
                "Install PolarBot",
                sudo + listOf("/bin/bash", p("deploy", "macos", "install.sh"), "--jre", jre, "--token-file", TOKEN_PLACEHOLDER),
            ))
        }
        Os.WINDOWS -> if (Component.POLARBOT !in components) emptyList() else listOf(step(
            "Install PolarBot",
            listOf(
                "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", p("deploy", "windows", "install.ps1"),
                "-Jre", jre, "-TokenFile", TOKEN_PLACEHOLDER,
            ),
        ))
    }
}

fun uninstallSteps(
    platform: Platform,
    purge: Boolean,
    stageDir: Path,
    isRoot: Boolean,
    managerInstalled: Boolean = managerPresent(purge),
    /** Linux: only what PolarInstall installed is removed (null: everything, as before the marker existed). */
    ours: Set<Component>? = null,
    /** A named bot instance: only that bot is removed (PolarManager is shared and stays). */
    instance: String? = null,
): List<Step> {
    fun p(vararg parts: String): String = parts.fold(stageDir) { acc, s -> acc.resolve(s) }.toString()
    val sudo = if (isRoot || platform.os == Os.WINDOWS) emptyList() else listOf("sudo")
    val flags = if (purge) listOf("--uninstall", "--purge") else listOf("--uninstall")
    return when (platform.os) {
        Os.LINUX -> buildList {
            if (instance != null) {
                if (ours == null || Component.POLARBOT in ours) {
                    add(step("Remove the PolarBot instance $instance", sudo + listOf("/bin/bash", p("deploy", "install.sh")) + flags + listOf("--instance", instance)))
                    add(step("Update the list of instances", sudo + listOf("/bin/bash", p("deploy", "linux", "instances.sh"), "remove", "polarbot-$instance")))
                    // The unit and the list entry are gone, so the instance is no longer "installed": always forget it here.
                    add(step("Update the record of what PolarInstall installed", sudo + listOf("/bin/bash", p("deploy", "linux", "record.sh"), "remove", "polarbot@$instance")))
                }
                return@buildList
            }
            if (managerInstalled && (ours == null || Component.POLARMANAGER in ours)) {
                add(step("Remove PolarManager", sudo + listOf("/bin/bash", p("deploy", "polarmanager", "install.sh")) + flags))
                add(step("Update the list of instances (PolarManager)", sudo + listOf("/bin/bash", p("deploy", "linux", "instances.sh"), "remove", "polarmanager")))
            }
            if (ours == null || Component.POLARBOT in ours) {
                add(step("Remove PolarBot", sudo + listOf("/bin/bash", p("deploy", "install.sh")) + flags))
                add(step("Update the list of instances (PolarBot)", sudo + listOf("/bin/bash", p("deploy", "linux", "instances.sh"), "remove", "polarbot")))
            }
            val removed = listOfNotNull(Component.POLARMANAGER.takeIf { managerInstalled }, Component.POLARBOT)
                .filter { ours == null || it in ours }
            // Only a purge forgets: a plain uninstall keeps configuration and data, which are still PolarInstall's.
            if (ours != null && purge && removed.isNotEmpty()) {
                add(step("Update the record of what PolarInstall installed", sudo + listOf("/bin/bash", p("deploy", "linux", "record.sh"), "remove") + removed.map { it.id }))
            }
        }
        Os.MAC -> listOf(step("Remove PolarBot", sudo + listOf("/bin/bash", p("deploy", "macos", "install.sh")) + flags))
        Os.WINDOWS -> listOf(step(
            "Remove PolarBot",
            listOf(
                "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", p("deploy", "windows", "install.ps1"), "-Uninstall",
            ) + (if (purge) listOf("-Purge") else emptyList()),
        ))
    }
}

internal fun shellQuote(s: String): String =
    if (s.isNotEmpty() && s.all { it.isLetterOrDigit() || it in "_@%+=:,./-" }) s
    else "'" + s.replace("'", "'\\''") + "'"

fun renderPlan(steps: List<Step>): String = steps.joinToString("\n") { st ->
    "# ${st.description}\n" + st.command.joinToString(" ") {
        if (it == TOKEN_PLACEHOLDER) "<token file>" else shellQuote(it)
    }
}
