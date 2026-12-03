package net.polarsystems.db

import java.security.MessageDigest
import java.sql.Connection

class MigrationException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** One `NNNN_description.sql` file, as sqlx's `migrate!` sees it. */
class Migration(val version: Long, val description: String, val sql: String, val checksum: ByteArray)

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * Applies a program's SQL migrations (staged on its classpath under `migrations/` with an `index.txt`) and keeps
 * sqlx's `_sqlx_migrations` bookkeeping (sqlx-core 0.9 `migrate/migrator.rs`, sqlx-sqlite `migrate.rs`), so the Rust
 * and the Kotlin program can share one database file and replace each other. Used by PolarBot and PolarManager.
 */
object Migrator {
    private const val DIR = "migrations"

    // Verbatim from sqlx-sqlite `ensure_migrations_table`.
    private val CREATE_TABLE = """
        CREATE TABLE IF NOT EXISTS _sqlx_migrations (
            version BIGINT PRIMARY KEY,
            description TEXT NOT NULL,
            installed_on TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            success BOOLEAN NOT NULL,
            checksum BLOB NOT NULL,
            execution_time BIGINT NOT NULL
        );
    """.trimIndent()

    /** Reads the migrations listed in the generated `migrations/index.txt`, sorted by version. */
    fun load(): List<Migration> {
        val loader = Migrator::class.java.classLoader
        val index = loader.getResourceAsStream("$DIR/index.txt")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw MigrationException("migration index $DIR/index.txt is missing from the classpath")
        return index.lines().filter { it.isNotBlank() }.map { name ->
            val bytes = loader.getResourceAsStream("$DIR/$name")?.use { it.readBytes() }
                ?: throw MigrationException("migration $name is listed but missing")
            parse(name, bytes)
        }.sortedBy { it.version }
    }

    // sqlx source.rs: `<version>_<description>.sql`, `_` in the description becomes a space.
    private fun parse(fileName: String, bytes: ByteArray): Migration {
        val stem = fileName.removeSuffix(".sql")
        val sep = stem.indexOf('_')
        val version = stem.substring(0, if (sep < 0) stem.length else sep).toLongOrNull()
            ?: throw MigrationException("migration file $fileName has no numeric version prefix")
        val description = if (sep < 0) "" else stem.substring(sep + 1).replace('_', ' ')
        val checksum = MessageDigest.getInstance("SHA-384").digest(bytes)
        return Migration(version, description, bytes.toString(Charsets.UTF_8), checksum)
    }

    /** [program] names the software in the "migrated by a newer …" error. */
    fun run(conn: Connection, migrations: List<Migration> = load(), program: String = "PolarBot") {
        conn.createStatement().use { it.execute(CREATE_TABLE) }

        data class Applied(val version: Long, val checksum: ByteArray, val success: Boolean)

        val applied = conn.createStatement().use { s ->
            s.executeQuery("SELECT version, checksum, success FROM _sqlx_migrations ORDER BY version").use { rs ->
                buildList { while (rs.next()) add(Applied(rs.getLong(1), rs.getBytes(2), rs.getBoolean(3))) }
            }
        }
        applied.firstOrNull { !it.success }?.let {
            throw MigrationException("migration ${it.version} is partially applied; fix and remove it from the migrations table")
        }
        val known = migrations.map { it.version }.toSet()
        applied.firstOrNull { it.version !in known }?.let {
            throw MigrationException(
                "database was migrated by a newer $program (migration ${it.version} was previously applied but is missing)",
            )
        }
        val byVersion = applied.associateBy { it.version }
        // sqlx order: validate every applied checksum first, then apply the pending ones.
        for (m in migrations) {
            val a = byVersion[m.version] ?: continue
            if (!a.checksum.contentEquals(m.checksum)) {
                throw MigrationException("migration ${m.version} was previously applied but has been modified")
            }
        }
        for (m in migrations) if (m.version !in byVersion) apply(conn, m)
    }

    // sqlx apply: script + bookkeeping row (execution_time -1) in one transaction, then execution_time
    // updated to the elapsed nanoseconds outside of it.
    private fun apply(conn: Connection, m: Migration) {
        val start = System.nanoTime()
        val wasAuto = conn.autoCommit
        conn.autoCommit = false
        try {
            try {
                conn.createStatement().use { it.executeUpdate(m.sql) }
                conn.prepareStatement(
                    "INSERT INTO _sqlx_migrations ( version, description, success, checksum, execution_time ) VALUES ( ?, ?, TRUE, ?, -1 )",
                ).use {
                    it.setLong(1, m.version)
                    it.setString(2, m.description)
                    it.setBytes(3, m.checksum)
                    it.executeUpdate()
                }
                conn.commit()
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw MigrationException("migration ${m.version} (${m.description}) failed: ${e.message}", e)
            }
        } finally {
            conn.autoCommit = wasAuto
        }
        val elapsed = System.nanoTime() - start
        conn.prepareStatement("UPDATE _sqlx_migrations SET execution_time = ? WHERE version = ?").use {
            it.setLong(1, elapsed)
            it.setLong(2, m.version)
            it.executeUpdate()
        }
    }
}
