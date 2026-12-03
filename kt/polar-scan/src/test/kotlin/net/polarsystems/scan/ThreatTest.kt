package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Port of the `threat.rs` unit tests. */
class ThreatTest {
    private fun url(host: String) = Link(
        raw = "https://$host/x", host = host, unicodeHost = host, registrable = registrableDomain(host),
        isIp = false, isPunycode = host.contains("xn--"), maskedText = null,
    )

    private fun parsed(text: String) = parseList(text).toList()

    private fun index(vararg texts: String) = ThreatIndex.fromTexts(texts.toList())

    @Test
    fun parsesPlainHostsCommentsCrlfBom() {
        val text = "﻿# header comment\r\n" +
            "! adblock comment\r\n" +
            "Evil.COM\r\n" +
            "\r\n" +
            "0.0.0.0 hosts-a.net\r\n" +
            "127.0.0.1\thosts-b.org hosts-c.org # trailing\r\n" +
            "::1 localhost\r\n" +
            "0.0.0.0 0.0.0.0\r\n" +
            "||adblock.io^\r\n" +
            "*.wild.example\r\n" +
            "https://scheme.example:8443/path?q=1\r\n" +
            "trailing-dot.net.\r\n" +
            "discоrd.gift\r\n" +
            "plain.example # inline\n" +
            "404: Not Found\n" +
            "-bad-.com\n" +
            "1.2.3.4\n" +
            "no_dot\n"
        assertEquals(
            listOf(
                "evil.com", "hosts-a.net", "hosts-b.org", "hosts-c.org", "adblock.io", "wild.example", "scheme.example",
                "trailing-dot.net", "xn--discrd-zqf.gift", "plain.example",
            ),
            parsed(text),
        )
        // The BOM does not glue onto the first entry.
        assertEquals(listOf("first.com", "second.com"), parsed("﻿first.com\nsecond.com"))
        assertTrue(parsed("").isEmpty())
        assertTrue(parsed("﻿").isEmpty())
        assertTrue(parsed("\r\n\r\n").isEmpty())
    }

    @Test
    fun htmlErrorPageYieldsNothing() {
        for (page in listOf(
            "<!DOCTYPE html>\n<html><head><title>500</title></head>\n<body>evil.com</body></html>",
            "\n\n  <html>\nevil.com\n</html>",
            "evil.com\n<HTML>\n<body>bad.com</body>\n",
            "<?xml version=\"1.0\"?>\n<Error>evil.com</Error>",
        )) {
            assertTrue(parsed(page).isEmpty(), page)
            assertTrue(index(page).isEmpty())
        }
        // Free-text error bodies are not entries either.
        assertTrue(parsed("404: Not Found").isEmpty())
        assertTrue(parsed("{\"message\": \"rate limited\"}").isEmpty())
    }

    @Test
    fun parentDomainMatch() {
        val idx = index("evil.com\nsub.bad.net\n", "Other.ORG")
        assertEquals(3, idx.size)
        assertTrue(idx.containsHost("evil.com"))
        assertTrue(idx.containsHost("EVIL.com."))
        assertTrue(idx.containsHost("a.b.evil.com"))
        assertTrue(idx.containsHost("sub.bad.net"))
        assertTrue(idx.containsHost("x.sub.bad.net"))
        assertFalse(idx.containsHost("bad.net"), "a listed subdomain must not flag its parent")
        assertFalse(idx.containsHost("notevil.com"))
        assertFalse(idx.containsHost("evil.com.example"))
        assertTrue(idx.containsHost("other.org"))
        assertFalse(idx.containsHost(""))
        assertFalse(ThreatIndex.empty().containsHost("evil.com"))
    }

    @Test
    fun listedPublicSuffixMatchesNothing() {
        val idx = index("co.uk\ngithub.io\n")
        assertFalse(idx.containsHost("bbc.co.uk"))
        assertFalse(idx.containsHost("someone.github.io"))
    }

    @Test
    fun officialNeverMatchedEvenIfListed() {
        val list = "discord.com\ncdn.discordapp.com\nsteamcommunity.com\nyoutu.be\nevil.com\n"
        val idx = index(list)
        assertEquals(1, idx.size)
        for (host in listOf("discord.com", "cdn.discordapp.com", "steamcommunity.com", "youtu.be")) {
            assertFalse(idx.containsHost(host), host)
            assertTrue(threatSignals(listOf(url(host)), idx).isEmpty(), host)
        }

        // Even if an official domain somehow ends up in the set.
        val forced = ThreatIndex.forced(listOf("discord.com", "github.com"))
        assertFalse(forced.containsHost("discord.com"))
        assertFalse(forced.containsHost("gist.github.com"))
        assertTrue(threatSignals(listOf(url("discord.com"), url("github.com")), forced).isEmpty())
    }

    @Test
    fun signalsOncePerDomainWithReason() {
        val idx = index("evil.com\n")
        val sigs = threatSignals(listOf(url("evil.com"), url("www.evil.com"), url("fine.org")), idx)
        assertEquals(1, sigs.size)
        assertEquals(SignalKind.ThreatListDomain, sigs[0].kind)
        assertEquals(THREAT_WEIGHT, sigs[0].weight)
        assertEquals(THREAT_REASON_KEY, sigs[0].detail.key)
        assertEquals(listOf("domain" to "evil.com"), sigs[0].detail.args)

        val ip = url("1.2.3.4").copy(isIp = true)
        assertTrue(threatSignals(listOf(ip), idx).isEmpty())
        assertTrue(threatSignals(emptyList(), idx).isEmpty())
    }

    @Test
    fun punycodeEntriesMatchPunycodeHosts() {
        val idx = index("dіscord.gift\n")
        assertEquals(1, idx.size)
        val host = WebHosts.domainToAscii("dіscord.gift")!!
        assertTrue(idx.containsHost(host))
        assertEquals(1, threatSignals(listOf(url(host)), idx).size)
    }

    @Test
    fun domainLookupAndSharedSwap() {
        val shared = SharedThreatIndex()
        val lookup: DomainLookup = shared
        assertFalse(lookup.contains("evil.com"))
        shared.store(index("evil.com\n"))
        assertTrue(lookup.contains("evil.com"))
        val old = shared.swap(ThreatIndex.empty())
        assertTrue(old.contains("evil.com"))
        assertFalse(lookup.contains("evil.com"))
    }
}
