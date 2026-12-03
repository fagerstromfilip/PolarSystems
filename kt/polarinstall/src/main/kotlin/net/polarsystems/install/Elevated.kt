package net.polarsystems.install

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** How an [ElevatedRunner] run ended. */
sealed interface RunResult {
    /** The steps ran (or the first failing one stopped them) with [code]; 0 = all passed. */
    data class Done(val code: Int) : RunResult

    /** The user dismissed or failed the operating system's password dialog; nothing ran. */
    data object Cancelled : RunResult
}

private const val STEP_MARK = "== polarinstall step "

/** The staged files the elevated script re-checks before it runs anything as root. */
private val CORE_FILES = listOf("polarbot.jar", "polarmanager.jar", DEPLOY_TARBALL)

/** Where the elevated script keeps its root-owned working copy; the unprivileged stage is never executed from. */
private const val ROOT_WORK_PREFIX = "/var/tmp/polarinstall-root"

/**
 * Shell lines that, working in the existing root-owned directory [w] (a shell word), copy the staged core files
 * and Java runtime out of the user-writable [stageDir], re-check the SHA-256 of the copies, and unpack the
 * deploy archive there. Everything root runs afterwards comes from [w].
 */
internal fun rootCopyLines(stageDir: Path, w: String, sums: Sums, os: Os): List<String> {
    val q = ::shellQuote
    val lines = mutableListOf("cd $w")
    val present = CORE_FILES.filter { Files.isRegularFile(stageDir.resolve(it)) && it in sums.entries }
    for (f in present) lines += "cp -P -- ${q(stageDir.resolve(f).toString())} ."
    if (Files.isDirectory(stageDir.resolve("jre"))) {
        lines += "cp -RP -- ${q(stageDir.resolve("jre").toString())} jre"
        lines += "chmod -R go-w jre"
    }
    if (present.isNotEmpty()) {
        val check = if (os == Os.MAC) "shasum -a 256 -c -" else "sha256sum -c -"
        val pairs = present.joinToString(" ") { "${q(sums.entries.getValue(it))} ${q(it)}" }
        lines += "printf '%s  %s\\n' $pairs | $check || " +
            "{ echo 'polarinstall: a downloaded file does not match its checksum; nothing was run' >&2; exit 1; }"
    }
    if (DEPLOY_TARBALL in present) lines += "tar -xzf ${q(DEPLOY_TARBALL)} --no-same-owner"
    return lines
}

/** [arg] with a leading [from] directory replaced by [to]; other arguments are returned unchanged. */
internal fun rebase(arg: String, from: String, to: String): String =
    if (arg == from || arg.startsWith("$from/")) to + arg.removePrefix(from) else arg

/**
 * The script a Linux or macOS run executes as root (passed as `bash -c` text, never as a file the user can
 * swap): it makes a root-owned 0700 directory, copies the staged core files and JRE there, re-checks their
 * SHA-256 and unpacks the deploy archive there ([rootCopyLines]), then runs each of [steps] from that copy
 * (paths under [stageDir] are redirected into it) with stdin from `/dev/null`, stopping at the first failure,
 * announcing each with marker lines and deleting the copy on the way out.
 * The steps' token path is already substituted; the token itself never appears in the script.
 */
fun renderRunScript(steps: List<Step>, stageDir: Path, sums: Sums, os: Os = Os.LINUX): String {
    val q = ::shellQuote
    val s = stageDir.toString()
    val lines = mutableListOf(
        "#!/bin/bash", "set -euo pipefail",
        "W=\$(mktemp -d $ROOT_WORK_PREFIX.XXXXXX)",
        // Keeps the script's exit code whatever rm does.
        "trap ${q("rc=\$?; cd /; rm -rf -- \"\$W\"; exit \$rc")} EXIT",
    )
    lines += rootCopyLines(stageDir, "\"\$W\"", sums, os)
    steps.forEachIndexed { i, st ->
        val n = "${i + 1}/${steps.size}"
        lines += "echo ${q("$STEP_MARK$n: ${st.description}")}"
        lines += "set +e"
        lines += st.command.joinToString(" ") { a ->
            if (a == s || a.startsWith("$s/")) "\"\$W\"" + q(a.removePrefix(s)).let { r -> if (r == "''") "" else r } else q(a)
        } + " </dev/null"
        lines += "rc=\$?"
        lines += "set -e"
        lines += "echo \"$STEP_MARK$n exit \$rc\""
        lines += "[ \"\$rc\" -eq 0 ] || exit \"\$rc\""
    }
    return lines.joinToString("\n", postfix = "\n")
}

