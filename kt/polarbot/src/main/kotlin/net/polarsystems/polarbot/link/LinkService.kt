package net.polarsystems.polarbot.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.polarbot.db.ManagerLink
import net.polarsystems.polarbot.db.ManagerLinksRepo
import net.polarsystems.polarbot.db.sha256Hex
import net.polarsystems.polarbot.game.GameService
import net.polarsystems.polarbot.game.ManagerClient
import net.polarsystems.polarbot.game.ManagerConnector
import net.polarsystems.polarbot.game.ManagerSocket
import net.polarsystems.proto.LINK_CODE_SECS
import net.polarsystems.proto.LinkFrame
import net.polarsystems.proto.LinkFrameException
import net.polarsystems.proto.decodeLinkFrame
import net.polarsystems.proto.encode
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** One accepted WebSocket, text frames only; `receive` is `null` when the peer is gone (or [timeoutMs] passed). */
interface LinkSocket {
    suspend fun receive(timeoutMs: Long? = null): String?
    suspend fun send(text: String)
    suspend fun close()
}

private const val FIRST_FRAME_MS = 10_000L
private const val AUTH_FAIL_DELAY_MS = 1_000L

/**
 * A [ManagerConnector] for a socket the manager opened: it hands out the accepted socket and takes the frames the pump feeds in. Frames
 * that arrive before the client has connected (the manager's `welcome` follows `link_welcome` at once) are kept, not dropped.
 */
private class AcceptedConnector(private val sock: LinkSocket, private val scope: CoroutineScope) : ManagerConnector {
    private var handler: ((String) -> Unit)? = null
    private var closer: (() -> Unit)? = null
    private val early = ArrayList<String>()

    fun feed(text: String) = synchronized(this) { handler?.invoke(text) ?: run { early += text } }
    fun ended() = closer?.invoke()

    override suspend fun connect(url: String, onText: (String) -> Unit, onClose: () -> Unit): ManagerSocket {
        synchronized(this) {
            handler = onText
            closer = onClose
            early.forEach(onText)
            early.clear()
        }
        return object : ManagerSocket {
            override suspend fun send(text: String) = sock.send(text)
            override fun close() { scope.launch { sock.close() } }
        }
    }
}

/**
 * The bot's side of `/v1/manager`: pairing (a manager owner starts it, a guild Admin redeems the code, the owner confirms the guild) and
 * linked sessions (the manager dials in with `link_id` + token, then the ordinary game protocol runs over the same socket). The code is
 * verified here only. A paired manager gets exactly the capabilities its owner granted (its side enforces them) and serves one guild.
 */
