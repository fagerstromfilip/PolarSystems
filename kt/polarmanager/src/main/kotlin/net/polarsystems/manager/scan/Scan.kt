package net.polarsystems.manager.scan

import net.polarsystems.manager.config.MANAGER_TUNING
import net.polarsystems.manager.config.ScanConfig
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile

// polar-scan on relayed chat (Rust `scan.rs`). Game chat has no guild, account age or mentions, so only the link,
// content, behaviour (flood) and threat-list rules apply.

/** Largest threat-list file read. */
private val MAX_LIST_BYTES: Long get() = MANAGER_TUNING["scan.max_list_bytes"]

/** Why a message was blocked. */
data class Flagged(val score: Int, val signals: List<String>)

/** FNV-1a: stable ids for the scanner's per-author / per-channel behaviour tracking. */
internal fun stableId(s: String): Long {
    var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
    for (b in s.toByteArray()) {
        h = h xor (b.toLong() and 0xff)
        h *= 0x100000001b3L
    }
    return if (h == 0L) 1 else h
}

/** The scanner, threat lists and verdicts behind one interface, so the hub does not depend on polar-scan's types. */
interface ChatScanner {
    /** Non-null if the message must be blocked. [channel] groups messages (the game id or `discord`). */
    fun check(channel: String, author: String, text: String, now: Long): Flagged?

    /** Re-reads the threat-list directory; the number of hosts, or `null` without a directory. */
    fun reload(): Int?

    /** Drops behaviour-tracker state older than its windows. */
    fun sweep(now: Long)
}

class PolarChatScanner(config: ScanConfig) : ChatScanner {
    private val log = LoggerFactory.getLogger(PolarChatScanner::class.java)
    private val threat = net.polarsystems.scan.SharedThreatIndex(net.polarsystems.scan.ThreatIndex.empty())
    private val scanner = net.polarsystems.scan.Scanner(net.polarsystems.scan.ScannerConfig(), threat)
    private val threshold = config.blockThreshold
    private val blockAdult = config.blockAdultLinks
    private val dir = config.threatlistDir
    private val messageIds = AtomicLong(1)

    override fun reload(): Int? {
        val d = dir ?: return null
        val index = loadDir(d)
        threat.store(index)
        return index.size
    }

    override fun check(channel: String, author: String, text: String, now: Long): Flagged? {
        val channelId = stableId(channel)
        val input = net.polarsystems.scan.MessageInput(
            guildId = channelId, channelId = channelId, messageId = messageIds.getAndIncrement(), authorId = stableId(author),
            content = text, attachmentNames = emptyList(), accountCreatedAt = 0, joinedAt = null, mentionCount = 0,
            roleMentionCount = 0, isEdit = false, priorPunishments = 0,
        )
        val verdict = scanner.scan(input, net.polarsystems.scan.GuildLists(emptySet(), emptySet(), false), now)
        return if (verdict.score >= threshold || (blockAdult && verdict.nsfwLink)) {
            Flagged(verdict.score, verdict.signals.map { it.kind.kindId })
        } else {
            null
        }
    }

    override fun sweep(now: Long) = scanner.sweep(now)

    /** Every `*.txt` in [dir] (at most 64 MiB each); unreadable files are skipped. */
    private fun loadDir(dir: Path): net.polarsystems.scan.ThreatIndex {
        val texts = mutableListOf<String>()
        try {
            Files.list(dir).use { s ->
                for (p in s.toList()) {
                    if (p.extension != "txt") continue
                    if (!p.isRegularFile() || Files.size(p) > MAX_LIST_BYTES) {
                        log.warn("threat list skipped (not a file or too large) path={}", p)
                        continue
                    }
                    try {
                        texts += String(Files.readAllBytes(p), Charsets.UTF_8)
                    } catch (e: java.io.IOException) {
                        log.warn("could not read threat list path={} error={}", p, e.toString())
                    }
                }
            }
        } catch (e: java.io.IOException) {
            log.warn("could not read threat-list directory dir={} error={}", dir, e.toString())
        }
        return net.polarsystems.scan.ThreatIndex.fromTexts(texts)
    }
}