/** Turns the marker lines of the elevated script into step events and passes every other line to [FlowListener.log]. */
internal class RunScriptOutput(private val listener: FlowListener) {
    private val started = Regex("== polarinstall step (\\d+)/(\\d+): (.*)")
    private val finished = Regex("== polarinstall step (\\d+)/\\d+ exit (-?\\d+)")

    /** True once any step has been announced, i.e. the elevated script really ran. */
    @Volatile var sawStep = false
        private set

    /** The exit code of the last step that reported one. */
    @Volatile var lastExit: Int? = null
        private set

    fun line(text: String) {
        started.matchEntire(text)?.let {
            sawStep = true
            listener.stepStarted(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3])
            return
        }
        finished.matchEntire(text)?.let {
            lastExit = it.groupValues[2].toInt()
            listener.stepFinished(it.groupValues[1].toInt(), it.groupValues[2].toInt())
            return
        }
        listener.log(text)
    }
}

/** Follows a file that another process appends to (`run.log`), handing complete lines to [onLine] until [stop]. */
internal class LogTail(private val path: Path, private val onLine: (String) -> Unit) {
    @Volatile private var stopping = false
    private var offset = 0L
    private val pending = ByteArrayOutputStream()
    private val thread = Thread {
        while (true) {
            val last = stopping
            drain()
            if (last) break
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                stopping = true
            }
        }
        if (pending.size() > 0) emit()
    }.apply { isDaemon = true }

    fun start() = thread.start()

    /** Reads what is left, delivers it, and returns when done. */
    fun stop() {
        stopping = true
        thread.join()
    }

    private fun emit() {
        onLine(pending.toString(StandardCharsets.UTF_8).trimEnd('\r'))
        pending.reset()
    }

    private fun drain() {
        if (!Files.exists(path)) return
        try {
            Files.newByteChannel(path).use { ch ->
                ch.position(offset)
                val buf = ByteBuffer.allocate(8192)
                while (ch.read(buf) > 0) {
                    buf.flip()
                    while (buf.hasRemaining()) {
                        val b = buf.get()
                        if (b == '\n'.code.toByte()) emit() else pending.write(b.toInt())
                    }
                    offset += buf.limit()
                    buf.clear()
                }
            }
        } catch (_: java.io.IOException) {
            // try again on the next round
        }
    }
}

/**
 * Runs a command with stdin from the null device, handing each line of its stdout and stderr to the
 * callback, and returns its exit code.
 */
typealias CaptureExec = (command: List<String>, workDir: Path, onLine: (String) -> Unit) -> Int

/** "Cp437" from `reg query ... /v OEMCP` output (`OEMCP    REG_SZ    437`), or null if it has no number. */
internal fun parseOemCodePage(regOutput: String): String? =
    Regex("REG_SZ\\s+(\\d+)").find(regOutput)?.let { "Cp" + it.groupValues[1] }

private fun oemCharset(): java.nio.charset.Charset? = runCatching {
    val p = ProcessBuilder("reg", "query", "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Nls\\CodePage", "/v", "OEMCP")
        .redirectErrorStream(true).start()
    if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
        p.destroyForcibly()
        return@runCatching null
    }
    parseOemCodePage(String(p.inputStream.readBytes(), StandardCharsets.ISO_8859_1))
        ?.let { java.nio.charset.Charset.forName(it) }
}.getOrNull()

/** Windows tools write in the console's (OEM) code page, not UTF-8. */
private fun outputCharset(): java.nio.charset.Charset {
    if (File.separatorChar != '\\') return StandardCharsets.UTF_8
    oemCharset()?.let { return it }
    for (key in listOf("sun.stdout.encoding", "native.encoding")) {
        System.getProperty(key)?.let { name -> runCatching { return java.nio.charset.Charset.forName(name) } }
    }
    return java.nio.charset.Charset.defaultCharset()
}

private fun defaultCaptureExec(command: List<String>, workDir: Path, onLine: (String) -> Unit): Int {
    val nullDevice = File(if (File.separatorChar == '\\') "NUL" else "/dev/null")
    val p = ProcessBuilder(command)
        .directory(workDir.toFile())
        .redirectErrorStream(true)
        .redirectInput(ProcessBuilder.Redirect.from(nullDevice))
        .start()
    p.inputStream.bufferedReader(outputCharset()).forEachLine(onLine)
    return p.waitFor()
}

private const val ONE_LINER = "use the one-line installer instead (curl -fsSL https://get.polarsystems.net/install.sh | sh)"

private fun pkexecOnPath(): Boolean = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
    .any { it.isNotEmpty() && File(it, "pkexec").let { f -> f.isFile && f.canExecute() } }

