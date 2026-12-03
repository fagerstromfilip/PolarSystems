package net.polarsystems.install

import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import java.io.BufferedReader
import java.io.Console
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

const val INVITE_URL =
    "https://discord.com/oauth2/authorize?client_id=<APPLICATION_ID>&scope=bot%20applications.commands&permissions=1099511721094"
const val EULA_URL = "https://aka.ms/MinecraftEULA"
const val DOCS_URL = "https://docs.polarsystems.net/polarinstall/"
private const val NEEDS_SUMS =
    "run PolarInstall through install.sh / install.ps1 (it passes --sums), or pass --sums FILE"

fun main(args: Array<String>) {
    if (args.singleOrNull() == "--version") {
        println("polarinstall ${manifestRelease().removePrefix("v")}")
        exitProcess(0)
    }
    exitProcess(runInstaller(args.toList()))
}

private fun say(s: String = "") = println(s)
private fun err(s: String) = System.err.println("polarinstall: $s")

/** True when stdin and stdout are a terminal (JDK 22+ returns a Console even when redirected). */
private fun hasTerminal(console: Console?): Boolean {
    if (console == null) return false
    return runCatching { Console::class.java.getMethod("isTerminal").invoke(console) as Boolean }.getOrDefault(true)
}

private fun isRoot(os: Os): Boolean {
    if (os == Os.WINDOWS) return false
    return runCatching {
        val p = ProcessBuilder("id", "-u").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor() == 0 && out == "0"
    }.getOrDefault(false)
}

private class Ui(val prompter: Prompter?, private val terminal: Terminal?) : AutoCloseable {
    override fun close() {
        runCatching { terminal?.close() }
    }

    companion object {
        fun open(interactive: Boolean, console: Console?): Ui {
            if (!interactive) return Ui(null, null)
            val terminal = runCatching { TerminalBuilder.builder().system(true).dumb(true).build() }.getOrNull()
            if (terminal != null && !terminal.type.startsWith(Terminal.TYPE_DUMB)) {
                return Ui(JLinePrompter(terminal), terminal)
            }
            runCatching { terminal?.close() }
            val input = BufferedReader(InputStreamReader(System.`in`))
            return Ui(NumberedPrompter(input, System.out, console), null)
        }
    }
}

fun runInstaller(args: List<String>): Int {
    val platform = Platform.detect()
    if (platform == null) {
        err("unsupported platform ${System.getProperty("os.name")} / ${System.getProperty("os.arch")}")
        err("supported: linux-x64, linux-aarch64, mac-x64, mac-aarch64, windows-x64")
        return 2
    }
    val console = System.console()
    val interactive = hasTerminal(console)
    val o = when (val parsed = parseArgs(args, interactive, platform.os)) {
        is Parsed.Usage -> {
            if (parsed.error == null) {
                say(USAGE_TEXT)
                return 0
            }
            err(parsed.error)
            System.err.println(USAGE_TEXT)
            return 2
        }
        is Parsed.Run -> parsed.o
    }
    return try {
        Ui.open(interactive, console).use { ui ->
            Session(platform, o, ui.prompter).run()
        }
    } catch (e: PromptAborted) {
        err("cancelled (${e.message})")
        1
    } catch (e: Exception) {
        err(e.message ?: e.toString())
        1
    }
}

/** Prints the flow's progress exactly as the terminal installer always has. */
private class TerminalListener : FlowListener {
    private val announced = mutableSetOf<String>()

    override fun phase(text: String) = say("== $text")

    override fun download(name: String, done: Long, total: Long?) {
        // The deploy tarball has its own phase line; jars are listed once under "== Download".
        if (name != DEPLOY_TARBALL && synchronized(announced) { announced.add(name) }) say("   $name")
    }

    override fun log(line: String) = err(line)
}

/** Paths in steps built only for their descriptions (summaries); the real ones use the stage. */
private val SUMMARY_DIR: Path = Paths.get("stage")

private class Session(val platform: Platform, val o: Options, val prompter: Prompter?) {
    val os = platform.os

