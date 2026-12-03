package net.polarsystems.install

import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID

private val TOKEN_FLAGS = setOf("--token-file", "-TokenFile")

private fun defaultExec(command: List<String>, workDir: Path): Int =
    ProcessBuilder(command).directory(workDir.toFile()).inheritIO().start().waitFor()

/**
 * [step]'s command with the token file path put in, or, when there is no token file, without the
 * token flag so the script uses the stored token or prompts itself.
 */
internal fun stepCommand(step: Step, tokenFile: Path?): List<String> {
    if (!step.needsToken) return step.command
    if (tokenFile != null) return step.command.map { if (it == TOKEN_PLACEHOLDER) tokenFile.toString() else it }
    val out = ArrayList<String>()
    var i = 0
    while (i < step.command.size) {
        if (step.command[i] in TOKEN_FLAGS && step.command.getOrNull(i + 1) == TOKEN_PLACEHOLDER) i += 2
        else out += step.command[i++]
    }
    return out
}

/**
 * Runs the steps one by one in this process's terminal, with their output inherited. `sudo` steps do not run
 * from the user-writable stage: one `sudo` call first makes a root-owned copy ([rootCopyLines]) that is
 * re-checked against [sums], the steps run from it, and it is deleted afterwards.
 */
class Runner(
    private val sums: Sums,
    private val os: Os = Os.LINUX,
    private val writeToken: (Path, CharArray) -> Unit = ::defaultWriteToken,
    val exec: (List<String>, Path) -> Int = ::defaultExec,
) : StepRunner {

    /** Runs [steps] in order, stopping at the first non-zero exit code, which is returned (0 if all passed). */
    override fun run(steps: List<Step>, stageDir: Path, token: CharArray?, listener: FlowListener): Int {
        var file: PrivateTokenFile? = null
        val s = stageDir.toString()
        val rootDir = if (steps.any { it.command.firstOrNull() == "sudo" }) Paths.get("/var/tmp", "polarinstall-root-" + UUID.randomUUID()) else null
        try {
            if (token != null && steps.any { it.needsToken }) file = PrivateTokenFile.create(token, writeToken)
            if (rootDir != null) {
                val w = shellQuote(rootDir.toString())
                val prep = (listOf("set -euo pipefail", "mkdir -m 0700 $w") + rootCopyLines(stageDir, w, sums, os)).joinToString("\n")
                val code = exec(listOf("sudo", "/bin/bash", "-c", prep), stageDir)
                if (code != 0) return code
            }
            steps.forEachIndexed { i, step ->
                listener.stepStarted(i + 1, steps.size, step.description)
                val cmd = stepCommand(step, file?.path)
                val code = exec(if (rootDir == null) cmd else cmd.map { rebase(it, s, rootDir.toString()) }, stageDir)
                listener.stepFinished(i + 1, code)
                if (code != 0) return code
            }
            return 0
        } finally {
            rootDir?.let { exec(listOf("sudo", "rm", "-rf", "--", it.toString()), stageDir) }
            token?.fill('\u0000')
            file?.close()
        }
    }
}
