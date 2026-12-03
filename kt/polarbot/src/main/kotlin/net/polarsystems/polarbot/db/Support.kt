package net.polarsystems.polarbot.db

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/** A stored row that cannot be read back (Rust `DbError::Corrupt`). */
class CorruptRowException(message: String) : IllegalStateException(message)

/** Rust `i64::saturating_sub`. */
fun Long.saturatingSub(other: Long): Long {
    val r = this - other
    return if (((this xor other) and (this xor r)) < 0) (if (this < 0) Long.MIN_VALUE else Long.MAX_VALUE) else r
}

/** Current time as unix seconds. */
fun nowUnix(): Long = System.currentTimeMillis() / 1000

/** SQLite INTEGER -> snowflake. Zero or negative values are corrupt. */
internal fun idFromDb(v: Long, column: String): Long {
    if (v <= 0) throw CorruptRowException("$column: invalid snowflake $v")
    return v
}

private fun PreparedStatement.bindAll(args: Array<out Any?>) {
    args.forEachIndexed { i, a ->
        when (a) {
            null -> setNull(i + 1, Types.NULL)
            is Int -> setLong(i + 1, a.toLong())
            is Long -> setLong(i + 1, a)
            is String -> setString(i + 1, a)
            is ByteArray -> setBytes(i + 1, a)
            else -> throw IllegalArgumentException("unsupported SQL argument ${a::class}")
        }
    }
}

internal fun Connection.execute(sql: String, vararg args: Any?): Int =
    prepareStatement(sql).use { it.bindAll(args); it.executeUpdate() }

internal fun <T> Connection.queryList(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { st ->
        st.bindAll(args)
        st.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

internal fun <T> Connection.queryOne(sql: String, vararg args: Any?, map: (ResultSet) -> T): T? =
    queryList(sql, *args, map = map).firstOrNull()

internal fun ResultSet.longOrNull(col: Int): Long? = getLong(col).takeUnless { wasNull() }

internal fun Connection.lastInsertRowid(): Long = queryOne("SELECT last_insert_rowid()") { it.getLong(1) }!!
