package net.polarsystems.scan

/** A dry-run analysis of a message and its attachments ([Scanner.analyze]). */
data class Analysis(
    /** What the live scanner rules say about the text ([Scanner.evaluate]); its score is what the guild's thresholds act on. */
    val verdict: Verdict,
    /** One report per attachment, in input order. */
    val attachments: List<AttachmentReport>,
    /** 0..=100: the verdict's signals plus every attachment signal, fused the same way. Equals the verdict's score when the attachments raise nothing. */
    val rating: Int,
)

data class ScannerConfig(val behavior: BehaviorConfig = BehaviorConfig())

/**
 * Runs every rule set on a message and fuses the signals. Port of `lib.rs`.
 *
 * Thread-safe: the threat index is swapped atomically by the updater and the behaviour tracker locks one shard per
 * call, so one Scanner serves every guild concurrently. Nothing here does I/O or reads the clock; no URL is ever
 * fetched. [adult] holds the adult-site domains: a link to one sets [Verdict.nsfwLink] and adds a
 * [SignalKind.AdultDomain] reason of weight 0, never touching the score.
 */
class Scanner(
    config: ScannerConfig = ScannerConfig(),
    private val threat: SharedThreatIndex,
    private val adult: SharedThreatIndex = SharedThreatIndex(ThreatIndex.empty()),
) {
    private val behavior = BehaviorTracker(config.behavior)

    /**
     * Scans one message: link shape, content rules, behaviour and threat lists, fused by [fuse].
     *
     * A guild allowlist never overrides the threat lists: a threat-listed domain matches even when allowlisted (the
     * allowlist only suppresses the heuristic link-shape signals). Every call records the message in the behaviour
     * tracker, so call it once per message (an edit with the same message id replaces the earlier entry).
     */
    fun scan(input: MessageInput, lists: GuildLists, now: Long): Verdict = run(input, lists, now, true)

    /**
     * A side-effect-free [scan] for dry runs (`/scanner test`): the same link, content and threat-list rules, but the
     * behaviour tracker is neither read nor written, so there are no flood or burst signals and `hacked` is always
     * null. For a message that raises no behaviour signal the score equals [scan]'s.
     */
    fun evaluate(input: MessageInput, lists: GuildLists, now: Long): Verdict = run(input, lists, now, false)

    /** [evaluate] plus attachment metadata rules: nothing is recorded and no file is fetched. */
    fun analyze(input: MessageInput, attachments: List<AttachmentMeta>, lists: GuildLists, now: Long): Analysis {
        val verdict = evaluate(input, lists, now)
        val reports = attachments.map(::analyzeAttachment)
        val extra = reports.flatMap { it.allSignals() }
        val rating = if (extra.isEmpty()) verdict.score else fuse(verdict.signals + extra)
        return Analysis(verdict, reports, rating)
    }

    private fun run(input: MessageInput, lists: GuildLists, now: Long, observe: Boolean): Verdict {
        val urls = extractLinks(input.content)

        val signals = ArrayList<Signal>(linkSignals(urls, lists))
        val threats = threatSignals(urls, threat.load())
        val threatListed = threats.mapNotNull(::signalDomain)
        signals += threats

        signals += contentSignals(input, urls, lists, now)

        // Adult sites: their own category. A guild-allowlisted (and not blocked) domain is left alone.
        val adultIndex = adult.load()
        val adultHits = if (adultIndex.isEmpty() || urls.isEmpty()) {
            emptyList()
        } else {
            adultSignals(urls.filter { !guildAllowed(it, lists) }, adultIndex)
        }
        val nsfwLink = adultHits.isNotEmpty()
        signals += adultHits

        var hacked: HackedBurst? = null
        if (observe) {
            // Only links that could be malicious count towards a hacked-account burst: an official or
            // guild-allowlisted link shared in several channels is not one, unless it is threat-listed.
            val riskyLink = urls.any { u ->
                u.registrable in threatListed || (!isOfficial(u.host) && !guildAllowed(u, lists))
            }
            val (behaviorSignals, burst) = behavior.observe(input, riskyLink, now)
            signals += behaviorSignals
            hacked = burst
        }

        val domains = LinkedHashSet<String>().apply { urls.forEach { add(it.registrable) } }.toList()

        return Verdict(
            score = fuse(signals),
            signals = signals,
            domains = domains,
            riskyDomains = riskyDomains(signals, domains),
            hacked = hacked,
            nsfwLink = nsfwLink,
        )
    }

    /** Read-only view of what the behaviour tracker holds about one user (for `/lookup`); null when nothing is tracked. Changes nothing. */
    fun behaviorSnapshot(guildId: Long, authorId: Long, now: Long): BehaviorSnapshot? = behavior.snapshot(guildId, authorId, now)

    /** Sweeps the behaviour tracker. */
    fun sweep(now: Long) = behavior.sweep(now)

    /** Users the behaviour tracker currently holds. */
    fun trackedUsers(): Int = behavior.len()
}

/** Allowlisted by the guild and not also blocked (block wins, as in [linkSignals]). */
private fun guildAllowed(url: Link, lists: GuildLists): Boolean {
    val blocked = url.registrable in lists.block || url.host in lists.block
    val allowed = url.registrable in lists.allow || url.host in lists.allow
    return allowed && !blocked
}
