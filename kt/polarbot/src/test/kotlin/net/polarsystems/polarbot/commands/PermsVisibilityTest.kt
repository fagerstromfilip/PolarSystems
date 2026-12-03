package net.polarsystems.polarbot.commands

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.db.GuildOAuth
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.visibility.testVisibility
import net.polarsystems.polarbot.web.OAuthException
import net.polarsystems.polarbot.web.STATE_TTL_SECS
import net.polarsystems.polarbot.web.verifyState
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The Rust perms tests deferred by phase-2 ruling P2-7. */
class PermsVisibilityTest {
    @TempDir
    lateinit var tmp: Path

    private val tr = Translator()

    @Test
    fun authorizeLinkCarriesVerifiableState() {
        val key = ByteArray(32) { 5 }
        val now = 1_800_000_000L
        val link = authorizeLink(9, "https://bot.example", key, 4_000, 4_001, now)
        val q = URI(link).rawQuery.split('&').filter { it.isNotEmpty() }.associate {
            val (k, v) = it.split('=', limit = 2)
            k to URLDecoder.decode(v, Charsets.UTF_8)
        }
        assertEquals("4000", q["guild_id"])
        assertEquals("9", q["client_id"])
        val state = verifyState(key, q.getValue("state"), now)
        assertEquals(4_000, state.guild)
        assertEquals(4_001, state.user)
        assertEquals(now + STATE_TTL_SECS, state.expiresAt)
        // Expires after 10 minutes.
        assertFailsWith<OAuthException.BadState> { verifyState(key, q.getValue("state"), now + STATE_TTL_SECS) }
    }

    @Test
    fun noteIsAppended() {
        assertEquals("a", withNote("a", null))
        assertEquals("a\n\nb", withNote("a", "b"))
    }

    @Test
    fun visibilityNoteCases() {
        val oauth = OAuthRepo(openTempDb(tmp))
        val g = 1L
        assertNull(visibilityNote(testVisibility(secrets = null), oauth, tr, Locale.EN, g, true))

        val vis = testVisibility()
        val hint = tr.t(Locale.EN, "visibility-hint-authorize")
        val re = tr.t(Locale.EN, "visibility-reauthorize")
        assertEquals(hint, visibilityNote(vis, oauth, tr, Locale.EN, g, true))
        assertNull(visibilityNote(vis, oauth, tr, Locale.EN, g, false))
        oauth.upsertGuildOAuth(GuildOAuth(g, byteArrayOf(1), ByteArray(12), 2, "s", 1))
        assertNull(visibilityNote(vis, oauth, tr, Locale.EN, g, true))
        vis.markRevoked(g)
        assertEquals(re, visibilityNote(vis, oauth, tr, Locale.EN, g, false))
    }

    @Test
    fun listLeavesRoomForTheNote() {
        val mapped = (1L..400L).map { it to net.polarsystems.polarbot.permissions.Level.MOD }
        val note = tr.t(Locale.EN, "visibility-reauthorize")
        val text = withNote(permsListText(tr, Locale.EN, mapped, note), note)
        assert(text.codePointCount(0, text.length) <= MESSAGE_MAX) { "${text.length}" }
    }
}
