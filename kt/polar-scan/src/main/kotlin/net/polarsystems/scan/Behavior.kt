package net.polarsystems.scan

import com.ibm.icu.text.Normalizer2
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Per-user behaviour tracking: hacked-account bursts and floods. Port of `behavior.rs`. */
data class BehaviorConfig(
    /** Burst window in seconds. */
    val windowSecs: Long = 120,
    /** Distinct channels the same content must appear in. */
    val burstMinChannels: Int = 3,
    /** Messages within [floodWindowSecs] that count as a flood. */
    val floodCount: Int = 8,
    val floodWindowSecs: Long = 10,
    /** Most users tracked at once (memory bound). */
    val maxUsers: Int = 100_000,
)

/** Entries kept per user. */
internal const val RING_CAPACITY = 32

/** Simhash Hamming distance at or below which two messages are the same content. */
internal const val MATCH_DISTANCE = 3

private const val SHARDS = 16

/** Character shingle length for the simhash. */
private const val SHINGLE = 4

private const val BURST_WEIGHT = 5.0f
private const val FLOOD_WEIGHT = 1.5f

private class Entry(val ts: Long, val channelId: Long, val messageId: Long, var fp: Long, var hasLink: Boolean)

private class UserRing {
    val entries = ArrayDeque<Entry>()
    var lastSeen: Long = 0
}

/** Users are keyed by `(guildId, authorId)`, so the same account in two guilds is tracked separately. */
private data class Key(val guildId: Long, val authorId: Long)

private class Shard(val cap: Int) {
    val lock = ReentrantLock()
    val users = HashMap<Key, UserRing>()
}

/**
 * What the tracker currently holds about one user, from [BehaviorTracker.snapshot].
 * Only counts: no content, channel or message ids.
 */
data class BehaviorSnapshot(
    /** Messages still within the tracking horizon (the longer of the burst and flood windows). */
    val recentMessages: Int,
    /** Messages within the flood window. */
    val floodWindowMessages: Int,
    /** [floodWindowMessages] reaches the flood count. */
    val flooding: Boolean,
    /** Most distinct channels one link message was repeated in within the burst window. */
    val burstChannels: Int,
    /** [burstChannels] reaches the hacked-account burst threshold. */
    val burst: Boolean,
    /** Unix seconds of the newest tracked message. */
    val lastSeen: Long,
)

/**
 * Thread-safe: 16 lock shards, each a map of users to a ring of at most 32 entries. At most
 * `max(maxUsers, 16)` users are held. No lock is held longer than one call; the clock is the
 * caller's `now`.
 */
class BehaviorTracker(val config: BehaviorConfig = BehaviorConfig()) {
    private val shards: Array<Shard>

    init {
        val base = config.maxUsers / SHARDS
        val extra = config.maxUsers % SHARDS
        shards = Array(SHARDS) { i -> Shard(maxOf(base + if (i < extra) 1 else 0, 1)) }
    }

    /** How long entries are kept: the longer of the burst and flood windows. */
    private fun horizon(): Long = maxOf(config.windowSecs, config.floodWindowSecs, 0L)

    private fun shard(key: Key): Shard {
        val h = mix64(key.guildId xor java.lang.Long.rotateLeft(key.authorId, 32))
        return shards[(h and (SHARDS - 1).toLong()).toInt()]
    }

    /**
     * Records the message; returns burst/flood signals and the burst's messages.
     *
     * A message whose `messageId` is already tracked (an edit, or a replayed event) replaces its entry
     * instead of adding one, and never raises a flood signal.
     */
    fun observe(input: MessageInput, hasLink: Boolean, now: Long): Pair<List<Signal>, HackedBurst?> {
        val key = Key(input.guildId, input.authorId)
        val fp = fingerprint(input.content, input.attachmentNames)
        val cutoff = saturatingSub(now, horizon())
        val shard = shard(key)
        shard.lock.withLock {
            val users = shard.users
            if (!users.containsKey(key) && users.size >= shard.cap) evict(users, shard.cap, cutoff)
            val ring = users.getOrPut(key) { UserRing() }
            ring.entries.removeAll { it.ts < cutoff }
            ring.lastSeen = maxOf(ring.lastSeen, now)

            val existing = ring.entries.firstOrNull { it.messageId == input.messageId }
            val replaced = if (existing != null) {
                existing.fp = fp
                existing.hasLink = hasLink
                true
            } else {
                if (ring.entries.size >= RING_CAPACITY) ring.entries.removeFirst()
                ring.entries.addLast(Entry(now, input.channelId, input.messageId, fp, hasLink))
                false
            }

            val signals = ArrayList<Signal>()

            val floodCutoff = saturatingSub(now, config.floodWindowSecs)
            val recent = ring.entries.count { it.ts >= floodCutoff }
            if (!replaced && config.floodCount > 0 && recent >= config.floodCount) {
                signals += Signal(
                    SignalKind.Flood, FLOOD_WEIGHT,
                    Reason("scan-reason-flood", listOf("count" to recent.toString(), "seconds" to config.floodWindowSecs.toString())),
                )
            }

            var burst: HackedBurst? = null
            if (hasLink) {
                val burstCutoff = saturatingSub(now, config.windowSecs)
                val matches = ring.entries
                    .filter { it.hasLink && it.ts >= burstCutoff && hamming(it.fp, fp) <= MATCH_DISTANCE }
                    .map { it.channelId to it.messageId }
                val channels = matches.mapTo(HashSet()) { it.first }.size
                if (channels >= maxOf(config.burstMinChannels, 1)) {
                    signals += Signal(
                        SignalKind.HackedAccountBurst, BURST_WEIGHT,
                        Reason(
                            "scan-reason-hacked-burst",
                            listOf("channels" to channels.toString(), "seconds" to config.windowSecs.toString()),
                        ),
                    )
                    burst = HackedBurst(matches)
                }
            }
            return signals to burst
        }
    }

