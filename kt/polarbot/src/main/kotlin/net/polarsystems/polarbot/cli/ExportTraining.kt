package net.polarsystems.polarbot.cli

import net.polarsystems.polarbot.config.Config
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.TrainingExample
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

// Offline subcommand (Rust `cli.rs`): `polarbot export-training --out <file.jsonl>`.

class ExportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Opens the configured DB, writes every training example as one JSON line to [out] (created with mode 0600), and
 * deletes the exported rows. Returns the number written.
 *
 * Crash-safe: [out] must not exist yet (an earlier export is never overwritten); the rows are deleted only after the
 * file is completely written and fsynced, in the same transaction that read them. A failure before that leaves every
 * row in the DB and removes the partial file.
 */
fun exportTraining(config: Config, out: Path): Int {
    val dbPath = config.database.path
    // `Db.open` would create an empty DB at a wrong path; refuse instead.
    if (!Files.isRegularFile(dbPath)) throw ExportException("database $dbPath does not exist")
    val log = LoggerFactory.getLogger("net.polarsystems.polarbot.cli")
    Db.open(dbPath).use { db ->
        var created = false
        try {
            return ScanRepo(db).exportTrainingExamplesWith { examples ->
                FileChannel.open(out, createOptions(), *privateAttrs()).use { ch ->
                    created = true
                    val bytes = examples.joinToString("") { toJsonLine(it) + "\n" }.toByteArray()
                    val buf = ByteBuffer.wrap(bytes)
                    while (buf.hasRemaining()) ch.write(buf)
                    ch.force(true)
                }
                syncParentDir(out)
            }.size
        } catch (e: Exception) {
            if (created) {
                // Nothing was deleted (the transaction rolled back), so the file is redundant; a complete copy would
                // only cause duplicates later.
                try {
                    Files.deleteIfExists(out)
                } catch (rm: IOException) {
                    log.warn("could not remove export file out={} error={}", out, rm.toString())
                }
            }
            throw if (e is ExportException) e else ExportException(e.toString(), e)
        }
    }
}

private fun createOptions() = setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW)

private fun privateAttrs() =
    if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
        arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    } else {
        emptyArray()
    }

/** Makes the new directory entry durable (POSIX; a no-op elsewhere). */
private fun syncParentDir(path: Path) {
    if ("posix" !in FileSystems.getDefault().supportedFileAttributeViews()) return
    val parent = path.toAbsolutePath().parent ?: return
    FileChannel.open(parent, StandardOpenOption.READ).use { it.force(true) }
}

/** One example as serde_json writes it: `{"id":…,"text":…,"category":…,"verdict":…,"created_at":…}`. */
internal fun toJsonLine(e: TrainingExample): String =
    """{"id":${e.id},"text":${jsonString(e.text)},"category":${jsonString(e.category)},"verdict":${jsonString(e.verdict.wire)},"created_at":${e.createdAt}}"""

/** serde_json's string escaping: `"` `\` and control characters only; everything else verbatim. */
internal fun jsonString(s: String): String = buildString(s.length + 2) {
    append('"')
    for (c in s) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }
    append('"')
}