    fun run(): Int = if (o.uninstall) uninstall() else install()

    private fun flow(sums: Sums, root: Boolean) =
        InstallFlow(platform, o.release, sums, bases(o.release), TerminalListener(), Runner(sums, platform.os), root, instance = o.instance, channel = o.channel, site = o.site, adopt = o.adopt, minecraftDir = minecraftDir)

    /** A flow for `--plan`, which needs no sums file. */
    private fun planFlow(root: Boolean) = flow(Sums(emptyMap()), root)

    private fun sums(): Sums? {
        val sumsFile = o.sumsFile ?: run { err(NEEDS_SUMS); return null }
        return Sums.parse(Files.readString(sumsFile))
    }

    private fun uninstall(): Int {
        val root = isRoot(os)
        if (o.choice == Choice.PLAN) {
            say(planFlow(root).uninstallPlanText(o.purge))
            return 0
        }
        val sums = sums() ?: return 2
        say("== Uninstall")
        val manager = managerPresent(o.purge)
        val ours = if (os == Os.LINUX) SystemState.detect(os, instance = o.instance).ours else null
        val steps = uninstallSteps(platform, o.purge, SUMMARY_DIR, root, manager, ours, o.instance)
        if (steps.isEmpty()) {
            say("  Nothing installed by PolarInstall was found; nothing is removed (hand-deployed components are never touched).")
            return 0
        }
        steps.forEach { say("  - ${it.description}") }
        say(if (o.purge) "  Configuration, credentials and data are deleted too." else "  Configuration and data are kept.")
        if (!o.yes && !(prompter?.confirm("Remove now?", false) ?: false)) {
            say("Nothing was changed.")
            return 1
        }
        val code = flow(sums, root).uninstall(o.purge, manager)
        if (code != 0) {
            err("uninstall failed (exit status $code)")
            return code
        }
        say("== Done")
        say(if (o.purge) "PolarBot was removed with its configuration and data." else "PolarBot was removed. Configuration and data were kept; --uninstall --purge deletes them.")
        return 0
    }

    private fun chooseComponents(choice: Choice): Set<Component> {
        o.components?.let { return it }
        val start = preset(choice, os)
        if (choice != Choice.CUSTOM && choice != Choice.PLAN || prompter == null) return start
        val items = Component.entries.map { c ->
            c.title to (availability(c, os) as? Availability.Unavailable)?.reason
        }
        return prompter.checkboxes(
            "Components",
            items,
            Component.entries.indices.filterTo(mutableSetOf()) { Component.entries[it] in start },
        ).mapTo(linkedSetOf()) { Component.entries[it] }
    }

    private fun chooseMenu(): Choice {
        o.choice?.let { return it }
        if (o.components != null || prompter == null) return Choice.RECOMMENDED
        fun titles(c: Choice) = preset(c, os).joinToString(", ") { it.title }
        val entries = listOf(
            Choice.RECOMMENDED to "Recommended   ${titles(Choice.RECOMMENDED)}",
            Choice.EVERYTHING to "Everything    ${titles(Choice.EVERYTHING)} (not the game servers: choose Custom for Minecraft or Stormworks)",
            Choice.CUSTOM to "Custom        choose the components",
            Choice.EXPRESS to "Express       Recommended, asks only the token",
            Choice.PLAN to "Plan          show the commands, change nothing",
        )
        val i = prompter.select("PolarInstall ${o.release} for ${platform.id}: what should be installed?", entries.map { it.second }, 0)
        return entries[i].first
    }

    /** Which Minecraft server: a new Paper (PolarInstall installs it) or one that is already there (any platform PolarBridge supports). */
    private fun chooseMinecraft(components: Set<Component>) {
        if (Component.MINECRAFT !in components || minecraftDir != null || prompter == null || o.yes) return
        val names = listOf("Paper", "Purpur", "Spigot", "Folia", "Fabric", "NeoForge", "Velocity")
        val entries = listOf("Paper (PolarInstall installs a new server; recommended)") +
            names.drop(1).map { "$it (your own server: PolarInstall finds it and adds PolarBridge)" }
        if (prompter.select("Which Minecraft server platform?", entries, 0) == 0) return
        val found = findMinecraftServers()
        val other = "Another folder..."
        val pick = prompter.select("Where is the server?", found + other, 0)
        val typed = if (pick < found.size) found[pick] else prompter.text("Folder of the server")
        val dir = if (typed.startsWith("~/")) System.getProperty("user.home") + typed.drop(1) else typed
        if (dir.isBlank()) throw PromptAborted("no folder given")
        minecraftDir = dir
    }

