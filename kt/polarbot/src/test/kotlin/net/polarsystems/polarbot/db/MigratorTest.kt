package net.polarsystems.polarbot.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MigratorTest {
    @TempDir
    lateinit var tmp: Path

    private val testdata = File(System.getProperty("polar.testdata"))
    private val rustDb = File(testdata, "rust-migrated.db")

    private fun copyRustDb(name: String = "copy.db"): Path {
        val target = tmp.resolve(name)
        Files.copy(rustDb.toPath(), target)
        return target
    }

    private fun <T> raw(path: Path, block: (Connection) -> T): T =
        DriverManager.getConnection("jdbc:sqlite:$path").use(block)

    private fun schema(path: Path): List<List<String>> = raw(path) { c ->
        c.createStatement().use { s ->
            s.executeQuery("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY name").use { rs ->
                buildList {
                    while (rs.next()) {
                        add((1..4).map { (rs.getString(it) ?: "").trim().replace(Regex("\\s+"), " ") })
                    }
                }
            }
        }
    }

    /** Migrations 0001-0008 came from Rust (the golden files); 0009+ are Kotlin-only (0009 is 0.5.0, 0010 is 0.6.0, 0011 to 0016 are 0.8.0). */
    private val RUST_MIGRATIONS = 8L

    private data class Row(val version: Long, val description: String, val success: Long, val checksum: String)

    private fun migrationRows(path: Path): List<Row> = raw(path) { c ->
        c.createStatement().use { s ->
            s.executeQuery("SELECT version, description, success, hex(checksum) FROM _sqlx_migrations ORDER BY version")
                .use { rs ->
                    buildList { while (rs.next()) add(Row(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4))) }
                }
        }
    }

    @Test
    fun checksumsMatchSqlx() {
        val golden = Json.parseToJsonElement(File(testdata, "migrations.json").readText()).jsonArray
        val ours = Migrator.load()
        // The golden is frozen at the Rust migrations 0001-0008; later ones (0.5.0+) exist only in Kotlin.
        assertTrue(ours.size >= golden.size)
        assertEquals(golden.size, ours.count { it.version <= RUST_MIGRATIONS })
        golden.zip(ours).forEach { (g, m) ->
            val o = g.jsonObject
            assertEquals(o.getValue("version").jsonPrimitive.content.toLong(), m.version)
            assertEquals(o.getValue("description").jsonPrimitive.content, m.description)
            assertEquals(o.getValue("checksum_hex").jsonPrimitive.content, m.checksum.toHex())
        }
    }

    @Test
    fun freshDatabaseHasRustSchemaPlusLaterMigrations() {
        val fresh = tmp.resolve("sub/dir/fresh.db")
        Db.open(fresh).close()
        // The Rust-migrated database (0001-0008) opened by Kotlin ends up with the same schema as a fresh one.
        val upgraded = copyRustDb("upgraded.db")
        Db.open(upgraded).close()
        assertEquals(schema(upgraded), schema(fresh))
        // ...and 0009 added tables and columns on top of the Rust schema.
        val rustTables = schema(rustDb.toPath()).map { it[2] }.toSet()
        val tables = schema(fresh).map { it[2] }.toSet()
        assertTrue(tables.containsAll(rustTables))
        for (t in listOf(
            "raid_state", "raid_events", "channel_locks", "channel_lock_overwrites", "mod_notes", "custom_phrases",
            "welcome_settings", "role_menus", "role_menu_roles", "tickets", "game_channels", "manager_links", "game_log_settings", "game_icons",
        )) {
            assertTrue(t in tables && t !in rustTables, t)
        }
        val columns = raw(fresh) { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT m.name || '.' || p.name FROM sqlite_master m, pragma_table_info(m.name) p WHERE m.type = 'table'").use { rs ->
                    buildSet { while (rs.next()) add(rs.getString(1)) }
                }
            }
        }
        val expected = listOf(
            "guild_settings.weekly_report", "guild_settings.weekly_report_last_sent", "guild_settings.log_everything",
            "guild_settings.raid_joins", "guild_settings.raid_window_secs", "guild_settings.raid_auto_lock",
            "raid_state.guild_id", "raid_state.started_at", "raid_events.detected_at", "raid_events.joins",
            "channel_locks.server_wide", "channel_locks.locked_at",
            "channel_lock_overwrites.target_id", "channel_lock_overwrites.target_type", "channel_lock_overwrites.had_overwrite",
            "channel_lock_overwrites.prev_allow", "channel_lock_overwrites.prev_deny",
            "mod_notes.user_id", "mod_notes.author_id", "mod_notes.text", "mod_notes.created_at",
            "custom_phrases.text", "custom_phrases.normalized", "custom_phrases.weight",
            "welcome_settings.channel_id", "welcome_settings.message", "welcome_settings.autorole_id", "welcome_settings.enabled",
            "role_menus.message_id", "role_menus.channel_id", "role_menus.title", "role_menus.description",
            "role_menu_roles.role_id", "role_menu_roles.label", "role_menu_roles.emoji", "role_menu_roles.position",
            "tickets.panel_channel_id", "tickets.thread_id", "tickets.opener_id", "tickets.status", "tickets.opened_at",
            "tickets.closed_at", "tickets.close_reason",
        )
        for (col in expected) assertTrue(col in columns, col)
    }

    @Test
    fun freshDatabaseRecordsSameMigrationRowsAsRust() {
        val fresh = tmp.resolve("fresh.db")
        Db.open(fresh).close()
        val rows = migrationRows(fresh)
        assertEquals(16, rows.size)
        assertEquals(migrationRows(rustDb.toPath()), rows.take(8))
        assertEquals(listOf(9L, 10L, 11L, 12L, 13L, 14L, 15L, 16L), rows.drop(8).map { it.version })
        assertTrue(rows.drop(8).all { it.success == 1L })
        raw(fresh) { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT execution_time, installed_on FROM _sqlx_migrations").use { rs ->
                    while (rs.next()) {
                        assertTrue(rs.getLong(1) >= 0)
                        assertTrue(rs.getString(2).matches(Regex("\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d")))
                    }
                }
            }
        }
    }

    @Test
    fun opensRustDatabaseUnchanged() {
        val path = copyRustDb()
        val before = raw(path) { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT version, description, installed_on, success, hex(checksum), execution_time FROM _sqlx_migrations ORDER BY version")
                    .use { rs -> buildList { while (rs.next()) add((1..6).map { rs.getString(it) }) } }
            }
        }
        val schemaBefore = schema(path)
        Db.open(path).use { db ->
            assertEquals(16L, db.read { c -> c.createStatement().use { it.executeQuery("SELECT COUNT(*) FROM _sqlx_migrations").use { rs -> rs.next(); rs.getLong(1) } } })
        }
        val after = raw(path) { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT version, description, installed_on, success, hex(checksum), execution_time FROM _sqlx_migrations ORDER BY version")
                    .use { rs -> buildList { while (rs.next()) add((1..6).map { rs.getString(it) }) } }
            }
        }
        // Migrations 0001-0008 are untouched; only 0009 to 0016 are new.
        assertEquals(before, after.take(8))
        assertEquals(16, after.size)
        assertTrue(schemaBefore != schema(path))
    }

    @Test
    fun refusesNewerDatabase() {
        val path = copyRustDb()
        raw(path) { c ->
            c.createStatement().use {
                it.executeUpdate("INSERT INTO _sqlx_migrations (version, description, success, checksum, execution_time) VALUES (17, 'future', 1, x'00', 1)")
            }
        }
        val e = assertFailsWith<MigrationException> { Db.open(path) }
        assertTrue("newer PolarBot" in e.message!!, e.message)
    }

    @Test
    fun migration0009KeepsExistingGuildRowsAndSetsDefaults() {
        val path = copyRustDb()
        raw(path) { c ->
            c.createStatement().use {
                it.executeUpdate("INSERT INTO guild_settings (guild_id, log_channel_id, log_level, created_at) VALUES (5, 6, 4, 100)")
            }
        }
        Db.open(path).use { db ->
            val s = GuildsRepo(db).settings(5)
            assertEquals(6L, s.logChannelId)
            assertEquals(4, s.logLevel)
            assertTrue(s.weeklyReport)
            assertEquals(false, s.logEverything)
            assertEquals(RaidSettings(), RaidRepo(db).settings(5))
            assertEquals(null, GuildsRepo(db).weeklyReportLastSent(5))
        }
    }

    /** A database as 0.5.0 left it (migrations 0001-0009) with rows in the tables 0.6.0 does not touch. */
    private fun db0009(): Path {
        val path = copyRustDb("v050.db")
        raw(path) { c ->
            Migrator.run(c, Migrator.load().filter { it.version <= 9 })
            c.createStatement().use {
                it.executeUpdate("INSERT INTO guild_settings (guild_id, log_channel_id, log_level, created_at) VALUES (5, 6, 4, 100)")
                it.executeUpdate("INSERT INTO mod_notes (guild_id, user_id, author_id, text, created_at) VALUES (5, 7, 8, 'kept', 100)")
                it.executeUpdate("INSERT INTO custom_phrases (guild_id, text, normalized, weight, created_at) VALUES (5, 'free nitro', 'free nitro', 3, 100)")
            }
        }
        return path
    }

    @Test
    fun migration0010AppliesOnA0009DatabaseAndKeepsItsData() {
        val path = db0009()
        assertEquals(9L, raw(path) { c -> c.createStatement().use { it.executeQuery("SELECT MAX(version) FROM _sqlx_migrations").use { rs -> rs.next(); rs.getLong(1) } } })
        Db.open(path).use { db ->
            assertEquals(16L, db.count("SELECT MAX(version) FROM _sqlx_migrations"))
            assertEquals(16L, db.count("SELECT COUNT(*) FROM _sqlx_migrations"))
            // The 0.5.0 data is untouched.
            assertEquals(6L, GuildsRepo(db).settings(5).logChannelId)
            assertEquals("kept", NotesRepo(db).list(5, 7).single().text)
            assertEquals(1L, db.count("SELECT COUNT(*) FROM custom_phrases"))
            // The 0.6.0 tables start empty and work.
            for (t in listOf("welcome_settings", "role_menus", "role_menu_roles", "tickets")) assertEquals(0L, db.count("SELECT COUNT(*) FROM $t"), t)
            assertEquals(WelcomeSettings(), WelcomeRepo(db).settings(5))
            WelcomeRepo(db).set(5, 6, "hi {user}")
            assertEquals("hi {user}", WelcomeRepo(db).settings(5).message)
            val opened = TicketsRepo(db).open(5, 6, 1000, 7)
            assertTrue(opened is TicketOpen.Opened)
            // The constraints are in place: one open ticket per member, a bounded reason, a known status.
            assertFailsWith<Exception> { db.exec("INSERT INTO tickets (guild_id, panel_channel_id, thread_id, opener_id, opened_at) VALUES (5, 6, 1001, 7, 1)") }
            assertFailsWith<Exception> { db.exec("UPDATE tickets SET close_reason = ? WHERE thread_id = 1000", "x".repeat(201)) }
            assertFailsWith<Exception> { db.exec("UPDATE tickets SET status = 'weird' WHERE thread_id = 1000") }
        }
        // Reopening applies nothing again.
        Db.open(path).use { db -> assertEquals(16L, db.count("SELECT COUNT(*) FROM _sqlx_migrations")) }
    }

    @Test
    fun refusesChangedChecksum() {
        val path = copyRustDb()
        raw(path) { c ->
            c.createStatement().use { it.executeUpdate("UPDATE _sqlx_migrations SET checksum = x'00' WHERE version = 3") }
        }
        val e = assertFailsWith<MigrationException> { Db.open(path) }
        assertTrue("3" in e.message!! && "modified" in e.message!!, e.message)
    }

    @Test
    fun refusesDirtyDatabase() {
        val path = copyRustDb()
        raw(path) { c ->
            c.createStatement().use { it.executeUpdate("UPDATE _sqlx_migrations SET success = 0 WHERE version = 8") }
        }
        assertFailsWith<MigrationException> { Db.open(path) }
    }

    @Test
    fun txRollsBackOnException() {
        Db.open(tmp.resolve("tx.db")).use { db ->
            assertFailsWith<IllegalStateException> {
                db.tx { c ->
                    c.createStatement().use { it.executeUpdate("INSERT INTO bot_meta (key, value) VALUES ('k', 'v')") }
                    error("boom")
                }
            }
            val n = db.read { c -> c.createStatement().use { it.executeQuery("SELECT COUNT(*) FROM bot_meta WHERE key='k'").use { rs -> rs.next(); rs.getLong(1) } } }
            assertEquals(0L, n)
            db.tx { c -> c.createStatement().use { it.executeUpdate("INSERT INTO bot_meta (key, value) VALUES ('k', 'v')") } }
            val m = db.read { c -> c.createStatement().use { it.executeQuery("SELECT COUNT(*) FROM bot_meta WHERE key='k'").use { rs -> rs.next(); rs.getLong(1) } } }
            assertEquals(1L, m)
        }
    }

    @Test
    fun concurrentTxAndReadsLoseNothing() {
        Db.open(tmp.resolve("conc.db")).use { db ->
            db.tx { c -> c.createStatement().use { it.executeUpdate("INSERT INTO bot_meta (key, value) VALUES ('n', '0')") } }
            val threads = 8
            val perThread = 50
            val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
            val pool = java.util.concurrent.Executors.newFixedThreadPool(threads * 2)
            val jobs = (0 until threads).flatMap {
                listOf(
                    pool.submit {
                        runCatching {
                            repeat(perThread) {
                                db.tx { c -> c.createStatement().use { s -> s.executeUpdate("UPDATE bot_meta SET value = CAST(value AS INTEGER) + 1 WHERE key = 'n'") } }
                            }
                        }.onFailure(errors::add)
                    },
                    pool.submit {
                        runCatching {
                            repeat(perThread) {
                                db.read { c -> c.createStatement().use { s -> s.executeQuery("SELECT value FROM bot_meta WHERE key='n'").use { rs -> rs.next() } } }
                            }
                        }.onFailure(errors::add)
                    },
                )
            }
            jobs.forEach { it.get() }
            pool.shutdown()
            assertTrue(errors.isEmpty(), errors.toString())
            val n = db.read { c -> c.createStatement().use { it.executeQuery("SELECT value FROM bot_meta WHERE key='n'").use { rs -> rs.next(); rs.getLong(1) } } }
            assertEquals((threads * perThread).toLong(), n)
        }
    }

    @Test
    fun useAfterCloseAndNestedTxThrow() {
        val db = Db.open(tmp.resolve("closed.db"))
        assertFailsWith<IllegalStateException> { db.tx { db.tx { } } }
        db.close()
        assertFailsWith<IllegalStateException> { db.tx { } }
        assertFailsWith<IllegalStateException> { db.read { } }
        db.close() // idempotent
    }

    @Test
    fun closeWithTimeoutReturnsWhileATransactionHoldsTheWriteLock() {
        val db = Db.open(tmp.resolve("busy.db"))
        val inTx = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread { db.tx { inTx.countDown(); release.await() } }.apply { start() }
        inTx.await()
        val t0 = System.nanoTime()
        db.close(200)
        val took = (System.nanoTime() - t0) / 1_000_000
        assertTrue(took < 2_000, "close(200) took $took ms")
        release.countDown(); holder.join()
        db.close(1_000)
        assertFailsWith<IllegalStateException> { db.tx { } }
    }
}
