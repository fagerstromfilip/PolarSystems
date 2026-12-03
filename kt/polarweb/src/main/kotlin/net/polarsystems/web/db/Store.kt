package net.polarsystems.web.db

import net.polarsystems.db.Db
import java.nio.file.Path
import java.sql.Connection

/**
 * PolarWeb's SQLite database (`<dataDir>/polarweb.db`), opened and migrated through polar-db.
 * Repos in this package take a Store and use [tx] and [read]. Calls block (JDBC).
 */
class Store(private val db: Db) : AutoCloseable {
    fun <T> tx(block: (Connection) -> T): T = db.tx(block)

    fun <T> read(block: (Connection) -> T): T = db.read(block)

    override fun close() = db.close()

    companion object {
        fun open(path: Path): Store = Store(Db.open(path, "polarweb"))
    }
}
