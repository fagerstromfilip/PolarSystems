package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OAuthTest {
    @TempDir
    lateinit var tmp: Path

    private fun row(guild: Long, ct: String, by: Long = 42, updatedAt: Long = 1_000) = GuildOAuth(
        guildId = guild,
        encryptedRefreshToken = ct.toByteArray(),
        nonce = ByteArray(12) { 7 },
        authorizedBy = by,
        scope = "applications.commands.permissions.update",
        updatedAt = updatedAt,
    )

    @Test
    fun upsertGetAndDelete() {
        val repo = OAuthRepo(openTempDb(tmp))
        assertNull(repo.guildOAuth(1))
        assertTrue(repo.authorizedGuilds().isEmpty())

        repo.upsertGuildOAuth(row(1, "one"))
        repo.upsertGuildOAuth(row(2, "two"))
        assertEquals(row(1, "one"), repo.guildOAuth(1))
        // Upsert replaces.
        val newer = row(1, "newer", by = 43, updatedAt = 2_000)
        repo.upsertGuildOAuth(newer)
        assertEquals(newer, repo.guildOAuth(1))
        assertEquals(listOf(1L, 2L), repo.authorizedGuilds())

        assertTrue(repo.deleteGuildOAuth(1))
        assertFalse(repo.deleteGuildOAuth(1))
        assertEquals(listOf(2L), repo.authorizedGuilds())
    }

    @Test
    fun nonceMustBe96Bits() {
        val repo = OAuthRepo(openTempDb(tmp))
        val r = row(1, "x")
        val bad = GuildOAuth(r.guildId, r.encryptedRefreshToken, ByteArray(11), r.authorizedBy, r.scope, r.updatedAt)
        assertFailsWith<java.sql.SQLException> { repo.upsertGuildOAuth(bad) }
    }

    @Test
    fun tokenReplaceAndDeleteAreCompareAndSwap() {
        val repo = OAuthRepo(openTempDb(tmp))
        val g = 1L
        repo.upsertGuildOAuth(row(1, "old"))
        val nonce = ByteArray(12) { 1 }

        // Stale ciphertext: nothing happens.
        assertFalse(repo.replaceGuildOAuthToken(g, "other".toByteArray(), "new".toByteArray(), nonce, 5))
        assertFalse(repo.deleteGuildOAuthIfToken(g, "other".toByteArray()))
        assertContentEquals("old".toByteArray(), repo.guildOAuth(g)!!.encryptedRefreshToken)

        assertTrue(repo.replaceGuildOAuthToken(g, "old".toByteArray(), "new".toByteArray(), nonce, 5))
        val stored = repo.guildOAuth(g)!!
        assertContentEquals("new".toByteArray(), stored.encryptedRefreshToken)
        assertContentEquals(nonce, stored.nonce)
        assertEquals(5, stored.updatedAt)
        assertEquals(42, stored.authorizedBy)

        assertTrue(repo.deleteGuildOAuthIfToken(g, "new".toByteArray()))
        assertNull(repo.guildOAuth(g))
    }

    @Test
    fun deleteGuildRemovesOauthRow() {
        val db = openTempDb(tmp)
        val repo = OAuthRepo(db)
        repo.upsertGuildOAuth(row(1, "a"))
        repo.upsertGuildOAuth(row(2, "b"))
        GuildsRepo(db).deleteGuild(1)
        assertNull(repo.guildOAuth(1))
        assertNotNull(repo.guildOAuth(2))
    }

    @Test
    fun invalidGuildRowsAreSkipped() {
        val db = openTempDb(tmp)
        db.exec(
            "INSERT INTO guild_oauth (guild_id, encrypted_refresh_token, nonce, authorized_by, scope, updated_at) " +
                "VALUES (0, x'00', x'000000000000000000000000', 1, 's', 1)",
        )
        OAuthRepo(db).upsertGuildOAuth(row(3, "c"))
        assertEquals(listOf(3L), OAuthRepo(db).authorizedGuilds())
    }

    @Test
    fun toStringHidesCiphertext() {
        val s = row(1, "secretbytes").toString()
        assertFalse("encrypted" in s.lowercase(), s)
        assertFalse("nonce" in s, s)
    }
}
