package net.polarsystems.manager.games

import net.polarsystems.manager.config.MANAGER_TUNING
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.polarsystems.manager.config.isGameUnit
import net.polarsystems.proto.MAX_LOG_LINES
import net.polarsystems.proto.MAX_LOG_LINE_CHARS
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

// Game server logs for the website (`log_tail`): the last lines of a game's unit from the systemd journal. The manager
// service user is in the `systemd-journal` group for this (deploy/polarmanager/polarmanager-jvm.service).

/** The last [lines] log lines of a game unit, oldest first. Throws [ControlException]. */
interface JournalReader {
    suspend fun tail(unit: String, lines: Int): List<String>
}

/** Of the `journalctl` output only the newest this many bytes are kept. */
private const val MAX_OUTPUT_BYTES = MAX_LOG_LINES * MAX_LOG_LINE_CHARS * 4
/** At most this many `journalctl` processes run at once. */
private val MAX_CONCURRENT: Int get() = MANAGER_TUNING["limits.journal_concurrency"].toInt()

/** Reads [input] to its end keeping only the newest [MAX_OUTPUT_BYTES]; a first line cut by that is dropped. */
internal fun readNewest(input: java.io.InputStream): String {
    var buf = java.io.ByteArrayOutputStream()
    var truncated = false
    val chunk = ByteArray(8192)
    while (true) {
        val n = input.read(chunk)
        if (n < 0) break
        buf.write(chunk, 0, n)
        if (buf.size() > 2 * MAX_OUTPUT_BYTES) {
            val all = buf.toByteArray()
            buf = java.io.ByteArrayOutputStream().also { it.write(all, all.size - MAX_OUTPUT_BYTES, MAX_OUTPUT_BYTES) }
            truncated = true
        }
    }
    var bytes = buf.toByteArray()
    if (bytes.size > MAX_OUTPUT_BYTES) {
        bytes = bytes.copyOfRange(bytes.size - MAX_OUTPUT_BYTES, bytes.size)
        truncated = true
    }
    var text = bytes.toString(Charsets.UTF_8)
    if (truncated) text = text.substringAfter('\n', "")
    return text
}

/**
 * `journalctl -u <unit> -n <lines> -o cat --no-pager`: fixed arguments, no shell, only `polar-game@` units, 5 s timeout,
 * at most [MAX_CONCURRENT] at a time (on their own threads, not the common pool), output capped to [MAX_LOG_LINES]
 * newest lines of [MAX_LOG_LINE_CHARS] characters. Lines are [mask]ed before they are cut so a secret is never left
 * half-visible at the cut.
 */
class JournalctlReader(private val journalctl: String = "journalctl") : JournalReader {
    private val permits = java.util.concurrent.Semaphore(MAX_CONCURRENT)
    private val readers = java.util.concurrent.Executors.newFixedThreadPool(MAX_CONCURRENT) { r -> Thread(r, "journal-reader").apply { isDaemon = true } }

    override suspend fun tail(unit: String, lines: Int): List<String> = withContext(Dispatchers.IO) {
        if (!isGameUnit(unit)) throw ControlException("refusing to read the log of `$unit`: not a polar-game@ unit")
        val n = lines.coerceIn(1, MAX_LOG_LINES)
        if (!permits.tryAcquire(5, TimeUnit.SECONDS)) throw ControlException("journalctl error: too many reads in progress")
        try {
            val proc = try {
                ProcessBuilder(listOf(journalctl, "-u", unit, "-n", n.toString(), "-o", "cat", "--no-pager"))
                    .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            } catch (e: java.io.IOException) {
                net.polarsystems.db.SpawnGuard.check(e, "journalctl")
                throw ControlException("journalctl error: cannot run journalctl")
            }
            try {
                val out = CompletableFuture.supplyAsync({ readNewest(proc.inputStream) }, readers)
                val text = try {
                    out.get(5, TimeUnit.SECONDS)
                } catch (e: java.util.concurrent.TimeoutException) {
                    throw ControlException("journalctl error: timed out")
                } catch (e: java.util.concurrent.ExecutionException) {
                    throw ControlException("journalctl error: cannot read output")
                }
                if (!proc.waitFor(1, TimeUnit.SECONDS)) proc.destroyForcibly() else if (proc.exitValue() != 0) throw ControlException("journalctl error: exit status ${proc.exitValue()}")
                text.lines().dropLastWhile { it.isEmpty() }.takeLast(n).map { cut(mask(stripAnsi(it))) }
            } finally {
                // Also ends a read still blocked on the pipe.
                proc.destroyForcibly()
            }
        } finally {
            permits.release()
        }
    }
}

/** [s] cut to [MAX_LOG_LINE_CHARS] Unicode scalar values. */
internal fun cut(s: String): String =
    if (s.codePointCount(0, s.length) <= MAX_LOG_LINE_CHARS) s else s.substring(0, s.offsetByCodePoints(0, MAX_LOG_LINE_CHARS))
