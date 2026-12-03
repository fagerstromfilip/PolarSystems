package net.polarsystems.scan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the `#[test]`s in `links.rs`. */
class LinksTest {
    private val reasonKeys = listOf(
        "scan-reason-lookalike",
        "scan-reason-punycode",
        "scan-reason-ip-url",
        "scan-reason-shortener",
        "scan-reason-suspicious-tld",
        "scan-reason-masked-link",
        "scan-reason-allowlisted",
        "scan-reason-guild-blocked",
    )

    private fun lists(allow: List<String> = emptyList(), block: List<String> = emptyList()) =
        GuildLists(allow.toSet(), block.toSet(), allowInvites = false)

    private fun signals(text: String, lists: GuildLists = lists()): List<Signal> = linkSignals(extractLinks(text), lists)

    private fun kinds(sigs: List<Signal>) = sigs.map { it.kind }

    private fun total(sigs: List<Signal>) = sigs.fold(0.0f) { a, s -> a + s.weight }

    @Test
    fun extractsPlainMarkdownAndSchemeless() {
        var urls = extractLinks(
            "see https://www.YouTube.com/watch?v=x and example.org/page, " +
                "then [click here](https://evil.example.net/a) or <https://github.com/x>",
        )
        assertEquals(listOf("www.youtube.com", "example.org", "evil.example.net", "github.com"), urls.map { it.host })
        assertEquals("https://www.YouTube.com/watch?v=x", urls[0].raw)
        assertEquals("youtube.com", urls[0].registrable)
        assertEquals("example.org", urls[1].registrable)
        assertEquals("example.net", urls[2].registrable)
        assertEquals("https://evil.example.net/a", urls[2].raw)
        assertEquals("click here", urls[2].maskedText)
        assertTrue(urls.all { !it.isIp && !it.isPunycode })
        assertNull(urls[0].maskedText)

        // Unicode host: punycode `host`, Unicode `unicodeHost`.
        urls = extractLinks("https://dіscord.com/gift")
        assertEquals(1, urls.size)
        assertTrue(urls[0].host.startsWith("xn--"))
        assertTrue(urls[0].isPunycode)
        assertEquals("dіscord.com", urls[0].unicodeHost)

        // IPs only with a scheme; version numbers, files, emails and other schemes are not links.
        urls = extractLinks("http://192.168.0.1/login v1.2.3.4 main.txt me@mail.com ftp://x.org")
        assertEquals(1, urls.size)
        assertTrue(urls[0].isIp)
        assertEquals("192.168.0.1", urls[0].host)
        assertEquals("192.168.0.1", urls[0].registrable)

        // Markdown whose text equals the URL is not masked; `<url>` and titles are accepted.
        urls = extractLinks("[https://github.com/a](https://github.com/a) [x](<https://bit.ly/z> \"t\")")
        assertEquals(2, urls.size)
        assertNull(urls[0].maskedText)
        assertEquals("bit.ly", urls[1].host)
        assertEquals("x", urls[1].maskedText)

        // `user@host` userinfo does not hide the real host.
        urls = extractLinks("https://discord.com@evil.example/x")
        assertEquals("evil.example", urls[0].host)
    }

    @Test
    fun homoglyphAndTypoLookalikesFlagged() {
        val punycode = assertNotNull(WebHosts.domainToAscii("dіscord.com"))
        for (text in listOf(
            "https://dіscord.com/nitro",
            "free nitro dіscord.com/gift",
            "https://discorcl.com/gift",
            "discorcl.com",
            "https://steamcommunlty.com/tradeoffer/new",
            "https://$punycode/gift",
            "$punycode/gift",
            "https://discord-gift.ru/claim",
            "https://discord.com.evil.net/login",
        )) {
            val sigs = signals(text)
            assertTrue(SignalKind.LookalikeDomain in kinds(sigs), "$text: $sigs")
            val sig = sigs.first { it.kind == SignalKind.LookalikeDomain }
            assertEquals(W_LOOKALIKE, sig.weight)
            assertEquals("scan-reason-lookalike", sig.detail.key)
            assertTrue(sig.detail.args.any { it.first == "domain" })
            assertTrue(sig.detail.args.any { it.first == "brand" })
        }
    }