    /** The Minecraft EULA: shown with its link, accepted only by an explicit yes here or --accept-minecraft-eula. */
    private fun acceptEula(components: Set<Component>): Boolean {
        if (Component.MINECRAFT !in components || minecraftDir != null) return false
        if (o.acceptMinecraftEula) return true
        if (prompter == null) return false
        say("Running a Minecraft server means accepting the Minecraft EULA: $EULA_URL")
        return prompter.confirm("Do you accept the Minecraft EULA?", false)
    }

    private fun token(components: Set<Component>): CharArray? {
        if (Component.POLARBOT !in components) return null
        return chooseToken(o.tokenFile, tokenStored(os), o.yes, prompter)
    }

    private var repair = false
    private var minecraftDir: String? = o.minecraftDir

    private enum class Rerun { UPDATE, CHANGE, REPAIR, UNINSTALL, QUIT }

    /** Asked when PolarInstall already installed something here: Update (default; with --yes it is the answer). */
    private fun rerunMenu(): Rerun {
        if (o.yes || prompter == null) return Rerun.UPDATE
        val entries = listOf(
            Rerun.UPDATE to "Update (recommended)   keeps all configuration, credentials and data; backs up first",
            Rerun.CHANGE to "Add or remove components",
            Rerun.REPAIR to "Repair                 reinstalls what is installed and asks for the bot token again",
            Rerun.UNINSTALL to "Uninstall",
            Rerun.QUIT to "Quit",
        )
        return entries[prompter.select("PolarSystems is already installed here: what now?", entries.map { it.second }, 0)].first
    }

    /** One line at the top: what is already on this machine (so nothing comes as a surprise later). */
    private fun reportExisting() {
        if (os != Os.LINUX) return
        val st = SystemState.detect(os, instance = o.instance)
        if (st.found.isEmpty()) return
        val parts = st.found.map { (c, where) -> "${c.title} ($where${if (c in st.ours) ", installed by PolarInstall" else ", not installed by PolarInstall: left alone unless --adopt"})" }
        say("Already on this machine: ${parts.joinToString("; ")}")
    }