    /**
     * A read-only view of the user's tracked messages at [now] (entries past the horizon are ignored, not
     * removed); null when none are tracked. Takes one shard lock and changes nothing.
     */
    fun snapshot(guildId: Long, authorId: Long, now: Long): BehaviorSnapshot? {
        val key = Key(guildId, authorId)
        val cutoff = saturatingSub(now, horizon())
        val shard = shard(key)
        shard.lock.withLock {
            val ring = shard.users[key] ?: return null
            val live = ring.entries.filter { it.ts >= cutoff }
            if (live.isEmpty()) return null
            val floodCutoff = saturatingSub(now, config.floodWindowSecs)
            val floodWindowMessages = live.count { it.ts >= floodCutoff }
            val burstCutoff = saturatingSub(now, config.windowSecs)
            val links = live.filter { it.hasLink && it.ts >= burstCutoff }
            val burstChannels = links.maxOfOrNull { a ->
                links.filter { b -> hamming(a.fp, b.fp) <= MATCH_DISTANCE }.mapTo(HashSet()) { it.channelId }.size
            } ?: 0
            return BehaviorSnapshot(
                recentMessages = live.size,
                floodWindowMessages = floodWindowMessages,
                flooding = config.floodCount > 0 && floodWindowMessages >= config.floodCount,
                burstChannels = burstChannels,
                burst = burstChannels >= maxOf(config.burstMinChannels, 1),
                lastSeen = live.maxOf { it.ts },
            )
        }
    }

    /** Drops entries older than the window. */
    fun sweep(now: Long) {
        val cutoff = saturatingSub(now, horizon())
        for (shard in shards) shard.lock.withLock { prune(shard.users, cutoff) }
    }

    /** Users currently tracked. */
    fun len(): Int = shards.sumOf { s -> s.lock.withLock { s.users.size } }

    fun isEmpty(): Boolean = len() == 0

    internal fun maxRingLen(): Int = shards.maxOf { s -> s.lock.withLock { s.users.values.maxOfOrNull { it.entries.size } ?: 0 } }
}

private fun prune(users: HashMap<Key, UserRing>, cutoff: Long) {
    val it = users.values.iterator()
    while (it.hasNext()) {
        val r = it.next()
        r.entries.removeAll { e -> e.ts < cutoff }
        if (r.entries.isEmpty()) it.remove()
    }
}

/** Makes room for one new user: drops stale users first, then the least recently seen. */
private fun evict(users: HashMap<Key, UserRing>, cap: Int, cutoff: Long) {
    prune(users, cutoff)
    while (users.size >= cap) {
        val oldest = users.entries.minByOrNull { it.value.lastSeen }?.key ?: break
        users.remove(oldest)
    }
}

private val nfkc: Normalizer2 = Normalizer2.getNFKCInstance()

/** Growable code point buffer that applies the fingerprint normalization as characters arrive. */
private class NormBuf(capacity: Int) {
    var buf = IntArray(capacity + 1)
    var n = 0
    private var space = true

    fun push(cp: Int) {
        if (isInvisible(cp)) return
        if (isRustAlphanumeric(cp)) {
            add(cp)
            space = false
        } else if (!space) {
            add(' '.code)
            space = true
        }
    }

    private fun add(cp: Int) {
        if (n == buf.size) buf = buf.copyOf(buf.size * 2)
        buf[n++] = cp
    }

    fun finish(): Int {
        if (n > 0 && buf[n - 1] == ' '.code) n--
        return n
    }
}