    @Test
    fun mixedScriptPunycodeFlagged() {
        val sigs = signals("https://pаypal.com/login") // Cyrillic а
        assertTrue(SignalKind.PunycodeDomain in kinds(sigs), "$sigs")
        assertTrue(SignalKind.LookalikeDomain in kinds(sigs), "$sigs")
        // Single-script IDNs are ordinary.
        for (text in listOf("https://münchen.de", "https://例え.jp", "https://пример.рф")) {
            assertTrue(signals(text).isEmpty(), text)
        }
    }

    @Test
    fun officialAndSubdomainsNeverFlagged() {
        for (text in listOf(
            "https://discord.com/channels/1/2/3",
            "discord.com",
            "https://discord.gg/abc",
            "https://ptb.discord.com/app",
            "https://cdn.discordapp.com/attachments/1/2/a.png",
            "https://media.discordapp.net/x.gif",
            "https://discord.gift/abcdef",
            "https://steamcommunity.com/id/me",
            "https://store.steampowered.com/app/570",
            "https://github.com/rust-lang/rust",
            "https://youtu.be/dQw4w9WgXcQ",
            "https://www.twitch.tv/somebody",
            "[Discord](https://discord.com)",
            "[discord.com](https://discord.com/app)",
        )) {
            val sigs = signals(text)
            assertTrue(sigs.isEmpty(), "$text: $sigs")
        }
        for (host in OFFICIAL_DOMAINS) {
            val sigs = signals("https://$host/x https://www.$host/y")
            assertTrue(sigs.isEmpty(), "$host: $sigs")
        }
    }

    @Test
    fun maskedLinkDetected() {
        var sigs = signals("[discord.com/gifts](https://evil.example.net/x)")
        val masked = sigs.filter { it.kind == SignalKind.MaskedLink }
        assertEquals(1, masked.size, "$sigs")
        assertEquals(W_MASKED_LINK, masked[0].weight)
        assertEquals("scan-reason-masked-link", masked[0].detail.key)
        assertTrue(("domain" to "example.net") in masked[0].detail.args)
        assertTrue(("shown" to "discord.com") in masked[0].detail.args)

        sigs = signals("[https://steamcommunity.com](https://steamcornmunity.ru)")
        assertTrue(SignalKind.MaskedLink in kinds(sigs), "$sigs")

        // Plain labels, and text naming the same site, are ordinary formatting.
        for (text in listOf(
            "[the docs](https://docs.rs/tokio)",
            "[github.com/foo](https://github.com/foo/bar)",
            "[www.example.org](https://example.org/)",
        )) {
            assertTrue(signals(text).isEmpty(), text)
        }
    }

    @Test
    fun allowlistSuppresses() {
        var l = lists(allow = listOf("discorcl.com"))
        var sigs = signals("https://discorcl.com/x https://cdn.discorcl.com/y", l)
        assertEquals(listOf(SignalKind.AllowlistedDomain), kinds(sigs))
        assertEquals(W_ALLOWLISTED, sigs[0].weight)
        assertEquals("scan-reason-allowlisted", sigs[0].detail.key)
        assertEquals(listOf("domain" to "discorcl.com"), sigs[0].detail.args)

        // Other domains in the same message are unaffected.
        sigs = signals("https://discorcl.com https://dlscord.com", l)
        assertTrue(SignalKind.LookalikeDomain in kinds(sigs))

        // Block beats allow and fires for any subdomain.
        l = lists(allow = listOf("evil.example"), block = listOf("evil.example"))
        sigs = signals("see https://a.b.evil.example/x", l)
        assertEquals(listOf(SignalKind.GuildBlockedDomain), kinds(sigs))
        assertEquals(W_GUILD_BLOCKED, sigs[0].weight)
        assertEquals("scan-reason-guild-blocked", sigs[0].detail.key)
    }