    private fun install(): Int {
        reportExisting()
        val installed = if (os == Os.LINUX && o.choice == null && o.components == null) SystemState.detect(os, instance = o.instance).ours else emptySet()
        var chosen: Set<Component>? = null
        if (installed.isNotEmpty()) {
            say("Installed by PolarInstall: ${installed.joinToString(", ") { it.title }}")
            when (rerunMenu()) {
                Rerun.UPDATE -> chosen = installed
                Rerun.REPAIR -> { chosen = installed; repair = true }
                Rerun.UNINSTALL -> return uninstall()
                Rerun.QUIT -> { say("Nothing was changed."); return 0 }
                Rerun.CHANGE -> {
                    val items = Component.entries.map { c -> c.title to (availability(c, os) as? Availability.Unavailable)?.reason }
                    val picked = prompter!!.checkboxes(
                        "Components (ticked ones stay; untick to remove PolarBot or PolarManager)", items,
                        Component.entries.indices.filterTo(mutableSetOf()) { Component.entries[it] in installed },
                    ).mapTo(linkedSetOf()) { Component.entries[it] }
                    val removed = installed - picked
                    if (removed.any { it != Component.POLARBOT && it != Component.POLARMANAGER }) {
                        err("only PolarBot and PolarManager can be removed here; the game servers are kept")
                    }
                    val gone = removed.filterTo(linkedSetOf()) { it == Component.POLARBOT || it == Component.POLARMANAGER }
                    if (gone.isNotEmpty()) {
                        say("Removing: ${gone.joinToString(", ") { it.title }} (configuration and data are kept)")
                        if (!o.yes && !(prompter.confirm("Remove now?", false))) { say("Nothing was changed."); return 1 }
                        val sums = sums() ?: return 2
                        val code = flow(sums, isRoot(os)).uninstall(false, managerPresent(false), only = gone)
                        if (code != 0) { err("removal failed (exit status $code)"); return code }
                    }
                    chosen = picked - installed
                    if (chosen.isEmpty()) { say("== Done"); return 0 }
                }
            }
        }
        val choice = if (chosen != null) Choice.RECOMMENDED else chooseMenu()
        val components = chosen ?: chooseComponents(choice)
        if (components.isEmpty()) {
            say("Nothing selected.")
            return 0
        }
        chooseMinecraft(components)
        val root = isRoot(os)
        if (choice == Choice.PLAN) {
            say(planFlow(root).planText(components, o.acceptMinecraftEula))
            return 0
        }
        val sums = sums() ?: return 2
        val eula = acceptEula(components)
        val r = planFlow(root).reconciled(components, eula, repair)
        val token = token(r.install - r.policy.keepCredentials)
        try {
            say("== Summary")
            say("  Release:    ${o.release} (${platform.id})")
            say("  Components: ${r.install.joinToString(", ") { it.title }}")
            if (Component.POLARBOT in r.install - r.policy.keepCredentials) say("  Token:      " + when {
                token != null -> "new token will be stored"
                tokenStored(os) -> "keep the stored token"
                else -> "the install script will ask"
            })
            r.skipped.forEach { (c, why) -> say("  ! ${c.title}: $why") }
            if (r.install.isEmpty()) {
                say("Nothing to install: everything chosen is already on this machine.")
                return 0
            }
            installSteps(platform, r.install, SUMMARY_DIR, root, r.policy).forEach { say("  - ${it.description}") }
            if (!root && os != Os.WINDOWS) say("  Commands run through sudo; it may ask for your password.")
            if (!o.yes && choice != Choice.EXPRESS && !(prompter?.confirm("Install now?", true) ?: false)) {
                say("Nothing was changed.")
                return 1
            }
            val code = flow(sums, root).install(components, token, eula, repair)
            if (code != 0) {
                err("installation failed (exit status $code); see the output above")
                return code
            }
            finalSummary(r.install)
            return 0
        } finally {
            token?.fill('\u0000')
        }
    }

    private fun serviceState(): String = runCatching {
        val p = ProcessBuilder("systemctl", "is-active", "polarbot").redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText().trim().also { p.waitFor() }
    }.getOrDefault("unknown")

    private fun finalSummary(components: Set<Component>) {
        say("== Done")
        fun paths(c: Set<Component>) = installedPaths(os, c).forEach { (k, v) -> say("  ${"$k:".padEnd(9)}$v") }
        when (os) {
            Os.LINUX -> {
                if (Component.POLARBOT in components) {
                    say("PolarBot runs as the systemd service polarbot (${serviceState()}).")
                    paths(setOf(Component.POLARBOT))
                }
                val shown = withImplied(components)
                if (Component.POLARMANAGER in shown) {
                    say("PolarManager runs as the systemd service polarmanager.")
                    paths(setOf(Component.POLARMANAGER))
                }
                val games = shown.filterTo(linkedSetOf()) { it == Component.MINECRAFT || it == Component.STORMWORKS }
                if (games.isNotEmpty()) paths(games)
            }
            Os.MAC -> {
                say("PolarBot runs as the LaunchDaemon net.polarsystems.polarbot.")
                paths(components)
            }
            Os.WINDOWS -> {
                say("PolarBot runs as the scheduled task \\PolarSystems\\PolarBot.")
                paths(components)
            }
        }
        say()
        if (Component.POLARBOT in components) {
            say("Invite the bot to your server (put your application ID from the Discord Developer Portal in):")
            say("  $INVITE_URL")
        }
        say("Configure and uninstall: $DOCS_URL")
    }
}
