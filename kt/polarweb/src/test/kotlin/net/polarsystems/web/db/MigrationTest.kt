package net.polarsystems.web.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MigrationTest {
    @TempDir lateinit var dir: Path
    private var open: Store? = null

    private fun store(): Store = Store.open(dir.resolve("polarweb.db")).also { open = it }

    @AfterTest fun close() { open?.close() }

    private val tables = listOf(
        "accounts", "passkeys", "totp", "totp_pending", "recovery_codes", "signins", "sessions", "handoff_codes",
        "email_codes", "devices", "account_limits", "discord_links", "role_grants", "audit", "oauth_states", "audit_checkpoint", "handoff_nonce", "email_code_display", "audit_head",
    )

    private fun Connection.scalar(sql: String): Long =
        createStatement().use { s -> s.executeQuery(sql).use { it.next(); it.getLong(1) } }

    private fun Connection.exec(sql: String) = createStatement().use { it.executeUpdate(sql) }

    private fun Connection.text(sql: String): List<String> =
        createStatement().use { s -> s.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } } }

    @Test fun `migrating an empty file creates every table, and the schema is sound`() {
        val s = store()
        s.read { c ->
            val present = c.text("SELECT name FROM sqlite_master WHERE type = 'table'").toSet()
            for (t in tables) assertTrue(t in present, "missing table $t")
            assertEquals(emptyList(), c.text("PRAGMA foreign_key_check"))
            assertEquals(listOf("ok"), c.text("PRAGMA integrity_check"))
            // STRICT, so a text value in an integer column is refused instead of stored.
            for (t in tables) assertEquals(1L, c.scalar("SELECT strict FROM pragma_table_list('$t')"), "$t is not STRICT")
        }
        assertEquals(1L, s.tx { c -> c.scalar("PRAGMA foreign_keys") })
    }

    @Test fun `a second run is a no-op`() {
        store().close()
        val s = store()
        s.read { c ->
            assertEquals(6L, c.scalar("SELECT count(*) FROM _sqlx_migrations"))
            assertEquals(6L, c.scalar("SELECT max(version) FROM _sqlx_migrations"))
        }
        val accounts = Accounts(s)
        accounts.insert(ByteArray(16) { 1 }, "a@example.org", "A@Example.org", "A", 1L)
        assertEquals("A", accounts.findByEmail("a@example.org")?.displayName)
        assertNull(accounts.findByEmail("b@example.org"))
    }

    @Test fun `deleting an account cascades to everything but the audit log`() {
        val s = store()
        val id = ByteArray(16) { 7 }
        val signin = ByteArray(16) { 8 }
        s.tx { c ->
            fun bytes(sql: String, vararg b: ByteArray) = c.prepareStatement(sql).use { p ->
                b.forEachIndexed { i, v -> p.setBytes(i + 1, v) }
                p.executeUpdate()
            }
            bytes("INSERT INTO accounts (id, email_norm, email_display, display_name, created_at) VALUES (?, 'x@example.org', 'X@Example.org', 'X', 1)", id)
            bytes("INSERT INTO passkeys VALUES (?, ?, ?, ?, 0, ?, 'key', 1, 1)", ByteArray(16) { 2 }, id, byteArrayOf(1), byteArrayOf(2), ByteArray(16))
            bytes("INSERT INTO totp VALUES (?, x'00', 0, 1)", id)
            bytes("INSERT INTO totp_pending VALUES (?, x'00', 1)", id)
            bytes("INSERT INTO recovery_codes VALUES (?, randomblob(32), NULL)", id)
            bytes("INSERT INTO signins (id, account_id, created_at, last_seen_at, device_label, ip_display) VALUES (?, ?, 1, 1, 'Firefox on Linux', '203.0.113.0')", signin, id)
            bytes("INSERT INTO sessions VALUES (randomblob(32), ?, 'account', 1, 1)", signin)
            bytes("INSERT INTO handoff_codes VALUES (x'0101010101010101010101010101010101010101010101010101010101010101', ?, 2, NULL)", signin)
            bytes("INSERT INTO handoff_nonce VALUES (x'0101010101010101010101010101010101010101010101010101010101010101', randomblob(32))")
            bytes("INSERT INTO oauth_states VALUES (randomblob(32), ?, x'00', 2)", signin)
            bytes("INSERT INTO email_codes VALUES (x'0202020202020202020202020202020202020202020202020202020202020202', ?, 'email-change', 'y@example.org', 2, NULL, 1)", id)
            bytes("INSERT INTO email_code_display VALUES (x'0202020202020202020202020202020202020202020202020202020202020202', 'Y@example.org')")
            bytes("INSERT INTO devices (id, account_id, created_at, last_used_at) VALUES (randomblob(16), ?, 1, 1)", id)
            bytes("INSERT INTO account_limits (account_id) VALUES (?)", id)
            bytes("INSERT INTO discord_links VALUES (?, 42, 1)", id)
            bytes("INSERT INTO role_grants VALUES (?, 'game_admin', NULL, 1)", id)
            bytes("INSERT INTO role_grants VALUES (?, 'game_admin', 'minecraft', 1)", id)
            bytes("INSERT INTO audit (at, account_ref, action, target, result, ip_display, device_label, prev_hash, hash) VALUES (1, ?, 'account.create', '', 'ok', '', '', zeroblob(32), randomblob(32))", id)
        }
        val dependent = tables - "accounts" - "audit" - "audit_checkpoint" - "audit_head"
        s.read { c ->
            for (t in dependent) assertTrue(c.scalar("SELECT count(*) FROM $t") > 0, "$t was not filled")
        }
        s.tx { c -> c.exec("DELETE FROM accounts") }
        s.read { c ->
            for (t in dependent) assertEquals(0L, c.scalar("SELECT count(*) FROM $t"), "$t kept rows")
            assertEquals(1L, c.scalar("SELECT count(*) FROM audit"))
            assertNotNull(c.text("SELECT hex(account_ref) FROM audit").single())
            assertEquals(emptyList(), c.text("PRAGMA foreign_key_check"))
            assertEquals(listOf("ok"), c.text("PRAGMA integrity_check"))
        }
    }

    @Test fun `constraints refuse bad rows`() {
        val s = store()
        s.tx { c ->
            val id = "zeroblob(16)"
            assertFailsWith<SQLException> { c.exec("INSERT INTO accounts (id, email_norm, email_display, display_name, created_at) VALUES (x'01', 'a', 'a', 'a', 1)") } // id is not 16 bytes
            c.exec("INSERT INTO accounts (id, email_norm, email_display, display_name, created_at) VALUES ($id, 'a', 'a', 'a', 1)")
            assertFailsWith<SQLException> { c.exec("INSERT INTO signins (id, account_id, created_at, last_seen_at, device_label, ip_display) VALUES (randomblob(16), randomblob(16), 1, 1, '', '')") } // no such account
            assertFailsWith<SQLException> { c.exec("INSERT INTO sessions VALUES (x'0a', randomblob(16), 'account', 1, 1)") } // hash is not 32 bytes
            assertFailsWith<SQLException> { c.exec("INSERT INTO audit (at, account_ref, action, target, result, ip_display, device_label, prev_hash, hash) VALUES (1, x'01', 'a', '', 'ok', '', '', zeroblob(32), zeroblob(32))") }
            assertFailsWith<SQLException> { c.exec("INSERT INTO role_grants VALUES ($id, 'owner', NULL, 1)") }
            c.exec("INSERT INTO role_grants VALUES ($id, 'game_admin', NULL, 1)")
            assertFailsWith<SQLException> { c.exec("INSERT INTO role_grants VALUES ($id, 'game_admin', NULL, 2)") } // duplicate NULL game
        }
    }
}
