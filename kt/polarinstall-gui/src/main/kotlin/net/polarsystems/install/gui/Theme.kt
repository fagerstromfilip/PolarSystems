package net.polarsystems.install.gui

import net.polarsystems.install.Os
import java.util.concurrent.TimeUnit

object Theme {
    private const val RUN_TIMEOUT_SECONDS = 2L

    /** Whether the OS asks for a dark appearance; any failure to find out means light. */
    fun dark(os: Os, run: (List<String>) -> String? = ::runCommand): Boolean = when (os) {
        Os.WINDOWS -> run(
            listOf(
                "reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "/v", "AppsUseLightTheme",
            ),
        )?.let { out -> out.lineSequence().any { it.contains("AppsUseLightTheme") && it.trim().endsWith("0x0") } } ?: false
        Os.LINUX -> run(listOf("gsettings", "get", "org.gnome.desktop.interface", "color-scheme"))
            ?.contains("prefer-dark") ?: false
        // macOS follows the system through -Dapple.awt.application.appearance=system.
        Os.MAC -> false
    }

    /** Runs a command with a 2 s timeout; null when it is missing, fails or times out. */
    fun runCommand(cmd: List<String>): String? = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(nullFile())).start()
        // Drain the output first so a chatty command cannot block on a full pipe; the timeout still applies.
        val output = java.util.concurrent.CompletableFuture.supplyAsync { p.inputStream.readBytes() }
        if (!p.waitFor(RUN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            null
        } else if (p.exitValue() != 0) null else output.get(RUN_TIMEOUT_SECONDS, TimeUnit.SECONDS).toString(Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    private fun nullFile() = java.io.File(if (System.getProperty("os.name").lowercase().startsWith("windows")) "NUL" else "/dev/null")
}
