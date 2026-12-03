package net.polarsystems.polarbot.db

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.concurrent.atomic.AtomicInteger

private val counter = AtomicInteger()

/** A fresh [Db] on a temp copy of the Rust-migrated database. */
fun openTempDb(dir: Path): Db {
    val src = File(System.getProperty("polar.testdata"), "rust-migrated.db").toPath()
    val target = dir.resolve("test-${counter.incrementAndGet()}.db")
    Files.copy(src, target)
    return Db.open(target)
}

fun Db.count(sql: String, vararg args: Any?): Long = read { c ->
    c.prepareStatement(sql).use { st ->
        args.forEachIndexed { i, a -> if (a is Long) st.setLong(i + 1, a) else st.setObject(i + 1, a) }
        st.executeQuery().use { it.next(); it.getLong(1) }
    }
}

fun Db.exec(sql: String, vararg args: Any?): Int = tx { c: Connection ->
    c.prepareStatement(sql).use { st ->
        args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
        st.executeUpdate()
    }
}
