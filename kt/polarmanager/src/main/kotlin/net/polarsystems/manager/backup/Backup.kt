package net.polarsystems.manager.backup

import net.polarsystems.manager.app.now
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.manager.games.cliActor
import net.polarsystems.manager.games.mask
import net.polarsystems.proto.Origin
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

// Backups (0.8.0). PolarManager has no root: `backup now|restore` only drops a request file into its spool folder; the root helper
// (deploy/polarmanager/polar-backup, started by a systemd path unit) validates it again from scratch and does the work. The daily
// run is the helper's own timer. The helper reports every outcome back with `polarmanager backup event`, which lands in the event log.

const val BACKUP_USAGE = "usage: polarmanager backup list [TARGET]\n       polarmanager backup now [TARGET]          (TARGET: manager, bot, web or game-ID; default: everything)\n       polarmanager backup restore TARGET TIMESTAMP [--yes]"

private val TARGET_RE = Regex("manager|bot|web|game-[a-z0-9][a-z0-9-]{0,31}")
private val TS_RE = Regex("[0-9]{8}T[0-9]{6}Z")
private val LEVELS = setOf("ok", "skip", "alert", "fail", "restore")

data class BackupRow(val target: String, val ts: String, val bytes: Long, val sha: String)

/** The helper's index.txt: `target<TAB>timestamp<TAB>bytes<TAB>sha256` per archive, oldest first per target; malformed lines are skipped. */
fun readIndex(index: Path): List<BackupRow> = runCatching { Files.readAllLines(index) }.getOrDefault(emptyList()).mapNotNull { l ->
    val f = l.split('\t')
    if (f.size == 4 && TARGET_RE.matches(f[0]) && TS_RE.matches(f[1])) BackupRow(f[0], f[1], f[2].toLongOrNull() ?: 0, f[3]) else null
}.sortedWith(compareBy({ it.target }, { it.ts }))

/** `backup ...`; the exit status. Paths, terminal and clock are parameters (tests replace them). */
fun runBackupCommand(
    rest: List<String>, config: Config, yes: Boolean,
    out: (String) -> Unit = ::println, err: (String) -> Unit = System.err::println, readLine: () -> String? = ::readlnOrNull,
    actor: String = cliActor(), interactive: Boolean = System.console() != null,
    index: Path = config.backupDir.resolve("index.txt"),
    spool: Path = (config.database.path.toAbsolutePath().parent ?: Path.of(".")).resolve("backup"),
    statusDir: Path = Path.of("/run/polar-backup"),
    pollMs: Long = 2_000, timeoutSecs: Long = 3_600,
): Int {
    fun audit(client: String, action: String, detail: String) {
        runCatching { Store.open(config.database.path).audit(client, Origin.ADMIN, action, null, detail, now()) }
    }
    val sub = rest.firstOrNull()
    val a = rest.getOrNull(1)
    val b = rest.getOrNull(2)
    fun submit(op: String, target: String, ts: String): Int {
        val name = "$op-${now()}"
        val file = spool.resolve("$name.req")
        if (Files.exists(file)) { err("polarmanager: a $op request was just made; try again in a second"); return 1 }
        runCatching {
            Files.createDirectories(spool)
            val tmp = Files.createTempFile(spool, ".req-", ".tmp") // not matched by the helper's *.req
            Files.writeString(tmp, "op=$op\ntarget=$target\nts=$ts\nactor=${actor.filter { it.isLetterOrDigit() || it in "_.:@- " }.take(64)}\n")
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { err("polarmanager: cannot write the request ($it): is the backup helper installed?"); return 1 }
        out("$op $target: requested; the helper works in the background (details: polarmanager log)")
        var last: String? = null
        val deadline = System.currentTimeMillis() + timeoutSecs * 1000
        while (System.currentTimeMillis() < deadline) {
            val s = runCatching { Files.readString(statusDir.resolve("$name.status")).trim().lineSequence().first() }.getOrNull()
            if (s != null && s != last) { out(s); last = s }
            if (s == "done") return 0
            if (s?.startsWith("failed") == true) return 1
            Thread.sleep(pollMs)
        }
        err("still not finished; follow it with: journalctl -u polar-backup-request -f")
        return 1
    }
    when (sub) {
        "list" -> {
            if (rest.size > 2 || (a != null && !TARGET_RE.matches(a))) { err(BACKUP_USAGE); return 2 }
            val rows = readIndex(index).filter { a == null || it.target == a }
            if (rows.isEmpty()) out("no backups yet (the daily timer: systemctl list-timers polar-backup.timer)")
            for (r in rows) out("${r.target}\t${r.ts}\t${r.bytes / 1024} KB\t${r.sha.take(12)}")
            return 0
        }
        "now" -> {
            if (rest.size > 2 || (a != null && !TARGET_RE.matches(a))) { err(BACKUP_USAGE); return 2 }
            audit(actor, "backup_now", a ?: "all")
            return submit("now", a ?: "all", "none")
        }
        "restore" -> {
            if (a == null || b == null || rest.size != 3 || !TARGET_RE.matches(a) || !TS_RE.matches(b)) { err(BACKUP_USAGE); return 2 }
            if (readIndex(index).none { it.target == a && it.ts == b }) { err("polarmanager: no backup $a $b (polarmanager backup list $a)"); return 1 }
            if (!yes) {
                if (!interactive) { err("restoring replaces the current data of $a with the backup from $b\nrun again with --yes to do it"); return 2 }
                out("This stops $a, replaces its current data with the backup from $b (everything changed since is lost), and starts it again if it was running.")
                out("Type yes to restore (anything else cancels):")
                if (readLine()?.trim() != "yes") { err("cancelled"); return 1 }
            }
            audit(actor, "backup_restore", "$a $b")
            return submit("restore", a, b)
        }
        // The helper's report (run as polarmanager): `backup event LEVEL TARGET words...` -> event log.
        "event" -> {
            if (a !in LEVELS || b == null || !TARGET_RE.matches(b)) { err(BACKUP_USAGE); return 2 }
            audit("backup", "backup_$a", "$b: ${rest.drop(3).joinToString(" ").take(200)}")
            return 0
        }
    }
    err(BACKUP_USAGE)
    return 2
}
