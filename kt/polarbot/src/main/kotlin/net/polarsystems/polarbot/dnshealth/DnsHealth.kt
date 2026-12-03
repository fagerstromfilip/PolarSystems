package net.polarsystems.polarbot.dnshealth

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.future.await
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.config.DnsHealthConfig
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

// Owner alert for the server's local DNS resolver (`[dns_health]`, off by default; Rust `dns_health.rs`).
// Every `interval_secs` the bot asks the resolver (unbound on 127.0.0.1:5335) over UDP:
// 1. the canary names must resolve (the check fails when *none* does: one site being down is not a DNS fault);
// 2. a correctly signed name must resolve with the AD flag (DNSSEC validation works);
// 3. a deliberately mis-signed name must give SERVFAIL (validation is enforced);
// 4. systemd-resolved must still be using that resolver (`resolvectl status`, readable without root).
// A [Monitor] debounces the results: one alert after `failures_before_alert` failed checks in a row, and one recovery
// message after `successes_before_recovery` good ones. A single blip never alerts and a flapping resolver cannot spam.

private const val TYPE_A = 1
private const val CLASS_IN = 1
private const val TYPE_OPT = 41
internal const val RCODE_SERVFAIL = 2

/** EDNS0 UDP payload size we advertise; also the receive buffer size. */
const val UDP_SIZE = 1232

private fun nameChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'

/** Whether [name] is a plain ASCII host name that fits the DNS wire format. */
fun isValidName(name: String): Boolean {
    val n = name.removeSuffix(".")
    return n.isNotEmpty() && n.toByteArray().size <= 253 &&
        n.split('.').all { label -> label.isNotEmpty() && label.length <= 63 && label.all(::nameChar) }
}

/** What the resolver said about one query. [ad]: the resolver validated the answer with DNSSEC. */
data class Answer(val rcode: Int, val ad: Boolean, val answers: Int) {
    val resolved: Boolean get() = rcode == 0 && answers > 0
}

/** Rust `QueryError`; [text] is its Display. */
sealed class QueryError(val text: String) : Exception(text) {
    data object Timeout : QueryError("no answer within the timeout") {
        private fun readResolve(): Any = Timeout
    }

    class Io(kind: String) : QueryError("socket error: $kind") {
        override fun equals(other: Any?) = other is Io && other.text == text
        override fun hashCode() = text.hashCode()
    }

    data object Malformed : QueryError("malformed answer") {
        private fun readResolve(): Any = Malformed
    }
}

/** An A query with RD, AD and the DNSSEC-OK bit; `null` if [name] is not encodable. */
fun buildQuery(id: Int, name: String): ByteArray? {
    if (!isValidName(name)) return null
    val p = java.io.ByteArrayOutputStream(64)
    fun u16(v: Int) { p.write((v shr 8) and 0xff); p.write(v and 0xff) }
    u16(id)
    u16(0x0120) // RD + AD
    p.write(byteArrayOf(0, 1, 0, 0, 0, 0, 0, 1)) // 1 question, 1 additional (OPT)
    for (label in name.removeSuffix(".").split('.')) {
        p.write(label.length)
        p.write(label.toByteArray())
    }
    p.write(0)
    u16(TYPE_A)
    u16(CLASS_IN)
    // OPT: root name, type, UDP size, ext. rcode/version 0, flags DO, no options.
    p.write(0)
    u16(TYPE_OPT)
    u16(UDP_SIZE)
    p.write(byteArrayOf(0, 0, 0x80.toByte(), 0, 0, 0))
    return p.toByteArray()
}

private fun u16At(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)

/** Reads the header of a response to query [id]; [QueryError.Malformed] for anything else (a mismatching id, not a response). */
fun parseResponse(id: Int, buf: ByteArray, len: Int = buf.size): Answer {
    if (len < 12 || u16At(buf, 0) != id) throw QueryError.Malformed
    val flags = u16At(buf, 2)
    if (flags and 0x8000 == 0) throw QueryError.Malformed
    return Answer(rcode = flags and 0x000F, ad = flags and 0x0020 != 0, answers = u16At(buf, 6))
}

