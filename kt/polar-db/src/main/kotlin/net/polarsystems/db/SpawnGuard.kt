package net.polarsystems.db

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * A JVM that outlived an upgrade of its own Java package cannot start subprocesses any more (the new `jspawnhelper`
 * refuses the old JVM: "Incorrect Java version … This command is not for general use"). Every spawn failure goes
 * through [check]; when it looks like that, the process exits with [EXIT_RESPAWN] once so systemd (`Restart=on-failure`)
 * starts a fresh JVM. A missing binary (plain `error=2`) is not such a failure and is left to the caller.
 */
object SpawnGuard {
    /** EX_TEMPFAIL: not 78 (config error, never restarted), so `Restart=on-failure` restarts it. */
    const val EXIT_RESPAWN = 75

    private val markers = listOf("jspawnhelper", "Incorrect Java version", "not for general use")
    private val fired = AtomicBoolean(false)

    fun looksBroken(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(8).any { t -> t is IOException && markers.any { t.message.orEmpty().contains(it) } }

    /** Call from a `catch (IOException)` around `ProcessBuilder.start()`. Exits at most once. */
    fun check(e: IOException, what: String, exit: (Int) -> Unit = { exitProcess(it) }) {
        if (!looksBroken(e) || !fired.compareAndSet(false, true)) return
        System.err.println("FATAL: cannot start $what (${e.message?.lineSequence()?.firstOrNull()}); Java was probably upgraded under the running process. Exiting $EXIT_RESPAWN so systemd restarts it.")
        exit(EXIT_RESPAWN)
    }

    fun resetForTest() = fired.set(false)
}
