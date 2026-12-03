package net.polarsystems.manager

import net.polarsystems.manager.db.Account
import net.polarsystems.manager.db.LINK_CODE_TTL_SECS
import net.polarsystems.manager.db.LinkError
import net.polarsystems.manager.db.NewModeration
import net.polarsystems.manager.db.PurgeStats
import net.polarsystems.manager.db.Store
import net.polarsystems.proto.DiscordId
import net.polarsystems.proto.GameId
import net.polarsystems.proto.Identity
import net.polarsystems.proto.MinecraftUuid
import net.polarsystems.proto.ModAction
import net.polarsystems.proto.Origin
import net.polarsystems.proto.SteamId
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

const val NOW = 1_800_000_000L
private const val DAY = 24L * 3600

fun mc(n: Int) = Account.Minecraft(MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aa%02x".format(n)))
fun steam(n: Int) = Account.Steam(SteamId("76561198000000%03d".format(n)))
fun discord(n: Int) = DiscordId("8035111022467%04d".format(n))
fun mc1() = GameId("mc1")

/** Ports of the tests in `db.rs`. */
class StoreTest {
    @TempDir
    lateinit var tmp: Path

    private fun store() = Store.open(tmp.resolve("m-${System.nanoTime()}.db"))

    private fun Store.moderate(target: Identity, action: ModAction, dur: ULong?, at: Long) =
        recordModeration(NewModeration(target, action, "r", dur, "Mod", null, Origin.DISCORD, "polarbot", null), at)

    private fun Store.link(code: net.polarsystems.proto.LinkCodeStr, d: DiscordId, name: String, at: Long): Any =
        confirmLink(code, d, name, at).fold({ it }, { (it as Store.LinkFailure).error })

    @Test
    fun linkCodeFlowSingleUseAndExpiry() {
        val db = store()
        val code = db.createLinkCode(mc(1), "Notch", mc1(), "mc1-pc", NOW)
        assertEquals(10, code.value.length)
        val linked = db.confirmLink(code, discord(1), "polar", NOW + 10).getOrThrow()
        assertEquals(discord(1), linked.identity.discord)
        assertEquals(mc(1), Account.Minecraft(linked.identity.minecraft!!))
        assertEquals("mc1-pc", linked.client)
        assertEquals("mc1", linked.game)
        // Single use.
        assertEquals(LinkError.UNKNOWN, db.link(code, discord(1), "polar", NOW + 11))
        // Expired after 5 minutes (and consumed by the attempt).
        val c2 = db.createLinkCode(steam(1), "Sam", mc1(), "sw", NOW)
        assertEquals(LinkError.EXPIRED, db.link(c2, discord(2), "x", NOW + LINK_CODE_TTL_SECS))
        assertEquals(LinkError.UNKNOWN, db.link(c2, discord(2), "x", NOW))
        // A new code replaces the previous one of the same account.
        val first = db.createLinkCode(steam(2), "S", mc1(), "sw", NOW)
        val second = db.createLinkCode(steam(2), "S", mc1(), "sw", NOW)
        if (first != second) assertEquals(LinkError.UNKNOWN, db.link(first, discord(3), "x", NOW))
        assertTrue(db.confirmLink(second, discord(3), "x", NOW).isSuccess)
        // Discord accounts never get codes.
        assertFailsWith<net.polarsystems.manager.db.DbException> { db.createLinkCode(Account.Discord(discord(9)), "x", mc1(), "c", NOW) }
    }

    @Test
    fun linkingMergesHistoryAndRefusesSecondAccountPerPlatform() {
        val db = store()
        db.moderate(mc(1).intoIdentity(), ModAction.WARN, null, NOW)
        db.confirmLink(db.createLinkCode(mc(1), "Notch", mc1(), "pc", NOW), discord(1), "polar", NOW).getOrThrow()
        assertEquals(1, db.history(Account.Discord(discord(1))).size)
        val code = db.createLinkCode(mc(2), "Alt", mc1(), "pc", NOW)
        assertEquals(LinkError.ALREADY_LINKED, db.link(code, discord(1), "polar", NOW))
        assertTrue(db.unlink(mc(1)))
        assertFalse(db.unlink(mc(1)))
        assertEquals(Identity(discord = discord(1)), db.expand(Account.Discord(discord(1))))
        assertEquals(1, db.history(mc(1)).size)
    }

    @Test
    fun moderationIsStoredOnceAgainstThePerson() {
        val db = store()
        db.confirmLink(db.createLinkCode(steam(1), "Sam", mc1(), "sw", NOW), discord(1), "polar", NOW).getOrThrow()
        val (case, identity) = db.recordModeration(
            NewModeration(Identity(discord = discord(1)), ModAction.TEMPBAN, "spam", 3600uL, "Mod", Account.Discord(discord(2)), Origin.DISCORD, "polarbot", null),
            NOW,
        )
        assertTrue(case > 0)
        assertEquals(SteamId("76561198000000001"), identity.steam)
        assertEquals(1, db.history(steam(1)).size)
        assertEquals(1, db.activeSanctions(steam(1), NOW + 10).size)
        assertTrue(db.activeSanctions(steam(1), NOW + 3600).isEmpty())
    }

    @Test
    fun purgeAfter180DaysKeepsActiveBans() {
        val db = store()
        val old = NOW - 181 * DAY
        db.moderate(mc(1).intoIdentity(), ModAction.WARN, null, old)
        db.moderate(mc(2).intoIdentity(), ModAction.BAN, null, old)
        db.moderate(mc(3).intoIdentity(), ModAction.TEMPBAN, 60uL, old)
        db.moderate(mc(4).intoIdentity(), ModAction.WARN, null, NOW - 179 * DAY)
        db.audit("polarbot", Origin.DISCORD, "console", null, "list", old)
        db.audit("polarbot", Origin.DISCORD, "console", null, "list", NOW)
        db.createLinkCode(mc(5), "x", mc1(), "pc", NOW - 600)
        db.unlink(mc(1))
        val stats = db.purge(NOW)
        assertEquals(2, stats.moderation, "old warn and expired tempban")
        assertEquals(1, stats.linkCodes)
        assertEquals(1, stats.audit)
        assertTrue(db.history(mc(1)).isEmpty())
        assertEquals(1, db.history(mc(2)).size, "permanent ban kept")
        assertTrue(db.history(mc(3)).isEmpty())
        assertEquals(1, db.history(mc(4)).size, "179 days kept")
        assertEquals(1, db.auditCount())
        assertEquals(PurgeStats(), db.purge(NOW))
    }

    @Test
    fun ranksAndStormworksLists() {
        val db = store()
        db.confirmLink(db.createLinkCode(steam(1), "Sam", mc1(), "sw", NOW), discord(1), "polar", NOW).getOrThrow()
        db.ensureAccount(steam(2), "Unlinked", NOW)
        assertEquals(listOf("76561198000000001"), db.verifiedSteamIds())
        db.setRanks(discord(1), listOf("admin", "admin"), "bot", NOW)
        assertEquals(listOf("admin"), db.ranks(steam(1)))
        db.setRanks(discord(1), emptyList(), "other-bot", NOW) // another source's empty list does not wipe this one's
        assertEquals(listOf("admin"), db.ranks(steam(1)))
        db.setRanks(discord(1), listOf("admin", "mod"), "other-bot", NOW)
        assertEquals(listOf("admin", "mod"), db.ranks(steam(1)))
        assertEquals(listOf("76561198000000001"), db.steamIdsWithRanks(listOf("admin", "mod")))
        db.setRanks(discord(1), emptyList(), "other-bot", NOW)
        db.setRanks(discord(1), emptyList(), "bot", NOW)
        assertTrue(db.ranks(steam(1)).isEmpty())
        db.setRanks(discord(1), listOf("admin"), "link-a", NOW)
        assertEquals(listOf("link-a"), db.rankSources("link-"))
        assertEquals(listOf(discord(1)), db.dropRankSource("link-a"))
        assertTrue(db.ranks(steam(1)).isEmpty())
        db.unlink(Account.Discord(discord(1)))
        assertTrue(db.verifiedSteamIds().isEmpty())
        assertTrue(db.steamIdsWithRanks(listOf("admin")).isEmpty())
    }

    @Test
    fun lastServerControlFollowsTheAuditLog() {
        val db = store()
        val g = mc1()
        assertNull(db.lastServerControl(g))
        fun audit(detail: String, at: Long, game: GameId?) = db.audit("polarbot", Origin.DISCORD, "server_control", game, detail, at)
        audit("start", NOW, g)
        assertEquals(true, db.lastServerControl(g))
        audit("stop", NOW + 1, g)
        audit("status", NOW + 2, g)
        audit("start", NOW + 3, GameId("other"))
        assertEquals(false, db.lastServerControl(g))
        audit("restart", NOW + 4, g)
        assertEquals(true, db.lastServerControl(g))
    }

    @Test
    fun revokeLiftsBansOfEveryLinkedAccount() {
        val db = store()
        db.moderate(mc(1).intoIdentity(), ModAction.BAN, null, NOW)
        db.moderate(mc(1).intoIdentity(), ModAction.MUTE, 600uL, NOW)
        db.moderate(mc(2).intoIdentity(), ModAction.BAN, null, NOW)
        val (lifted, identity) = db.revoke(mc(1).intoIdentity(), listOf(ModAction.BAN, ModAction.TEMPBAN), NOW + 1)
        assertEquals(1, lifted)
        assertEquals(mc(1).intoIdentity(), identity)
        assertEquals(listOf(ModAction.MUTE), db.activeSanctions(mc(1), NOW + 2).map { it.action })
        assertEquals(1, db.activeSanctions(mc(2), NOW + 2).size)
        assertEquals(0, db.revoke(mc(1).intoIdentity(), listOf(ModAction.BAN), NOW + 3).first)
    }
}