/** The `Current DNS Server:` line of the `Global` section of `resolvectl status`. */
fun parseCurrentServer(status: String): String? {
    for (raw in status.split('\n')) {
        val line = raw.removeSuffix("\r").trim()
        if (line.startsWith("Link ")) return null
        if (line.startsWith("Current DNS Server:")) return line.removePrefix("Current DNS Server:").trim()
    }
    return null
}

/** Something that can ask the resolver (a fake in tests). */
interface Probe {
    /** Throws [QueryError]. */
    suspend fun query(name: String): Answer

    /** The global DNS server systemd-resolved currently uses (`null`: it reports none); throws [ProbeException]. */
    suspend fun currentServer(): String?
}

class ProbeException(message: String) : Exception(message)

/** UDP queries to one resolver with a per-query timeout; `resolvectl status` for the current server. */
class UdpProbe(private val resolver: InetSocketAddress, private val timeoutMs: Long) : Probe {
    private val random = SecureRandom()

    override suspend fun query(name: String): Answer {
        val id = random.nextInt(0x10000)
        val packet = buildQuery(id, name) ?: throw QueryError.Malformed
        return withContext(Dispatchers.IO) { exchange(id, packet) }
    }

    private fun exchange(id: Int, packet: ByteArray): Answer {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        try {
            DatagramSocket().use { socket ->
                socket.connect(resolver)
                socket.send(DatagramPacket(packet, packet.size))
                val buf = ByteArray(UDP_SIZE)
                while (true) {
                    val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                    if (left <= 0) throw QueryError.Timeout
                    socket.soTimeout = left.toInt().coerceAtLeast(1)
                    val reply = DatagramPacket(buf, buf.size)
                    socket.receive(reply)
                    // A stray or spoofed packet with another id is ignored, not an answer.
                    try {
                        return parseResponse(id, buf, reply.length)
                    } catch (_: QueryError.Malformed) {
                    }
                }
            }
        } catch (_: SocketTimeoutException) {
            throw QueryError.Timeout
        } catch (e: java.net.PortUnreachableException) {
            throw QueryError.Io("connection refused")
        } catch (e: IOException) {
            throw QueryError.Io(e.javaClass.simpleName)
        }
    }