/**
 * Private normalization (not `normalizeText`): NFKC, lowercase, zero-width and format characters removed,
 * everything that is not a letter or digit turned into a single space. Code points.
 */
private fun normalizeCodePoints(content: String): NormBuf {
    val out = NormBuf(content.length)
    if (content.all { it.code < 0x80 }) {
        for (c in content) out.push(if (c in 'A'..'Z') c.code + 32 else c.code)
    } else {
        val s = nfkc.normalize(content)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            if (cp < 0x80) {
                out.push(if (cp in 'A'.code..'Z'.code) cp + 32 else cp)
            } else {
                val lower = String(Character.toChars(cp)).lowercase(java.util.Locale.ROOT)
                var j = 0
                while (j < lower.length) {
                    val l = lower.codePointAt(j)
                    j += Character.charCount(l)
                    out.push(l)
                }
            }
        }
    }
    out.finish()
    return out
}

private fun isInvisible(c: Int): Boolean = when (c) {
    0x00AD, 0x034F, 0x061C, 0x115F, 0x1160, 0x17B4, 0x17B5,
    in 0x180B..0x180F, in 0x200B..0x200F, in 0x202A..0x202E, in 0x2060..0x206F,
    0x3164, in 0xFE00..0xFE0F, 0xFEFF, 0xFFA0,
    -> true
    else -> false
}

/** Rust `Vec<String>::sort_unstable`: byte order of UTF-8, i.e. code point order. */
private val codePointOrder = Comparator<String> { a, b ->
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val x = a.codePointAt(i)
        val y = b.codePointAt(j)
        if (x != y) return@Comparator x.compareTo(y)
        i += Character.charCount(x)
        j += Character.charCount(y)
    }
    (a.length - i).compareTo(b.length - j)
}

/** 64-bit simhash over character shingles of the normalized text plus the sorted, lowercased attachment names. */
internal fun fingerprint(content: String, attachmentNames: List<String>): Long {
    val votes = BitVotes()

    val norm = normalizeCodePoints(content)
    val chars = norm.buf
    val len = norm.n
    if (len in 1 until SHINGLE) {
        votes.add(hashChars(0, chars, 0, len))
    } else {
        for (start in 0..len - SHINGLE) votes.add(hashChars(0, chars, start, SHINGLE))
    }

    val names = attachmentNames.map { it.lowercase(java.util.Locale.ROOT) }.sortedWith(codePointOrder)
    for (name in names) {
        // Attachments weigh as much as a short sentence so that a different file set changes the fingerprint.
        val cps = name.codePoints().toArray()
        val h = hashChars(1, cps, 0, cps.size)
        for (k in 0 until SHINGLE) votes.add(mix64(h xor k.toLong()))
    }
    return votes.majority()
}

private const val VOTE_PLANES = 32

/**
 * The simhash vote: for each of the 64 bit positions, how many added hashes have a 1 there. The result has bit
 * `i` set when more hashes had a 1 than a 0 at `i`. Bit-sliced: plane `p` holds bit `p` of all 64 counters.
 */
internal class BitVotes {
    private val planes = LongArray(VOTE_PLANES)
    private var total = 0L

    fun add(h: Long) {
        total++
        var carry = h
        var p = 0
        while (carry != 0L && p < VOTE_PLANES) {
            val next = planes[p] and carry
            planes[p] = planes[p] xor carry
            carry = next
            p++
        }
    }

    fun majority(): Long {
        var fp = 0L
        for (i in 0 until 64) {
            var ones = 0L
            for (p in planes.indices) ones = ones or (((planes[p] ushr i) and 1L) shl p)
            if (2 * ones > total) fp = fp or (1L shl i)
        }
        return fp
    }
}

private const val FNV_OFFSET = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
private const val FNV_PRIME = 0x100000001b3L

/** FNV-1a over the code points (little-endian bytes of each scalar value) with a domain tag, finished with [mix64]. */
internal fun hashChars(tag: Long, chars: IntArray, from: Int, count: Int): Long {
    var h = FNV_OFFSET xor tag
    for (idx in from until from + count) {
        var v = chars[idx]
        for (k in 0 until 4) {
            h = h xor (v and 0xff).toLong()
            h *= FNV_PRIME
            v = v ushr 8
        }
    }
    return mix64(h)
}

/** The splitmix64 finalizer. */
internal fun mix64(xIn: Long): Long {
    var x = xIn
    x = x xor (x ushr 30)
    x *= -0x40a7b892e31b1a47L // 0xbf58476d1ce4e5b9
    x = x xor (x ushr 27)
    x *= -0x6b2fb644ecceee15L // 0x94d049bb133111eb
    return x xor (x ushr 31)
}

internal fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
