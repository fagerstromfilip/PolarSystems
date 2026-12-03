package net.polarsystems.scan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Link, domain and brand behaviour against the Rust goldens (`kt/testdata/scan`). */
class GoldenLinksTest {
    private fun read(name: String): String = File(System.getProperty("polar.testdata"), "scan/$name").readText()

    /** The kinds `links::link_signals` can emit, in the order Rust emits them (they come first in a verdict). */
    private val linkKinds = setOf(
        SignalKind.GuildBlockedDomain, SignalKind.AllowlistedDomain, SignalKind.MaskedLink, SignalKind.IpAddressUrl,
        SignalKind.LookalikeDomain, SignalKind.PunycodeDomain, SignalKind.UrlShortener, SignalKind.SuspiciousTld,
    )

    private fun show(s: Signal) = "${s.kind.kindId}/${s.weightBits.toString(16)}/${s.detail}"

    /** Checks one message; returns the problems found. */
    private fun check(name: String, content: String, lists: GuildLists, golden: Verdict, urls: List<ExtractedUrlDto>?): List<String> {
        val problems = ArrayList<String>()
        val links = extractLinks(content)
        if (urls != null) {
            val got = links.map { listOf(it.raw, it.host, it.unicodeHost, it.registrable, it.isIp, it.isPunycode, it.maskedText) }
            val want = urls.map { listOf(it.raw, it.host, it.unicodeHost, it.registrable, it.isIp, it.isPunycode, it.maskedText) }
            if (got != want) problems += "$name: urls\n  got  $got\n  want $want"
        }
        val mine = linkSignals(links, lists)
        val wantSignals = golden.signals.filter { it.kind in linkKinds }
        if (mine.map(::show) != wantSignals.map(::show)) {
            problems += "$name: link signals\n  got  ${mine.map(::show)}\n  want ${wantSignals.map(::show)}"
        }
        val domains = links.map { it.registrable }.distinct()
        if (domains != golden.domains) problems += "$name: domains got $domains want ${golden.domains}"
        // Threat-list signals belong to Task 5; take Rust's so the risky-domain rule can be checked here.
        val withThreats = mine + golden.signals.filter { it.kind == SignalKind.ThreatListDomain }
        val risky = riskyDomains(withThreats, domains)
        if (risky != golden.riskyDomains) problems += "$name: risky domains got $risky want ${golden.riskyDomains}"
        return problems
    }

    @Test
    fun goldenCasesForLinksAndBrandsMatchRust() {
        val cases = VerdictJson.decodeCases(read("cases.json"))
        val problems = cases.flatMap { c ->
            check("${c.group}/${c.name}", c.input.content, c.lists.toDomain(), c.verdict.toDomain(), c.urls)
        }
        assertTrue(problems.isEmpty(), "${problems.size} mismatches in ${cases.size} cases:\n" + problems.take(40).joinToString("\n"))
        // The comparison is not vacuous: every link kind occurs and all 588 exported URLs were compared.
        assertEquals(588, cases.sumOf { it.urls.size })
        val kinds = cases.flatMap { it.verdict.toDomain().signals }.map { it.kind }.toSet()
        assertTrue(kinds.containsAll(linkKinds), "golden kinds missing: ${linkKinds - kinds}")
    }

    @Test
    fun goldenCorpusLinksMatchRust() {
        val corpus = VerdictJson.decodeCorpus(read("corpus.json"))
        val problems = corpus.withIndex().flatMap { (i, c) ->
            check("corpus#$i", c.input.content, c.lists.toDomain(), c.verdict.toDomain(), null)
        }
        assertTrue(problems.isEmpty(), "${problems.size} mismatches in ${corpus.size} entries:\n" + problems.take(40).joinToString("\n"))
    }

    @Test
    fun goldenSequencesLinksMatchRust() {
        val problems = ArrayList<String>()
        for ((si, seq) in VerdictJson.decodeSequences(read("sequences.json")).withIndex()) {
            for ((i, step) in seq.steps.withIndex()) {
                val input = step.input ?: continue
                val verdict = step.verdict ?: continue
                problems += check("seq$si#$i", input.content, step.lists!!.toDomain(), verdict.toDomain(), null)
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} mismatches:\n" + problems.take(40).joinToString("\n"))
    }
}