    override suspend fun currentServer(): String? = withContext(Dispatchers.IO) {
        val proc = try {
            ProcessBuilder("resolvectl", "status", "--no-pager")
                .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (e: IOException) {
            net.polarsystems.db.SpawnGuard.check(e, "resolvectl")
            throw ProbeException("cannot run resolvectl: not found")
        }
        val out = readAsync { proc.inputStream.readBytes() }
        if (!proc.waitFor(5, TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            throw ProbeException("resolvectl timed out")
        }
        if (proc.exitValue() != 0) throw ProbeException("resolvectl failed")
        parseCurrentServer(String(out.get(), Charsets.UTF_8))
    }

    private fun <T> readAsync(block: () -> T): java.util.concurrent.Future<T> =
        java.util.concurrent.CompletableFuture.supplyAsync(block)
}

/** One thing that is wrong with the resolver; [text] is Rust's Display. */
sealed class Problem(val text: String) {
    /** No canary name got an answer at all (resolver down or unreachable). */
    data object NoAnswer : Problem("the resolver does not answer (down or timing out)")

    /** The resolver answered but no canary resolved (e.g. SERVFAIL). */
    data class ResolveFailed(val why: String) : Problem("no canary name resolves ($why)")

    /** The signed name did not resolve. */
    data class SignedFailed(val why: String) : Problem("the DNSSEC-signed test name fails ($why)")

    /** The signed name resolved without the AD flag: validation is not active. */
    data object NoAuthenticData : Problem("answers lack the AD flag (DNSSEC validation is not active)")

    /** The mis-signed name resolved: validation is not enforced. */
    data object BogusAccepted : Problem("the mis-signed test name resolves (DNSSEC is not enforced)")

    /** systemd-resolved uses another server (the fallback) than the local resolver. */
    data class ResolvedFallback(val server: String) :
        Problem("systemd-resolved is using $server instead of the local resolver (fallback active)")

    /** systemd-resolved reports no current server, or `resolvectl` cannot be read. */
    data class ResolvedUnknown(val why: String) : Problem("cannot tell which server resolved uses ($why)")

    /** The mis-signed name gave neither SERVFAIL nor an answer. */
    data class BogusUnexpected(val why: String) : Problem("the mis-signed test name gave an unexpected result ($why)")

    override fun toString(): String = text
}

private fun describe(r: Result<Answer>): String {
    val a = r.getOrNull() ?: return (r.exceptionOrNull() as? QueryError)?.text ?: "socket error: other"
    return when (a.rcode) {
        0 -> "empty answer"
        RCODE_SERVFAIL -> "SERVFAIL"
        else -> "rcode ${a.rcode}"
    }
}

private suspend fun Probe.ask(name: String): Result<Answer> = try {
    Result.success(query(name))
} catch (e: QueryError) {
    Result.failure(e)
}

/** `127.0.0.1:5335` or `127.0.0.1:5335#name` against the configured resolver. */
internal fun sameServer(reported: String, resolver: String): Boolean = reported.substringBefore('#') == resolver

/**
 * One full check. Empty = healthy. The DNSSEC checks are skipped while the canaries fail (the basic fault is the news)
 * and for names configured as empty.
 */
suspend fun checkOnce(probe: Probe, cfg: DnsHealthConfig): List<Problem> {
    val problems = mutableListOf<Problem>()
    if (cfg.checkResolved) {
        try {
            val s = probe.currentServer()
            when {
                s == null -> problems += Problem.ResolvedUnknown("no current server")
                !sameServer(s, cfg.resolver.toString()) -> problems += Problem.ResolvedFallback(s)
            }
        } catch (e: ProbeException) {
            problems += Problem.ResolvedUnknown(e.message.orEmpty())
        }
    }
    problems += checkResolver(probe, cfg)
    return problems
}

private suspend fun checkResolver(probe: Probe, cfg: DnsHealthConfig): List<Problem> {
    val results = mutableListOf<Result<Answer>>()
    for (name in cfg.canaryNames) {
        val r = probe.ask(name)
        if (r.getOrNull()?.resolved == true) {
            results.clear()
            break
        }
        results += r
    }
    if (results.isNotEmpty()) {
        return listOf(if (results.all { it.isFailure }) Problem.NoAnswer else Problem.ResolveFailed(describe(results[0])))
    }
    val problems = mutableListOf<Problem>()
    if (cfg.dnssecGoodName.isNotEmpty()) {
        val r = probe.ask(cfg.dnssecGoodName)
        val a = r.getOrNull()
        when {
            a != null && a.resolved && a.ad -> {}
            a != null && a.resolved -> problems += Problem.NoAuthenticData
            else -> problems += Problem.SignedFailed(describe(r))
        }
    }
    if (cfg.dnssecBadName.isNotEmpty()) {
        val r = probe.ask(cfg.dnssecBadName)
        val a = r.getOrNull()
        when {
            a != null && a.rcode == RCODE_SERVFAIL -> {}
            a != null && a.resolved -> problems += Problem.BogusAccepted
            else -> problems += Problem.BogusUnexpected(describe(r))
        }
    }
    return problems
}

/** A state change the owner is told about. */
sealed interface Transition {
    data object Alert : Transition
    data class Recovered(val downForMs: Long) : Transition
}

/** Debounce: alert after N failures in a row, recover after M good checks in a row. Times are monotonic milliseconds. */
class Monitor(private val failuresBeforeAlert: Long, private val successesBeforeRecovery: Long) {
    var isAlerting = false
        private set
    private var failures = 0L
    private var successes = 0L
    private var firstFailure: Long? = null

    fun observe(healthy: Boolean, nowMs: Long): Transition? {
        if (healthy) {
            failures = 0
            successes++
            if (isAlerting) {
                if (successes >= successesBeforeRecovery) {
                    isAlerting = false
                    val since = firstFailure ?: nowMs
                    firstFailure = null
                    return Transition.Recovered(maxOf(0L, nowMs - since))
                }
            } else {
                firstFailure = null
            }
            return null
        }
        successes = 0
        failures++
        if (failures == 1L && !isAlerting) firstFailure = nowMs
        if (!isAlerting && failures >= failuresBeforeAlert) {
            isAlerting = true
            return Transition.Alert
        }
        return null
    }
}

fun joinProblems(problems: List<Problem>): String = problems.joinToString("\n") { "- ${it.text}" }

/** Where alerts go: [channel] if set, else a DM to [user]. Throws on failure (retried next tick). */
fun interface DnsNotifier {
    suspend fun send(text: String)
}

/** The check loop (Rust `spawn`): runs in [scope] until it is cancelled. */
fun startDnsHealth(
    scope: CoroutineScope,
    cfg: DnsHealthConfig,
    tr: Translator,
    notifier: DnsNotifier,
    probe: Probe = UdpProbe(InetSocketAddress(cfg.resolver.address, cfg.resolver.port), cfg.timeoutSecs * 1000),
    intervalMs: Long = cfg.intervalSecs * 1000,
    clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
): Job = scope.launch {
    val log = LoggerFactory.getLogger("net.polarsystems.polarbot.dnshealth")
    val monitor = Monitor(cfg.failuresBeforeAlert, cfg.successesBeforeRecovery)
    // A notice that could not be delivered is retried on the next tick.
    var unsent: String? = null
    var lastProblems: List<Problem> = emptyList()
    val resolver = cfg.resolver.toString()
    log.info("DNS health check started resolver={} interval_secs={}", resolver, cfg.intervalSecs)
    while (isActive) {
        // The whole check is bounded, so a hung probe never stops the loop.
        val problems = withTimeoutOrNull(maxOf(intervalMs, 30_000)) { checkOnce(probe, cfg) }
            ?: listOf(Problem.NoAnswer)
        if (problems != lastProblems) {
            if (problems.isEmpty()) log.info("DNS health check passes") else log.warn("DNS health check fails problems={}", joinProblems(problems))
        }
        val transition = monitor.observe(problems.isEmpty(), clockMs())
        lastProblems = problems
        val text = when (transition) {
            Transition.Alert -> tr.t(
                Locale.EN,
                "dns-alert-down",
                mapOf("resolver" to resolver, "checks" to cfg.failuresBeforeAlert, "problems" to joinProblems(lastProblems)),
            )
            is Transition.Recovered -> tr.t(
                Locale.EN,
                "dns-alert-recovered",
                mapOf("resolver" to resolver, "minutes" to transition.downForMs / 60_000),
            )
            null -> null
        }
        if (text != null) unsent = text
        unsent?.let {
            try {
                notifier.send(it)
                unsent = null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.warn("could not deliver the DNS alert; retrying error={}", e.toString())
            }
        }
        delay(intervalMs)
    }
}

/**
 * Posts to `notify_channel_id`, else DMs `notify_user_id`, else DMs the application owner (the team owner for a team
 * application). Mentions never ping.
 */
class JdaDnsNotifier(private val jda: net.dv8tion.jda.api.JDA, private val cfg: DnsHealthConfig) : DnsNotifier {
    override suspend fun send(text: String) {
        val embed = net.dv8tion.jda.api.EmbedBuilder().setTitle("DNS health").setColor(0xE67E22)
            .setDescription(text.take(4000)).setTimestamp(java.time.Instant.now()).build()
        val channel = cfg.notifyChannelId
        val action = if (channel != null) {
            val ch = jda.getChannelById(net.dv8tion.jda.api.entities.channel.middleman.MessageChannel::class.java, channel)
                ?: throw IllegalStateException("dns_health.notify_channel_id is not a channel the bot can see")
            ch.sendMessageEmbeds(embed)
        } else {
            val user = cfg.notifyUserId ?: run {
                val info = jda.retrieveApplicationInfo().submit().await()
                info.team?.ownerIdLong ?: info.owner.idLong
            }
            jda.openPrivateChannelById(user).submit().await().sendMessageEmbeds(embed)
        }
        action.setAllowedMentions(emptyList()).submit().await()
    }
}
