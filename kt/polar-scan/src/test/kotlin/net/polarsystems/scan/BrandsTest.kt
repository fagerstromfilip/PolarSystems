package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the `#[test]`s in `brands.rs`, plus checks of the string-distance port. */
class BrandsTest {
    private fun ascii(host: String): String = assertNotNull(WebHosts.domainToAscii(host), "valid test host $host")

    @Test
    fun officialExactAndSubdomain() {
        assertTrue(isOfficial("discord.com"))
        assertTrue(isOfficial("cdn.discordapp.com"))
        assertTrue(!isOfficial("notdiscord.com"))
        assertTrue(!isOfficial("discord.com.evil.net"))
    }

    @Test
    fun homoglyphsFlagged() {
        // Cyrillic і (U+0456), Cyrillic о (U+043E), Cyrillic а/р/ӏ.
        for (host in listOf("dіscord.com", "discоrd.gg", "аррӏе.com", "steamcommunіty.com")) {
            val h = ascii(host)
            assertTrue(h.startsWith("xn--"), "$host -> $h")
            assertNotNull(lookalikeBrand(h), "$host ($h) not flagged")
        }
        assertEquals("discord", lookalikeBrand(ascii("dіscord.com")))
    }

    @Test
    fun typosFlagged() {
        val cases = listOf(
            "discorcl.com" to "discord",
            "dlscord.com" to "discord",
            "discrod.gift" to "discord",
            "disscord.com" to "discord",
            "steamcommunlty.com" to "steamcommunity",
            "steamcornmunity.com" to "steamcommunity",
            "stearncommunity.ru" to "steamcommunity",
            "steampowerd.com" to "steampowered",
            "app1e.com" to "apple",
            "rnicrosoft.com" to "microsoft",
            "paypa1.com" to "paypal",
            "g1thub.com" to "github",
            "robl0x.com" to "roblox",
            "epicgame.com" to "epicgames",
            "dlsclord-gift.com" to "discord",
            "dlsclord.com" to "discord",
            "stearncornmunity.com" to "steamcommunity",
        )
        for ((host, brand) in cases) assertEquals(brand, lookalikeBrand(host), host)
    }

    @Test
    fun strictBrandOnForeignDomainAndCompoundsFlagged() {
        for (host in listOf(
            "discord.gifts",
            "steamcommunity.ru",
            "discordgift.com",
            "discord-nitro.com",
            "dlscord-gift.xyz",
            "steam-community.ru",
            "steamcommunitytrade.com",
            "freestearn.ru",
            "nitro-dlscord.com",
            "discord.com.evil.net",
            "steamcommunity.com-trade.ru",
            "login.dіscord.com",
        )) {
            assertNotNull(lookalikeBrand(ascii(host)), "$host not flagged")
        }
    }

    @Test
    fun officialNeverLookalike() {
        for (host in OFFICIAL_DOMAINS) {
            assertNull(lookalikeBrand(host), host)
            assertNull(lookalikeBrand("cdn.$host"), host)
        }
        for (host in listOf(
            "discord.com.",
            "ptb.discord.com",
            "media.discordapp.net",
            "store.steampowered.com",
            "help.steampowered.com",
            "gist.github.com",
            "m.youtube.com",
            "www.twitch.tv",
        )) {
            assertNull(lookalikeBrand(host), host)
        }
    }

    @Test
    fun ordinaryDomainsNotLookalikes() {
        for (host in listOf(
            "wikipedia.org", "en.wikipedia.org", "bbc.co.uk", "nytimes.com", "reddit.com", "twitter.com", "x.com",
            "imgur.com", "tenor.com", "streamable.com", "stream.me", "team.gg", "switch.com", "nintendo.com",
            "gitlab.com", "discogs.com", "discords.com", "discordjs.guide", "discord.js.org", "discordpy.readthedocs.io",
            "discordbotlist.com", "disboard.org", "top.gg", "steamdb.info", "steamcharts.com", "steamgifts.com",
            "freenitro.com", "nitro.gg", "modern.com", "clean.com", "nitrado.net", "metro.co.uk", "stern.de", "goodie.com", "boogie.com", "google.se",
            "google.co.uk", "apple.co.uk", "minecraft.wiki", "user.github.io", "drive.google.com", "dropbox.com",
            "whatsapp.com", "pineapple.com", "goggle.com", "1.2.3.4", "",
        )) {
            assertNull(lookalikeBrand(host), host)
        }
    }

    // The damerau_levenshtein tests of strsim 0.11.1 (the unrestricted variant).
    @Test
    fun damerauLevenshteinMatchesStrsim() {
        assertEquals(0, damerauLevenshtein("", ""))
        assertEquals(0, damerauLevenshtein("damerau", "damerau"))
        assertEquals(7, damerauLevenshtein("", "damerau"))
        assertEquals(7, damerauLevenshtein("damerau", ""))
        assertEquals(2, damerauLevenshtein("ca", "abc"))
        assertEquals(2, damerauLevenshtein("ab", "bca"))
        assertEquals(3, damerauLevenshtein("damerau", "aderua"))
        assertEquals(3, damerauLevenshtein("aderua", "damerau"))
        assertEquals(3, damerauLevenshtein("\u00F6\u0999\u9999", "abc"))
        assertEquals(3, damerauLevenshtein("abc", "\u00F6\u0999\u9999"))
        assertEquals(6, damerauLevenshtein("damerau", "aderuaxyz"))
        assertEquals(6, damerauLevenshtein("aderuaxyz", "damerau"))
        assertEquals(5, damerauLevenshtein("Stewart", "Colbert"))
        assertEquals(4, damerauLevenshtein("abcdefghijkl", "bacedfgihjlk"))
        assertEquals(
            36,
            damerauLevenshtein("The quick brown fox jumped over the angry dog.", "Lehem ipsum dolor sit amet, dicta latine an eam."),
        )
        assertEquals(1, damerauLevenshtein("foobar", "ofobar"))
        assertEquals(1, damerauLevenshtein("specter", "spectre"))
        assertEquals(3, damerauLevenshtein("a cat", "an abct"))
    }
}
