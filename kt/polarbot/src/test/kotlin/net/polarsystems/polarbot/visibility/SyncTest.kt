package net.polarsystems.polarbot.visibility

import kotlinx.coroutines.runBlocking
import net.polarsystems.polarbot.db.GuildOAuth
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.web.OAuthException
import net.polarsystems.polarbot.web.decryptRefreshToken
import net.polarsystems.polarbot.web.encryptRefreshToken
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncTest {
    @TempDir
    lateinit var tmp: Path

    private val userRole = 11L
    private val modRole = 12L
    private val adminRole = 13L
    private val ownerRole = 14L
    private val unmappedRole = 15L

    private fun mapped() = listOf(ownerRole to Level.OWNER, userRole to Level.USER, adminRole to Level.ADMIN, modRole to Level.MOD)

    @Test
    fun allowedRolesPerCommandTable() {
        val m = mapped()
        val mods = listOf(modRole, adminRole, ownerRole)
        val admins = listOf(adminRole, ownerRole)
        val table = listOf(
            "about" to null, "privacy" to null,
            "ban" to mods, "unban" to mods, "kick" to mods, "timeout" to mods, "untimeout" to mods,
            "warn" to mods, "warnings" to mods, "modlog" to mods,
            "setup" to admins, "config" to admins, "perms" to admins,
            "scanner" to mods, "lookup" to mods, "Analyze with PolarBot" to mods,
            "unknown-command" to null,
        )
        for ((cmd, want) in table) {
            val got = requiredLevel(cmd)?.let { allowedRoles(it, m) }
            assertEquals(want, got, cmd)
            // Unmapped and User-level roles never see a restricted command.
            got?.let { assertFalse(unmappedRole in it || userRole in it, cmd) }
        }
        assertEquals(listOf(ownerRole), allowedRoles(Level.OWNER, m))
        assertTrue(allowedRoles(Level.MOD, emptyList()).isEmpty())
        // Duplicates collapse.
        assertEquals(listOf(1L), allowedRoles(Level.MOD, listOf(1L to Level.MOD, 1L to Level.ADMIN)))
    }

    @Test
    fun overwritesFailClosed() {
        val guild = 1_000L
        // A (corrupt) mapping for @everyone is never turned into an override.
        val m = listOf(1_000L to Level.OWNER, 7L to Level.MOD)
        assertEquals(listOf(7L), commandOverwrites(guild, "ban", m))
        assertTrue(commandOverwrites(guild, "setup", m.drop(1)).isEmpty())
        // Unknown command: empty list, i.e. the override is removed (admins only).
        assertTrue(commandOverwrites(guild, "nope", m).isEmpty())
        // Discord's cap.
        val many = (1L..150L).map { it to Level.ADMIN }
        assertEquals(MAX_OVERWRITES, commandOverwrites(guild, "ban", many).size)
    }

    @Test
    fun putErrorsClassified() {
        assertEquals(PutFailure.REVOKE, classifyPutError(401, null))
        assertEquals(PutFailure.REVOKE, classifyPutError(401, 0))
        assertEquals(PutFailure.REVOKE, classifyPutError(403, MISSING_ACCESS))
        assertEquals(PutFailure.REVOKE, classifyPutError(403, MISSING_PERMISSIONS))
        assertEquals(PutFailure.GONE, classifyPutError(404, 10063))
        for ((status, code) in listOf(403 to 20012L, 403 to null, 429 to null, 500 to null, null to null)) {
            assertEquals(PutFailure.FAILED, classifyPutError(status, code))
        }
    }

    @Test
    fun deletedRolesDroppedBeforeOverrides() {
        val alive = setOf(modRole, ownerRole)
        val kept = existingMappings(mapped()) { it in alive }
        assertEquals(listOf(ownerRole to Level.OWNER, modRole to Level.MOD), kept)
        assertEquals(listOf(ownerRole), commandOverwrites(1_000, "setup", kept))
        assertTrue(existingMappings(mapped()) { false }.isEmpty())
    }

    // --- the sync itself, against a fake Discord ---

    private val guild = 500L

    private class FakeGateway(
        val roles: Set<Long>,
        val commands: List<Pair<Long, String>>,
        val failFor: Map<Long, DiscordCallException> = emptyMap(),
    ) : SyncGateway {
        val puts = mutableListOf<Triple<String, Long, List<Long>>>()
        override suspend fun guildRoleIds(guild: Long) = roles
        override suspend fun registeredCommands(guild: Long) = commands
        override suspend fun putPermissions(accessToken: String, guild: Long, command: Long, roles: List<Long>) {
            failFor[command]?.let { throw it }
            puts += Triple(accessToken, command, roles)
        }
    }

    private class Setup(val vis: VisibilityService, val oauth: OAuthRepo, val roles: RolesRepo, val gateway: FakeGateway) {
        val syncer = VisibilitySyncer(vis, oauth, roles, gateway, 1, now = { 1_000 })
    }

    private fun setup(http: FakeOAuthHttp, gateway: FakeGateway, stored: String? = "refresh-old"): Setup {
        val db = openTempDb(tmp)
        val oauth = OAuthRepo(db)
        val roles = RolesRepo(db)
        roles.setRoleLevel(guild, modRole, Level.MOD)
        roles.setRoleLevel(guild, adminRole, Level.ADMIN)
        roles.setRoleLevel(guild, 99, Level.OWNER) // deleted role
        if (stored != null) {
            val sealed = encryptRefreshToken(TEST_KEY, guild, stored)
            oauth.upsertGuildOAuth(GuildOAuth(guild, sealed.ciphertext, sealed.nonce, 77, "s", 1))
        }
        return Setup(testVisibility(http = http), oauth, roles, gateway)
    }

    private val commands = listOf(1L to "about", 2L to "ban", 3L to "setup", 4L to "gif")

    @Test
    fun syncRefreshesStoresTheNewTokenAndPutsEveryCommand() = runBlocking {
        val http = FakeOAuthHttp(tokens(refresh = "refresh-new", access = "access-1"))
        val s = setup(http, FakeGateway(setOf(guild, modRole, adminRole), commands))
        assertEquals(SyncOutcome.Synced(2), s.syncer.sync(guild))
        assertEquals(listOf("refresh:refresh-old"), http.calls)
        val row = s.oauth.guildOAuth(guild)!!
        assertEquals("refresh-new", decryptRefreshToken(TEST_KEY, guild, row.encryptedRefreshToken, row.nonce))
        assertEquals(1_000, row.updatedAt)
        // Always-visible commands are skipped; the deleted role never shows up.
        assertEquals(
            listOf(Triple("access-1", 2L, listOf(modRole, adminRole)), Triple("access-1", 3L, listOf(adminRole))),
            s.gateway.puts,
        )
    }

    @Test
    fun notAuthorizedWithoutARowOrSecrets() = runBlocking {
        val s = setup(FakeOAuthHttp(), FakeGateway(emptySet(), commands), stored = null)
        assertEquals(SyncOutcome.NotAuthorized, s.syncer.sync(guild))
        val off = VisibilitySyncer(testVisibility(secrets = null), s.oauth, s.roles, s.gateway, 1)
        assertEquals(SyncOutcome.NotAuthorized, off.sync(guild))
    }

    @Test
    fun invalidGrantRevokes() = runBlocking {
        val s = setup(FakeOAuthHttp(OAuthException.InvalidGrant()), FakeGateway(emptySet(), commands))
        assertEquals(SyncOutcome.Revoked, s.syncer.sync(guild))
        assertNull(s.oauth.guildOAuth(guild))
        assertTrue(s.vis.isRevoked(guild))
        assertTrue(s.gateway.puts.isEmpty())
    }

    @Test
    fun undecryptableTokenRevokesWithoutNetwork() = runBlocking {
        val http = FakeOAuthHttp()
        val s = setup(http, FakeGateway(emptySet(), commands), stored = null)
        val sealed = encryptRefreshToken(ByteArray(32) { 9 }, guild, "other-key")
        s.oauth.upsertGuildOAuth(GuildOAuth(guild, sealed.ciphertext, sealed.nonce, 77, "s", 1))
        assertEquals(SyncOutcome.Revoked, s.syncer.sync(guild))
        assertTrue(http.calls.isEmpty())
        assertNull(s.oauth.guildOAuth(guild))
    }

    @Test
    fun lostScopeRevokes() = runBlocking {
        val s = setup(FakeOAuthHttp(tokens(scope = "identify")), FakeGateway(emptySet(), commands))
        assertEquals(SyncOutcome.Revoked, s.syncer.sync(guild))
        assertNull(s.oauth.guildOAuth(guild))
    }

    @Test
    fun otherOAuthErrorsPropagateAndKeepTheRow() = runBlocking {
        val s = setup(FakeOAuthHttp(OAuthException.Http("HTTP 500")), FakeGateway(emptySet(), commands))
        assertFailsWith<OAuthException.Http> { s.syncer.sync(guild) }
        assertFalse(s.vis.isRevoked(guild))
        assertTrue(s.oauth.guildOAuth(guild) != null)
        assertFalse(s.syncer.runLogged(guild).also { assertTrue(s.oauth.guildOAuth(guild) != null) })
    }

    @Test
    fun rejectedAccessTokenRevokesTheNewRow() = runBlocking {
        val gw = FakeGateway(setOf(modRole, adminRole), commands, mapOf(2L to DiscordCallException(403, MISSING_ACCESS)))
        val s = setup(FakeOAuthHttp(tokens()), gw)
        assertEquals(SyncOutcome.Revoked, s.syncer.sync(guild))
        assertNull(s.oauth.guildOAuth(guild))
        assertTrue(s.vis.isRevoked(guild))
    }

    @Test
    fun oneFailingCommandDoesNotStopTheOthers() = runBlocking {
        val gw = FakeGateway(
            setOf(modRole, adminRole),
            commands + (5L to "kick"),
            mapOf(2L to DiscordCallException(500, null), 3L to DiscordCallException(404, 10063)),
        )
        val s = setup(FakeOAuthHttp(tokens()), gw)
        val e = assertFailsWith<SyncException.Partial> { s.syncer.sync(guild) }
        assertEquals("1 of 2 commands not synced (first error: discord error: HTTP 500)", e.message)
        assertEquals(listOf(5L), gw.puts.map { it.second })
        assertTrue(s.oauth.guildOAuth(guild) != null)
    }

    @Test
    fun aNewerAuthorizationIsNeverDeleted() = runBlocking {
        // The row changes between the read and the revoke: compare-and-swap leaves the newer one.
        val s = setup(FakeOAuthHttp(OAuthException.InvalidGrant()), FakeGateway(emptySet(), commands))
        val before = s.oauth.guildOAuth(guild)!!
        val newer = encryptRefreshToken(TEST_KEY, guild, "newer")
        s.oauth.replaceGuildOAuthToken(guild, before.encryptedRefreshToken, newer.ciphertext, newer.nonce, 2)
        // Revoke with the stale ciphertext the sync read: nothing is deleted.
        assertFalse(s.oauth.deleteGuildOAuthIfToken(guild, before.encryptedRefreshToken))
        assertContentEquals(newer.ciphertext, s.oauth.guildOAuth(guild)!!.encryptedRefreshToken)
    }

    @Test
    fun startupSyncsQueueEveryAuthorizedGuild() = runBlocking {
        val db = openTempDb(tmp)
        val oauth = OAuthRepo(db)
        for (g in listOf(3L, 4L)) {
            val sealed = encryptRefreshToken(TEST_KEY, g, "t")
            oauth.upsertGuildOAuth(GuildOAuth(g, sealed.ciphertext, sealed.nonce, 1, "s", 1))
        }
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        val vis = testVisibility { seen += it; true }
        requestStartupSyncs(vis, oauth)
        kotlinx.coroutines.withTimeout(2_000) { while (seen.size < 2) kotlinx.coroutines.delay(5) }
        assertEquals(setOf(3L, 4L), seen)
        val none = java.util.concurrent.atomic.AtomicInteger()
        requestStartupSyncs(testVisibility(secrets = null) { none.incrementAndGet(); true }, oauth)
        kotlinx.coroutines.delay(50)
        assertEquals(0, none.get())
    }
}
