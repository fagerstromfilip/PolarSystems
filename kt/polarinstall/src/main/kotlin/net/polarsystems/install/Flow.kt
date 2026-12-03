package net.polarsystems.install

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/** The release asset holding the deploy scripts. */
const val DEPLOY_TARBALL = "polarsystems-deploy.tar.gz"

/**
 * What [InstallFlow] tells a front end while it works. The bot token is never passed to a listener.
 * [download] may be called on an HTTP client thread.
 */
interface FlowListener {
    /** A new stage of the work begins, e.g. "Download". */
    fun phase(text: String) {}

    /** [done] bytes of [name] have arrived; [total] is null when unknown. Starts at 0 for each attempt. */
    fun download(name: String, done: Long, total: Long?) {}

    /** Step [index] (1-based) of [count] starts. */
    fun stepStarted(index: Int, count: Int, description: String) {}

    /** Steps up to [index] ran; [exitCode] is non-zero when one of them failed. */
    fun stepFinished(index: Int, exitCode: Int) {}

    /** A line of output for the user (warnings, script output from runners that capture it). */
    fun log(line: String) {}
}

/**
 * Runs install or uninstall steps in [stageDir], stopping at the first failure; returns its exit code (0 = all passed).
 * The runner reports each step to [listener] (`stepStarted`, `stepFinished`) and passes on any output it captures
 * (`log`). It wipes [token] when done.
 */
fun interface StepRunner {
    fun run(steps: List<Step>, stageDir: Path, token: CharArray?, listener: FlowListener): Int
}

/** A private temporary directory holding the downloaded release files; [close] deletes it as far as possible. */
class Stage(val dir: Path, private val onLeftover: (Path) -> Unit = {}) : AutoCloseable {
    override fun close() {
        deleteTree(dir)
        if (Files.exists(dir)) onLeftover(dir)
    }

    /** Deletes [root] as far as possible, carrying on past entries that cannot be removed. */
    private fun deleteTree(root: Path) {
        val paths = runCatching { Files.walk(root).use { w -> w.toList() } }.getOrDefault(listOf(root))
        for (p in paths.sortedDescending()) {
            runCatching {
                if (!Files.isSymbolicLink(p)) p.toFile().setWritable(true)
                Files.deleteIfExists(p)
            }
        }
    }
}

/**
 * The install and uninstall flow shared by the terminal menu and the window app: download and verify
 * the release files, stage them with a Java runtime, and hand the round-1 steps to [runner].
 * Questions (what to install, the token, confirmation) are the front end's job.
 */
