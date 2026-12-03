package net.polarsystems.polarbot.link

import kotlinx.coroutines.CompletableDeferred
import net.polarsystems.proto.Capability
import net.polarsystems.proto.LINK_CODE_LEN
import net.polarsystems.proto.LINK_CODE_SECS
import net.polarsystems.proto.linkCodeAlphabet
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** What a Discord Admin's `/link polarmanager code:` hands to the waiting manager connection. [notify] edits the Admin's reply later. */
class Offer(val guildId: Long, val guildName: String, val userId: Long, val notify: suspend (String) -> Unit)

class Pending(val code: String, val managerName: String, val grant: List<Capability>, val expiresAt: Long) {
    val offer = CompletableDeferred<Offer>()
}

sealed interface Redeem {
    data class Ok(val managerName: String, val grant: List<Capability>) : Redeem
    data object Invalid : Redeem
    data object TooMany : Redeem
}

/** What a manager owner may grant the bot at all. `ranks` and `link_confirm` are what let game accounts link and the Discord staff ranks reach the games; the ranks sent are only those of the guild member's real roles. */
val GRANTABLE = setOf(Capability.CHAT, Capability.SERVER_READ, Capability.SERVER_CONTROL, Capability.LINK_CONFIRM, Capability.RANKS, Capability.CONSOLE, Capability.MODERATE, Capability.SERVER_CREATE)

const val MAX_PENDING = 50
const val MAX_FAILURES = 5
private const val FAILURE_WINDOW_SECS = 600L

/**
 * The pairing codes in flight, in memory only (a restart ends them). A code is 60 random bits, valid [LINK_CODE_SECS] seconds, single use;
 * at most [MAX_PENDING] at once, and a guild gets [MAX_FAILURES] wrong tries per 10 minutes (after that even the right code is refused).
 */
class Pairings(private val clock: () -> Long = { System.currentTimeMillis() / 1000 }, private val random: SecureRandom = SecureRandom()) {
    private val pending = ConcurrentHashMap<String, Pending>()
    private val failures = ConcurrentHashMap<Long, ArrayDeque<Long>>()

    /** A new pending pairing for [managerName] granting [grant] (clamped to [GRANTABLE]); `null` when too many are waiting. */
    fun begin(managerName: String, grant: List<Capability>): Pending? {
        val now = clock()
        pending.values.removeIf { it.expiresAt <= now }
        if (pending.size >= MAX_PENDING) return null
        val alphabet = linkCodeAlphabet()
        while (true) {
            val code = String(CharArray(LINK_CODE_LEN) { alphabet[random.nextInt(alphabet.length)] })
            val p = Pending(code, managerName, grant.filter { it in GRANTABLE }, now + LINK_CODE_SECS)
            if (pending.putIfAbsent(code, p) == null) return p
        }
    }

    fun cancel(p: Pending) { pending.remove(p.code, p) }

    /** Redeems [raw] (dashes, spaces and case ignored) for [guildId]: the code is spent whether or not the owner then confirms. */
    fun redeem(guildId: Long, guildName: String, userId: Long, raw: String, notify: suspend (String) -> Unit): Redeem {
        val now = clock()
        val q = failures.computeIfAbsent(guildId) { ArrayDeque() }
        synchronized(q) {
            while (q.isNotEmpty() && now - q.first() > FAILURE_WINDOW_SECS) q.removeFirst()
            if (q.size >= MAX_FAILURES) return Redeem.TooMany
        }
        val p = pending.remove(raw.uppercase().filter { it != '-' && !it.isWhitespace() })?.takeIf { it.expiresAt > now }
        if (p == null || !p.offer.complete(Offer(guildId, guildName, userId, notify))) {
            synchronized(q) { q.addLast(now) }
            return Redeem.Invalid
        }
        return Redeem.Ok(p.managerName, p.grant)
    }
}