class LinkService(
    private val repo: ManagerLinksRepo,
    val pairings: Pairings,
    private val game: GameService,
    private val scope: CoroutineScope,
    private val guildExists: (Long) -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
    private val random: SecureRandom = SecureRandom(),
) {
    private val log = LoggerFactory.getLogger(LinkService::class.java)
    private class Active(val linkId: String, val sock: LinkSocket)
    private val active = ConcurrentHashMap<Long, Active>()

    suspend fun handle(sock: LinkSocket) {
        val first = try {
            sock.receive(FIRST_FRAME_MS)?.let(::decodeLinkFrame)
        } catch (e: LinkFrameException) {
            null
        } ?: return sock.close()
        when (first) {
            is LinkFrame.PairBegin -> pair(sock, first)
            is LinkFrame.LinkHello -> session(sock, first)
            else -> sock.close()
        }
    }

    private suspend fun pair(sock: LinkSocket, begin: LinkFrame.PairBegin) {
        val p = pairings.begin(begin.managerName, begin.grant)
        if (p == null) {
            sock.send(LinkFrame.PairError("too many pairings are in progress; try again in a few minutes").encode())
            return sock.close()
        }
        // While the code waits nothing is expected from the manager: a frame or a close means it is gone (Ctrl-C), and then the code dies too.
        val watcher = scope.launch { sock.receive(); p.offer.cancel(); pairings.cancel(p) }
        try {
            sock.send(LinkFrame.PairCode(p.code, LINK_CODE_SECS).encode())
            val offer = withTimeoutOrNull((p.expiresAt - clock()).coerceAtLeast(1) * 1000) { runCatching { p.offer.await() }.getOrNull() }
            watcher.cancel()
            if (offer == null) {
                sock.send(LinkFrame.PairError("the code expired").encode())
                return
            }
            suspend fun tell(text: String) { runCatching { offer.notify(text) } }
            val sent = runCatching { sock.send(LinkFrame.PairOffer(offer.guildId.toString(), offer.guildName, offer.userId.toString()).encode()) }
            if (sent.isFailure) return tell("The manager `${p.managerName}` is gone: nothing was linked. Start again with `polarmanager link bot`.")
            val reply = try { sock.receive(LINK_CODE_SECS * 1000)?.let(::decodeLinkFrame) } catch (e: LinkFrameException) { null }
            if (reply !is LinkFrame.PairAccept) {
                log.info("audit pairing declined guild={} manager={}", offer.guildId, p.managerName)
                return tell("The owner of `${p.managerName}` did not confirm: nothing was linked.")
            }
            val link = ManagerLink(randomHex(8), offer.guildId, p.managerName, sha256Hex(reply.token), p.grant.map { it.wire }, offer.userId, clock())
            if (!repo.add(link)) {
                sock.send(LinkFrame.PairError("this Discord server already has a linked manager").encode())
                return tell("This server already has a linked manager: `/server unlink` first.")
            }
            runCatching { sock.send(LinkFrame.PairDone(link.linkId).encode()) }
            log.info("audit pairing done guild={} manager={} link={} by={} caps={}", link.guild, link.managerName, link.linkId, link.createdBy, link.caps)
            tell("Linked `${p.managerName}` (it may use: ${link.caps.joinToString(", ").ifEmpty { "nothing" }}). `/server setup` creates the channels.")
        } finally {
            watcher.cancel()
            pairings.cancel(p)
            sock.close()
        }
    }

    private suspend fun session(sock: LinkSocket, hello: LinkFrame.LinkHello) {
        val link = repo.get(hello.linkId)
        val ok = link != null && MessageDigest.isEqual(sha256Hex(hello.token).toByteArray(), link.tokenSha256.toByteArray())
        if (link == null || !ok) {
            log.warn("audit link refused link={}", hello.linkId.take(16))
            delay(AUTH_FAIL_DELAY_MS)
            sock.send(LinkFrame.LinkDenied.encode())
            return sock.close()
        }
        // The guild cache may not be ready yet (just after a restart): close without a denial, the manager retries. `link_denied`
        // means "I don't know this link" and makes the manager delete it.
        if (!guildExists(link.guild)) return sock.close()
        sock.send(LinkFrame.LinkWelcome(link.guild.toString()).encode())
        repo.touch(link.linkId, clock())
        val connector = AcceptedConnector(sock, scope)
        var clientRef: ManagerClient? = null
        fun current() = clientRef?.let { game.isCurrent(link.guild, it) } == true
        val client = ManagerClient(
            "", "link-${link.linkId}", "", { game.onEvent(it, link.guild) }, { game.onConnected(link.guild) }, { if (current()) game.onDisconnected(link.guild) },
            connector, sendHello = false, once = true,
        )
        clientRef = client
        val mine = Active(link.linkId, sock)
        active.put(link.guild, mine)?.let { runCatching { it.sock.close() } } // a newer connection replaces the older
        game.attach(link.guild, client)
        // `/server unlink` may have run between the check above and now: then this session must not stay.
        if (repo.get(link.linkId) == null) {
            active.remove(link.guild, mine)
            game.detach(link.guild, client)
            return sock.close()
        }
        log.info("audit link up guild={} manager={} link={}", link.guild, link.managerName, link.linkId)
        val job = client.start(scope)
        job.invokeOnCompletion { scope.launch { sock.close() } } // the client gave up (no welcome, ...): the link is not up, so don't pretend
        try {
            while (true) {
                val text = sock.receive() ?: break
                if (text.startsWith("{\"t\":")) {
                    if (runCatching { decodeLinkFrame(text) }.getOrNull() == LinkFrame.LinkRevoked) {
                        repo.delete(link.linkId)
                        log.info("audit link revoked by the manager guild={} link={}", link.guild, link.linkId)
                        break
                    }
                } else connector.feed(text)
            }
        } finally {
            val wasCurrent = current()
            connector.ended()
            job.cancel()
            active.remove(link.guild, mine)
            game.detach(link.guild, client)
            sock.close()
            log.info("audit link down guild={} link={} current={}", link.guild, link.linkId, wasCurrent)
        }
    }

    fun linked(guild: Long): Boolean = repo.forGuild(guild) != null

    /** `/server unlink`: forgets the link of [guild] and tells a connected manager. Returns the manager's name, `null` when there was none. */
    suspend fun unlink(guild: Long, by: Long): String? {
        val link = repo.forGuild(guild) ?: return null
        repo.delete(link.linkId)
        active.remove(guild)?.let { runCatching { it.sock.send(LinkFrame.LinkRevoked.encode()); it.sock.close() } }
        log.info("audit link removed by the Discord side guild={} link={} by={}", guild, link.linkId, by)
        return link.managerName
    }

    private fun randomHex(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }
}
