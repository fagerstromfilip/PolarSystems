package net.polarsystems.scan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Content rules and attachment names against the Rust goldens (`kt/testdata/scan`). */
class GoldenContentTest {
    private fun read(name: String): String = File(System.getProperty("polar.testdata"), "scan/$name").readText()

    /** The kinds `content::content_signals` can emit. */
    private val contentKinds = setOf(
        SignalKind.ScamPhrase, SignalKind.CriticalPhrase, SignalKind.SocialFunnel, SignalKind.ProfileRedirect,
        SignalKind.DiscordInvite, SignalKind.MassMention, SignalKind.EveryoneAttempt, SignalKind.NewAccount,
        SignalKind.RecentlyJoined, SignalKind.PriorPunishments,
    )

    private fun show(s: Signal) = "${s.kind.kindId}/${s.weightBits.toString(16)}/${s.detail}"

    private val seen = HashSet<SignalKind>()

    private fun check(name: String, input: MessageInputDto, lists: GuildListsDto, now: Long, golden: Verdict): List<String> {
        val mine = contentSignals(input.toDomain(), extractLinks(input.content), lists.toDomain(), now)
        val want = golden.signals.filter { it.kind in contentKinds }
        seen += want.map { it.kind }
        return if (mine.map(::show) == want.map(::show)) {
            emptyList()
        } else {
            listOf("$name: content signals\n  got  ${mine.map(::show)}\n  want ${want.map(::show)}")
        }
    }

    @Test
    fun goldenContentSignalsMatchRust() {
        val problems = ArrayList<String>()
        var compared = 0
        var steps = 0
        val cases = VerdictJson.decodeCases(read("cases.json"))
        for (c in cases) {
            problems += check("${c.group}/${c.name}", c.input, c.lists, c.now, c.verdict.toDomain())
            compared++
        }
        val corpus = VerdictJson.decodeCorpus(read("corpus.json"))
        for ((i, c) in corpus.withIndex()) {
            problems += check("corpus#$i", c.input, c.lists, c.now, c.verdict.toDomain())
            compared++
        }
        for ((si, seq) in VerdictJson.decodeSequences(read("sequences.json")).withIndex()) {
            for ((i, step) in seq.steps.withIndex()) {
                val input = step.input ?: continue
                val verdict = step.verdict ?: continue
                problems += check("seq$si#$i", input, step.lists!!, step.now, verdict.toDomain())
                compared++
                steps++
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} mismatches in $compared inputs:\n" + problems.take(40).joinToString("\n"))
        // Not vacuous: every content kind occurs in the goldens.
        assertTrue(seen.containsAll(contentKinds), "golden kinds missing: ${contentKinds - seen}")
        assertEquals(cases.size + corpus.size + steps, compared)
        assertTrue(steps > 0 && cases.size > 600 && corpus.isNotEmpty())
    }

    private fun classId(c: AttachmentClass) = c.id

    @Test
    fun goldenAttachmentAnalysisMatchesRust() {
        val cases = VerdictJson.decodeCases(read("cases.json")).filter { it.analysis != null }
        val problems = ArrayList<String>()
        val attachmentKinds = HashSet<SignalKind>()
        val classes = HashSet<AttachmentClass>()
        var reports = 0
        for (c in cases) {
            val a = c.analysis!!
            val mine = a.attachmentsIn.map { analyzeAttachment(AttachmentMeta(it.filename, it.contentType, it.size)) }
            if (mine.size != a.attachments.size) {
                problems += "${c.name}: ${mine.size} reports, want ${a.attachments.size}"
                continue
            }
            for ((m, w) in mine.zip(a.attachments)) {
                reports++
                classes += m.attachmentClass
                val wantSignals = w.signals.map { it.toDomain() }
                attachmentKinds += wantSignals.map { it.kind }
                val gotContent = when (m.content) {
                    ContentAnalysis.NotApplicable -> "not_applicable"
                    ContentAnalysis.Pending -> "pending"
                    is ContentAnalysis.Analyzed -> "analyzed"
                }
                if (m.filename != w.filename || classId(m.attachmentClass) != w.attachmentClass || m.size != w.size ||
                    gotContent != w.content.type || m.signals.map(::show) != wantSignals.map(::show)
                ) {
                    problems += "${c.name}/${w.filename}: got ${m.attachmentClass}/${m.signals.map(::show)}/$gotContent want " +
                        "${w.attachmentClass}/${wantSignals.map(::show)}/${w.content.type}"
                }
            }
            // The rating fuses the verdict's signals with the attachment signals.
            val verdict = a.verdict.toDomain()
            val extra = mine.flatMap { it.allSignals() }
            val rating = if (extra.isEmpty()) verdict.score else fuse(verdict.signals + extra)
            if (rating != a.rating) problems += "${c.name}: rating $rating want ${a.rating}"
        }
        assertTrue(problems.isEmpty(), "${problems.size} mismatches in $reports reports:\n" + problems.take(40).joinToString("\n"))
        val wantKinds = setOf(SignalKind.ExecutableAttachment, SignalKind.DoubleExtension, SignalKind.AttachmentTypeMismatch)
        assertTrue(attachmentKinds.containsAll(wantKinds), "attachment kinds missing from goldens: ${wantKinds - attachmentKinds}")
        // Audio never occurs in the goldens (covered by AttachmentsTest), nor does an Analyzed content slot.
        assertEquals(AttachmentClass.entries.toSet() - AttachmentClass.Audio, classes, "attachment classes in goldens")
        assertTrue(reports >= 45)
    }
}
