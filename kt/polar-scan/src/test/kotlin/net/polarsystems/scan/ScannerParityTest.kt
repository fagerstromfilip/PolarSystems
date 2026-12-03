package net.polarsystems.scan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Full-verdict parity with the Rust scanner goldens (`kt/testdata/scan`): score, ordered signals, domains, risky domains, hacked, nsfw_link. */
class ScannerParityTest {
    private fun read(name: String): String = File(System.getProperty("polar.testdata"), "scan/$name").readText()

    private fun scanner(threat: List<String>, adult: List<String>) = Scanner(
        ScannerConfig(),
        SharedThreatIndex(ThreatIndex.fromText(threat.joinToString("\n"))),
        SharedThreatIndex(ThreatIndex.fromText(adult.joinToString("\n"))),
    )

    private fun show(s: Signal) = "${s.kind.kindId}/${s.weightBits.toString(16)}/${s.detail}"

    /** Empty when equal, else a description. Weights compare by bits. */
    private fun diff(name: String, got: Verdict, want: Verdict): String? {
        val problems = ArrayList<String>()
        if (got.score != want.score) problems += "score ${got.score} != ${want.score}"
        if (got.signals.map(::show) != want.signals.map(::show)) {
            problems += "signals\n    got  ${got.signals.map(::show)}\n    want ${want.signals.map(::show)}"
        }
        if (got.domains != want.domains) problems += "domains ${got.domains} != ${want.domains}"
        if (got.riskyDomains != want.riskyDomains) problems += "risky ${got.riskyDomains} != ${want.riskyDomains}"
        if (got.hacked != want.hacked) problems += "hacked ${got.hacked} != ${want.hacked}"
        if (got.nsfwLink != want.nsfwLink) problems += "nsfw ${got.nsfwLink} != ${want.nsfwLink}"
        return if (problems.isEmpty()) null else "$name: " + problems.joinToString("; ")
    }

    private fun assertNoProblems(problems: List<String>, total: Int) =
        assertTrue(problems.isEmpty(), "${problems.size} of $total mismatched:\n" + problems.take(30).joinToString("\n"))

    @Test
    fun corpusMatchesRustVerdicts() {
        val corpus = VerdictJson.decodeCorpus(read("corpus.json"))
        // One scanner serves the whole corpus (one author per line), like the Rust gate.
        val s = scanner(corpus.first().threatList, emptyList())
        val problems = corpus.mapIndexedNotNull { i, c ->
            assertEquals(corpus.first().threatList, c.threatList)
            diff("corpus#$i(${c.source})", s.scan(c.input.toDomain(), c.lists.toDomain(), c.now), c.verdict.toDomain())
        }
        assertEquals(594, corpus.size)
        assertNoProblems(problems, corpus.size)
    }

    @Test
    fun casesMatchRustVerdicts() {
        val cases = VerdictJson.decodeCases(read("cases.json"))
        val problems = ArrayList<String>()
        var analyses = 0
        for (c in cases) {
            // Every case runs on a fresh scanner.
            val input = c.input.toDomain()
            val lists = c.lists.toDomain()
            diff("${c.group}/${c.name}", scanner(c.threatList, c.adultList).scan(input, lists, c.now), c.verdict.toDomain())
                ?.let(problems::add)
            val a = c.analysis ?: continue
            analyses++
            val metas = a.attachmentsIn.map { AttachmentMeta(it.filename, it.contentType, it.size) }
            val got = scanner(c.threatList, c.adultList).analyze(input, metas, lists, c.now)
            diff("${c.name} (analyze)", got.verdict, a.verdict.toDomain())?.let(problems::add)
            if (got.rating != a.rating) problems += "${c.name}: rating ${got.rating} != ${a.rating}"
        }
        assertEquals(657, cases.size)
        assertTrue(analyses > 0)
        assertNoProblems(problems, cases.size)
    }

    @Test
    fun sequencesMatchRustVerdicts() {
        val sequences = VerdictJson.decodeSequences(read("sequences.json"))
        val problems = ArrayList<String>()
        var steps = 0
        var bursts = 0
        for (seq in sequences) {
            val s = scanner(seq.threatList, seq.adultList)
            for ((i, step) in seq.steps.withIndex()) {
                val where = "${seq.name}#$i(${step.op})"
                steps++
                when (step.op) {
                    "scan", "evaluate" -> {
                        val input = step.input!!.toDomain()
                        val lists = step.lists!!.toDomain()
                        val got = if (step.op == "scan") s.scan(input, lists, step.now) else s.evaluate(input, lists, step.now)
                        if (got.hacked != null) bursts++
                        diff(where, got, step.verdict!!.toDomain())?.let(problems::add)
                        val snap = s.behaviorSnapshot(input.guildId, input.authorId, step.now)
                        val want = step.snapshot?.let {
                            BehaviorSnapshot(it.recentMessages, it.floodWindowMessages, it.flooding, it.burstChannels, it.burst, it.lastSeen)
                        }
                        // Rust exports the snapshot after every step, `null` when the user is not tracked; an evaluate
                        // step must leave exactly the same state (it never records), so it is compared too.
                        if (snap != want) problems += "$where: snapshot $snap != $want"
                    }
                    "sweep" -> s.sweep(step.now)
                    else -> error("$where: unknown op ${step.op}")
                }
                if (s.trackedUsers() != step.trackedUsers) problems += "$where: tracked ${s.trackedUsers()} != ${step.trackedUsers}"
            }
        }
        assertTrue(steps > 50 && bursts > 0, "steps $steps, bursts $bursts")
        assertNoProblems(problems, steps)
    }
}
