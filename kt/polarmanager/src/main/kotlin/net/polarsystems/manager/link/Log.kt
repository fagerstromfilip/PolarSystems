package net.polarsystems.manager.link

import net.polarsystems.manager.app.now
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.mask
import java.time.Instant

const val LOG_USAGE = "usage: polarmanager log [--client NAME] [--since 30m|12h|7d] [--limit N] [--follow] [--export FILE]\n       polarmanager debug on|off|status"

/** `30m`, `12h`, `7d`, `90s` in seconds; `null` for anything else. */
internal fun parseSince(s: String): Long? {
    val m = Regex("(\\d{1,6})([smhd])").matchEntire(s) ?: return null
    return m.groupValues[1].toLong() * when (m.groupValues[2]) { "s" -> 1L; "m" -> 60L; "h" -> 3_600L; else -> 86_400L }
}

/**
 * `polarmanager log`: the manager's event log (the audit log: connections, requests, commands with who ran them, game events,
 * moderation, server state, backups, and chat when `[events] chat` is on), oldest first, secrets masked. Kept `[events] days`
 * (7 by default); debug entries 24 hours. `--follow` keeps printing new entries; `--export FILE` writes the window to a new
 * owner-only file (up to 200000 entries) instead of printing it.
 */
fun runLogCommand(
    config: Config, client: String?, since: String?, limit: Int?,
    out: (String) -> Unit = ::println, err: (String) -> Unit = System.err::println,
    follow: Boolean = false, export: String? = null, stop: () -> Boolean = { false },
): Int {
    val window = parseSince(since ?: if (export != null) "7d" else "24h") ?: run { err("--since must look like 30m, 12h or 7d\n$LOG_USAGE"); return 2 }
    val n = limit ?: if (export != null) 200_000 else 100
    if (n !in 1..(if (export != null) 200_000 else 1000)) { err("--limit must be 1 to ${if (export != null) 200_000 else 1000}"); return 2 }
    if (follow && export != null) { err("--follow and --export cannot be combined"); return 2 }
    val store = Store.open(config.database.path)
    val maxId = store.auditMaxId()
    val rows = store.auditList(now() - window, client, n).reversed()
    if (export != null) {
        val path = java.nio.file.Path.of(export)
        try {
            val perms = java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
            java.nio.file.Files.createFile(path, perms)
            java.nio.file.Files.write(path, rows.map { line(it) })
        } catch (e: java.nio.file.FileAlreadyExistsException) { err("polarmanager: $export exists; choose a new file"); return 1
        } catch (e: java.io.IOException) { err("polarmanager: cannot write $export (${e.javaClass.simpleName})"); return 1
        } catch (e: UnsupportedOperationException) { err("polarmanager: cannot create an owner-only file here"); return 1 }
        out("${rows.size} events written to $export")
        return 0
    }
    if (rows.isEmpty() && !follow) out("no events")
    for (r in rows) out(line(r))
    var last = maxId
    while (follow && !stop()) {
        for (r in store.auditAfter(last, client, 1000)) { out(line(r)); last = r.id }
        Thread.sleep(1000)
    }
    return 0
}

private fun line(r: Store.AuditRow) = "${Instant.ofEpochSecond(r.at)}\t${r.client}\t${r.action}\t${r.game ?: "-"}\t${clean(mask(r.detail))}"

/** `polarmanager debug on|off|status`: debug mode writes every protocol frame and action into the event log (very spammy, 24 hours at most). */
fun runDebugCommand(config: Config, flag: java.nio.file.Path, arg: String?, out: (String) -> Unit = ::println, err: (String) -> Unit = System.err::println): Int {
    when (arg) {
        "on" -> try { java.nio.file.Files.write(flag, ByteArray(0)) } catch (e: java.io.IOException) { err("polarmanager: cannot write $flag (${e.javaClass.simpleName})"); return 1 }
        "off" -> try { java.nio.file.Files.deleteIfExists(flag) } catch (e: java.io.IOException) { err("polarmanager: cannot remove $flag (${e.javaClass.simpleName})"); return 1 }
        "status", null -> {}
        else -> { err(LOG_USAGE); return 2 }
    }
    val on = java.nio.file.Files.exists(flag) || config.log.debug
    out("debug mode is ${if (on) "ON" else "off"}${if (config.log.debug) " (config [log] debug)" else ""}")
    if (arg == "on") out("WARNING: every protocol frame and action is logged (spammy); entries are kept 24 hours, at most 100000. Turn it off with `polarmanager debug off`; the running manager notices within 5 seconds.")
    return 0
}

/** One line, no tabs and no invisible or direction-changing characters: a chat line must not forge the columns an admin reads. */
private fun clean(s: String): String = s.map { c -> if (c.isISOControl() || Character.getType(c).let { it == Character.FORMAT.toInt() || it == Character.LINE_SEPARATOR.toInt() || it == Character.PARAGRAPH_SEPARATOR.toInt() }) ' ' else c }.joinToString("")