    @Test
    fun ipShortenerAndSuspiciousTld() {
        var sigs = signals("http://203.0.113.9/login")
        assertEquals(listOf(SignalKind.IpAddressUrl), kinds(sigs))
        assertEquals(W_IP_URL, sigs[0].weight)
        val v6 = assertNotNull(parseUrl("http://[2001:db8::1]/x", false))
        assertTrue(v6.isIp)
        assertEquals("2001:db8::1", v6.registrable)
        assertEquals(listOf(SignalKind.IpAddressUrl), kinds(linkSignals(listOf(v6), lists())))

        sigs = signals("https://bit.ly/3abc and bit.ly/3abc")
        assertEquals(listOf(SignalKind.UrlShortener), kinds(sigs))
        assertEquals(W_SHORTENER, sigs[0].weight)

        sigs = signals("https://free-gift.xyz/claim")
        assertEquals(listOf(SignalKind.SuspiciousTld), kinds(sigs))
        assertEquals(W_SUSPICIOUS_TLD, sigs[0].weight)
        // A suspicious TLD alone is not a signal.
        assertTrue(signals("https://mycoolblog.xyz/post").isEmpty())
        assertTrue(signals("https://yandex.ru").isEmpty())
    }

    @Test
    fun capsAt20Urls() {
        var text = (0 until 30).joinToString("") { "https://site$it.example.com/ " }
        var urls = extractLinks(text)
        assertEquals(MAX_URLS, urls.size)
        assertEquals("site0.example.com", urls[0].host)
        assertEquals("site19.example.com", urls[19].host)

        text = (0 until 30).joinToString("") { "[x](https://m$it.example.com) n$it.example.org " }
        urls = extractLinks(text)
        assertEquals(MAX_URLS, urls.size)
        assertEquals("m0.example.com", urls[0].host)
        assertEquals("n0.example.org", urls[1].host)
        assertEquals("n9.example.org", urls[19].host)

        // linkSignals also never looks past the cap.
        val many = (0 until 50).map {
            Link("http://10.0.0.$it", "10.0.0.$it", "10.0.0.$it", "10.0.0.$it", true, false, null)
        }
        assertEquals(MAX_URLS, linkSignals(many, lists()).size)
    }

    @Test
    fun plainTextNoSignals() {
        for (text in listOf(
            "hello everyone, how was your weekend?",
            "gg wp, that was a close match",
            "the meeting is at 3.30 tomorrow, version 1.2.3 is out",
            "check out https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "repo: https://github.com/rust-lang/rust/issues/1",
            "on sale: https://store.steampowered.com/app/1091500/Cyberpunk_2077/",
            "live now https://www.twitch.tv/somestreamer",
            "https://en.wikipedia.org/wiki/Rust_(programming_language)",
            "news: https://www.bbc.co.uk/news/world-1 and https://www.nytimes.com/2026/10/x.html",
            "https://www.reddit.com/r/rust/ and https://x.com/someone/status/1",
            "join us https://discord.gg/rust",
            "gif: https://tenor.com/view/cat-123 https://imgur.com/a/b",
            "docs at docs.rs/tokio or discord.js.org or discordpy.readthedocs.io",
            "server list: https://top.gg/bot/1 https://disboard.org/server/2",
            "https://steamdb.info/app/570/ https://www.google.com/search?q=rust",
            "my mail is someone@example.com",
            "files: main.rs config.toml notes.txt",
        )) {
            val sigs = signals(text)
            assertTrue(sigs.isEmpty(), "$text: $sigs")
            assertTrue(total(sigs) <= 0.0f)
        }
    }

