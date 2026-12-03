package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExplainTest {
    private fun sig(kind: SignalKind, weight: Float, args: List<Pair<String, String>>) =
        Signal(kind, weight, Reason("scan-reason-test", args))

    @Test
    fun keysFollowTheKindName() {
        for (kind in SignalKind.ALL) {
            assertEquals("scan-explain-${kind.kindId}", explainKey(kind))
        }
        assertTrue(PROTECTED_BRANDS.all { officialAddress(it) != "the brand's own site" })
    }

    @Test
    fun lookalikeNamesTheRealAddress() {
        val s = sig(
            SignalKind.LookalikeDomain, 4.5f,
            listOf("domain" to "dlscord.com", "brand" to "discord"),
        )
        val e = explanation(s)
        assertEquals("scan-explain-lookalike", e.key)
        assertTrue(("official" to "discord.com") in e.args)
        assertTrue(("domain" to "dlscord.com") in e.args)
    }

    @Test
    fun strongestDistinctKindsAndAdultAlways() {
        val signals = listOf(
            sig(SignalKind.ScamPhrase, 1.0f, listOf("phrase" to "a")),
            sig(SignalKind.ScamPhrase, 3.0f, listOf("phrase" to "b")),
            sig(SignalKind.LookalikeDomain, 4.5f, emptyList()),
            sig(SignalKind.AllowlistedDomain, -3.0f, emptyList()),
            sig(SignalKind.NewAccount, 1.0f, emptyList()),
            sig(SignalKind.AdultDomain, 0.0f, listOf("domain" to "x.com")),
        )
        val keys = topExplanations(signals, 2).map { it.key }
        assertEquals(
            listOf("scan-explain-lookalike", "scan-explain-scam-phrase", "scan-explain-adult-domain"),
            keys,
        )
        val e = topExplanations(signals, 2)
        assertEquals(listOf("phrase" to "b"), e[1].args)
        assertTrue(topExplanations(emptyList(), 3).isEmpty())
    }
}
