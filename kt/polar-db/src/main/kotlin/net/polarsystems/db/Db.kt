package net.polarsystems.db

import org.sqlite.SQLiteConfig
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val READERS = 4

/**
 * The bot's SQLite database: one writer connection behind a lock plus a small pool of read-only
 * connections (WAL lets them run beside the writer). Opens the same file the Rust program uses.
 */
class Db private constructor(
    private val writer: Connection,
    private val readers: ArrayBlockingQueue<Connection>,
) : AutoCloseable {
    private val writeLock = ReentrantLock()


    @Volatile
    private var closed = false

    /**
     * Runs [block] in one write transaction; commits on return, rolls back if it throws.
     * Not reentrant: calling `tx` from inside a `tx` on the same thread throws.
     */
    fun <T> tx(block: (Connection) -> T): T {
        check(!writeLock.isHeldByCurrentThread) { "nested Db.tx on the same thread" }
        return writeLock.withLock {
            check(!closed) { "database is closed" }
            writer.autoCommit = false
            try {
                val result = block(writer)
                writer.commit()
                result
            } catch (t: Throwable) {
                runCatching { writer.rollback() }
                throw t
            } finally {
                writer.autoCommit = true
            }
        }
    }

    /**
     * Runs [block] on a pooled read-only connection. Do not nest `read` calls more than
     * 3 deep on one thread: the pool has 4 connections and nesting could deadlock.
     */
    fun <T> read(block: (Connection) -> T): T {
        check(!closed) { "database is closed" }
        val conn = readers.take()
        try {
            check(!closed) { "database is closed" }
            return block(conn)
        } finally {
            readers.put(conn)
        }
    }

    /** Waits for the running transaction and for checked-out readers, then closes everything. */
    override fun close() = close(Long.MAX_VALUE)

    /**
     * Like [close], but gives up on whatever it cannot get within [timeoutMs]: a transaction that
     * still holds the write lock leaves the database open (WAL is crash-safe, and this is only
     * called as the process ends); readers that are still checked out are left unclosed.
     */
    fun close(timeoutMs: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(minOf(timeoutMs, Long.MAX_VALUE / 4_000_000))
        fun leftNs() = maxOf(0L, deadline - System.nanoTime())
        if (!writeLock.tryLock(leftNs(), TimeUnit.NANOSECONDS)) return
        try {
            if (closed) return
            closed = true
            val taken = ArrayList<Connection>(READERS)
            repeat(READERS) { readers.poll(leftNs(), TimeUnit.NANOSECONDS)?.let(taken::add) }
            taken.forEach { runCatching { it.close() } }
            runCatching { writer.close() }
            // Put the (closed) connections back so threads blocked in read() wake up and see `closed`.
            taken.forEach(readers::put)
        } finally {
            writeLock.unlock()
        }
    }

    companion object {
        private fun config(readOnly: Boolean) = SQLiteConfig().apply {
            enforceForeignKeys(true)
            setBusyTimeout(5000)
            setSynchronous(SQLiteConfig.SynchronousMode.NORMAL)
            if (readOnly) setReadOnly(true)
        }

        private fun connect(path: Path, readOnly: Boolean): Connection =
            config(readOnly).createConnection("jdbc:sqlite:$path")

        /** Opens (creating if needed) and migrates the database; [program] names the software in migration errors. */
        fun open(path: Path, program: String = "PolarBot"): Db {
            path.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            val writer = connect(path, readOnly = false)
            val opened = mutableListOf<Connection>(writer)
            try {
                writer.createStatement().use { it.execute("PRAGMA journal_mode = WAL") }
                Migrator.run(writer, program = program)
                val readers = ArrayBlockingQueue<Connection>(READERS)
                repeat(READERS) { connect(path, readOnly = true).also(opened::add).let(readers::put) }
                return Db(writer, readers)
            } catch (t: Throwable) {
                opened.forEach { runCatching { it.close() } }
                throw t
            }
        }
    }
}