class InstallFlow(
    val platform: Platform,
    val release: String,
    val sums: Sums,
    val bases: List<URI>,
    val listener: FlowListener,
    val runner: StepRunner,
    val isRoot: Boolean,
    private val javaHome: Path = Paths.get(System.getProperty("java.home")),
    /** A named instance (bot polarbot-NAME, game mc-NAME) next to the default ones; they share PolarManager. */
    val instance: String? = null,
    val channel: String = "stable",
    val site: String = "",
    /** What is already installed (Linux); existing components that PolarInstall did not install are left alone unless [adopt]. */
    val state: SystemState = SystemState.detect(platform.os, instance = instance),
    val adopt: Boolean = false,
    /** An existing Minecraft server folder: PolarBridge only is added to it. */
    val minecraftDir: String? = null,
) {
    private val downloader = Downloader(bases, sums, onProgress = listener::download)

    /** What an install of [components] really does here: existing components are skipped unless adopted. */
    fun reconciled(components: Set<Component>, acceptEula: Boolean = false, repair: Boolean = false): Reconciled {
        val r = if (platform.os == Os.LINUX) reconcile(components, state, adopt, repair, minecraftDir, instance) else Reconciled(components, emptyMap(), InstallPolicy())
        return r.copy(policy = r.policy.copy(acceptEula = acceptEula, channel = channel, release = release, site = site))
    }

    private fun skippedNotes(r: Reconciled) = r.skipped.map { (c, why) -> "# ${c.title}: $why" }

    /** The install commands for [components], as `--plan` shows them (with what is left alone). */
    fun planText(components: Set<Component>, acceptEula: Boolean = false): String {
        val r = reconciled(components, acceptEula)
        return (skippedNotes(r) + newStage().use { renderPlan(installSteps(platform, r.install, it.dir, isRoot, r.policy)) })
            .filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun ours(): Set<Component>? = if (platform.os == Os.LINUX) state.ours else null

    /** The uninstall commands, as `--uninstall --plan` shows them. */
    fun uninstallPlanText(purge: Boolean): String =
        newStage().use { renderPlan(uninstallSteps(platform, purge, it.dir, isRoot, ours = ours(), instance = instance)) }

    /**
     * Downloads and verifies what [components] need, unpacks the deploy scripts and copies this Java
     * runtime to `<stage>/jre`. On failure nothing is left behind and the exception propagates.
     */
    fun stage(components: Set<Component>): Stage {
        val stage = newStage()
        try {
            listener.phase("Download")
            val needed = withImplied(components)
            for (jar in listOfNotNull(
                "polarbot.jar".takeIf { Component.POLARBOT in needed },
                "polarmanager.jar".takeIf { Component.POLARMANAGER in needed },
            )) {
                fetch(jar, stage.dir)
            }
            fetchDeploy(stage.dir)
            val jre = stage.dir.resolve("jre")
            listener.phase("Java runtime -> $jre")
            copyTree(javaHome, jre)
            denyOthersWrite(jre)
            return stage
        } catch (e: Throwable) {
            stage.close()
            throw e
        }
    }

    /**
     * Stages [components] and runs their install steps; the stage is always deleted.
     * Takes ownership of [token]: it is wiped (overwritten with NULs) before this returns, even on failure,
     * so the caller must not use it afterwards.
     */
    fun install(components: Set<Component>, token: CharArray?, acceptEula: Boolean = false, repair: Boolean = false): Int {
        try {
            val r = reconciled(components, acceptEula, repair)
            skippedNotes(r).forEach { listener.log(it.removePrefix("# ")) }
            if (r.install.isEmpty()) return 0
            return stage(r.install).use { st ->
                runner.run(installSteps(platform, r.install, st.dir, isRoot, r.policy), st.dir, token, listener)
            }
        } finally {
            token?.fill('\u0000')
        }
    }

    /**
     * Fetches the deploy scripts and runs the uninstall steps; [purge] also deletes configuration and data.
     * [managerInstalled] says whether the PolarManager step is part of the run; a front end that shows a
     * summary first passes the value it summarised so the summary and the run agree.
     */
    fun uninstall(purge: Boolean, managerInstalled: Boolean = managerPresent(purge), only: Set<Component>? = null): Int = newStage().use { st ->
        fetchDeploy(st.dir)
        runner.run(uninstallSteps(platform, purge, st.dir, isRoot, managerInstalled, ours()?.let { o -> only?.let { o.intersect(it) } ?: o }, instance), st.dir, null, listener)
    }

    private fun newStage() = Stage(stageDir()) {
        listener.log("warning: could not remove $it completely; delete it manually")
    }

    /** On Windows the elevated app stages in a fresh Administrators/SYSTEM-only folder, not the user-writable %TEMP%. */
    private fun stageDir(): Path {
        if (platform.os != Os.WINDOWS || File.separatorChar != '\\') return Files.createTempDirectory("polarinstall-stage-")
        val dir = Files.createTempDirectory(Paths.get(System.getenv("ProgramData") ?: "C:\\ProgramData"), "PolarInstall-stage-")
        val p = ProcessBuilder(
            "icacls", dir.toString(), "/inheritance:r",
            "/grant:r", "*S-1-5-32-544:(OI)(CI)F", "*S-1-5-18:(OI)(CI)F",
        ).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        if (p.waitFor() != 0) {
            Files.deleteIfExists(dir)
            throw java.io.IOException("could not restrict $dir to administrators")
        }
        return dir
    }

    private fun fetch(name: String, dir: Path): Path {
        listener.download(name, 0, null)
        return downloader.fetch(name, dir.resolve(name))
    }

    private fun fetchDeploy(dir: Path) {
        listener.phase("Download $DEPLOY_TARBALL")
        val tarball = fetch(DEPLOY_TARBALL, dir)
        // The tarball stays: an elevated run copies, re-verifies and re-extracts it in a root-owned directory (see renderRunScript).
        extractTarGz(tarball, dir)
    }

    /** `chmod -R go-w`: the copied runtime is later installed as root, so nobody else may alter it. */
    private fun denyOthersWrite(root: Path) {
        Files.walk(root).use { w ->
            w.forEach { p ->
                if (Files.isSymbolicLink(p)) return@forEach
                runCatching {
                    Files.setPosixFilePermissions(
                        p, Files.getPosixFilePermissions(p) - PosixFilePermission.GROUP_WRITE - PosixFilePermission.OTHERS_WRITE,
                    )
                }
            }
        }
    }

    private fun copyTree(src: Path, dest: Path) {
        Files.walk(src).use { w ->
            w.forEach { p ->
                val t = dest.resolve(src.relativize(p).toString())
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(t)
                else Files.copy(p, t, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
            }
        }
    }
}