/**
 * Runs all steps with one OS password prompt: on Linux and macOS it passes a script
 * ([renderRunScript]) to `bash -c` elevated (`pkexec`, or `osascript ... with administrator privileges`);
 * on Windows the app is already elevated and the steps run directly. Scripts never see a terminal (stdin is
 * the null device) and the bot token travels only as a private file.
 *
 * Progress reaches the `listener` of [run]: step events and the scripts' output lines (Linux and Windows from
 * the process output, macOS by following `<stage>/run.log`). [lastResult] tells a dismissed password dialog
 * ([RunResult.Cancelled]) from a failing script; [run] returns the exit code either way.
 *
 * @param sums the core release sums the elevated script re-checks the staged files against.
 */
class ElevatedRunner(
    val os: Os,
    private val sums: Sums,
    val exec: CaptureExec = ::defaultCaptureExec,
    private val writeToken: (Path, CharArray) -> Unit = ::defaultWriteToken,
    private val pkexecFound: () -> Boolean = ::pkexecOnPath,
) : StepRunner {

    @Volatile var lastResult: RunResult = RunResult.Done(0)
        private set

    override fun run(steps: List<Step>, stageDir: Path, token: CharArray?, listener: FlowListener): Int {
        lastResult = RunResult.Done(0)
        var file: PrivateTokenFile? = null
        try {
            if (steps.isEmpty()) return 0
            if (token != null && steps.any { it.needsToken }) file = PrivateTokenFile.create(token, writeToken)
            val resolved = steps.map { it.copy(command = stepCommand(it, file?.path)) }
            val code = if (os == Os.WINDOWS) runDirect(resolved, stageDir, listener) else runScript(resolved, stageDir, listener)
            return code
        } finally {
            token?.fill('\u0000')
            file?.close { listener.log("warning: could not remove $it completely; delete it manually") }
        }
    }

    private fun runDirect(steps: List<Step>, stageDir: Path, listener: FlowListener): Int {
        // Right before running elevated: the staged files must still be the verified release files.
        try {
            for (f in CORE_FILES) if (f in sums.entries && Files.isRegularFile(stageDir.resolve(f))) sums.verify(f, stageDir.resolve(f))
        } catch (e: VerificationException) {
            listener.log("polarinstall: a downloaded file does not match its checksum; nothing was run (${e.message})")
            return finish(1)
        }
        steps.forEachIndexed { i, step ->
            listener.stepStarted(i + 1, steps.size, step.description)
            val code = exec(step.command, stageDir, listener::log)
            listener.stepFinished(i + 1, code)
            if (code != 0) return finish(code)
        }
        return finish(0)
    }

    private fun runScript(steps: List<Step>, stageDir: Path, listener: FlowListener): Int {
        if (os != Os.MAC && !pkexecFound()) {
            listener.log("pkexec was not found: $ONE_LINER")
            return finish(127)
        }
        // The script travels as an argument, not as a file in the user-writable stage that could be swapped.
        val script = renderRunScript(steps, stageDir, sums, os)
        val output = RunScriptOutput(listener)
        if (os != Os.MAC) {
            var noAgent = false
            val code = exec(listOf("pkexec", "/bin/bash", "-c", script), stageDir) {
                if (!output.sawStep && "No authentication agent" in it) noAgent = true
                output.line(it)
            }
            if (noAgent && code == 127) listener.log("No graphical password prompt is available: $ONE_LINER")
            return finish(code, cancelled = code in 126..127 && !output.sawStep && !noAgent)
        }
        val log = stageDir.resolve("run.log")
        // noclobber: root never overwrites a file (or follows a link to one) the user put at run.log.
        val inner = "set -C; /bin/bash -c ${shellQuote(script)} > ${shellQuote(log.toString())} 2>&1"
        val applescript = "do shell script \"" + inner.replace("\\", "\\\\").replace("\"", "\\\"") +
            "\" with administrator privileges"
        val osascriptOutput = mutableListOf<String>()
        val tail = LogTail(log, output::line).also { it.start() }
        val code = try {
            exec(listOf("osascript", "-e", applescript), stageDir) { osascriptOutput += it }
        } finally {
            tail.stop()
        }
        val cancelled = code == 1 && osascriptOutput.any { "-128" in it }
        if (!cancelled) osascriptOutput.forEach(listener::log)
        // osascript reports any failing script as exit 1; the real code is in the last marker of run.log.
        val real = if (!cancelled && code == 1) output.lastExit?.takeIf { it != 0 } ?: code else code
        return finish(real, cancelled)
    }

    private fun finish(code: Int, cancelled: Boolean = false): Int {
        lastResult = if (cancelled) RunResult.Cancelled else RunResult.Done(code)
        return code
    }
}