    @Test
    fun reasonKeysExistInFtl() {
        val ftl = File(System.getProperty("polar.locales"), "en/scan-links.ftl").readText()
        for (key in reasonKeys) {
            assertTrue(ftl.lines().any { it.startsWith("$key =") }, "$key missing from scan-links.ftl")
        }
        // Every key emitted by the signal tests above is in the list.
        val l = lists(allow = listOf("allowed.example"), block = listOf("blocked.example"))
        val sigs = signals(
            "https://allowed.example https://blocked.example http://1.2.3.4 " +
                "https://bit.ly/x https://free-gift.xyz https://pаypal.com " +
                "[discord.com](https://other.example)",
            l,
        )
        for (sig in sigs) assertTrue(sig.detail.key in reasonKeys, sig.detail.key)
        assertEquals(reasonKeys.size, sigs.map { it.detail.key }.toSet().size)
    }

    @Test
    fun riskyDomainsSkipOfficialAndPlainDomains() {
        val sigs = signals("https://bit.ly/x https://github.com https://example.org")
        val domains = listOf("bit.ly", "github.com", "example.org")
        assertEquals(listOf("bit.ly"), riskyDomains(sigs, domains))
    }

    @Test
    fun singleScriptFollowsUts39() {
        assertTrue(isSingleScript("münchen"))
        assertTrue(isSingleScript("例え")) // Han + Hiragana resolve to Japanese
        assertTrue(isSingleScript("пример"))
        assertTrue(isSingleScript("abc-123"))
        assertTrue(!isSingleScript("pаypal")) // Latin + Cyrillic
        assertTrue(isSingleScript(""))
    }

    // Expected values come from the Rust crate (links::extract_urls / link_signals).
    @Test
    fun underscoresAtLabelEdgesDoNotHideTheRegistrableDomain() {
        for ((text, domain) in listOf(
            "[Claim nitro](https://_x.dlscord.co.uk/gift)" to "dlscord.co.uk",
            "https://x._dlscord.co.uk/x" to "dlscord.co.uk",
        )) {
            val links = extractLinks(text)
            assertEquals(domain, links.single().registrable, text)
            val sig = signals(text).single { it.kind == SignalKind.LookalikeDomain }
            assertEquals(listOf("domain" to domain, "brand" to "discord"), sig.detail.args)
        }
        // linkify cannot start a URL at `_`: the schemeless rest is what Rust extracts.
        val rest = extractLinks("https://_a.discord-gift.pages.dev").single()
        assertEquals("a.discord-gift.pages.dev", rest.host)
        assertEquals("discord-gift.pages.dev", rest.registrable)
        assertTrue(extractLinks("https://evil_.dlscord.co.uk/x").isEmpty())
        // The suffix lookup itself copes with `_` at the edges.
        assertEquals("dlscord.co.uk", registrableDomain("_x.dlscord.co.uk"))
        assertEquals("dlscord.co.uk", registrableDomain("evil_.dlscord.co.uk"))
        assertEquals("_dlscord.co.uk", registrableDomain("x._dlscord.co.uk"))
    }

    @Test
    fun veryLongHostsStillFindTheirRegistrableDomain() {
        val host = "a.".repeat(127) + "dlscord.co.uk"
        assertTrue(host.length > 253)
        assertEquals("dlscord.co.uk", registrableDomain(host))
        val links = extractLinks("https://$host/x")
        assertEquals("dlscord.co.uk", links.single().registrable)
        assertTrue(SignalKind.LookalikeDomain in kinds(linkSignals(links, lists())))
    }

    @Test
    fun manyCandidatesAreScannedWithoutQuadraticCopying() {
        val text = "a.b ".repeat(20000) + "https://example.org/"
        val start = System.nanoTime()
        val links = extractLinks(text)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5000)
        // Not only fast: the one real URL after the 20 000 non-URL candidates is still found.
        assertEquals("example.org", links.lastOrNull()?.host, links.takeLast(3).toString())
    }
}
