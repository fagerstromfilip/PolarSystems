package net.polarsystems.manager.link

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.polarsystems.manager.app.now
import net.polarsystems.manager.auth.ClientInfo
import net.polarsystems.manager.hub.Hub
import net.polarsystems.manager.ws.wsSession
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.LINK_CODE_SECS
import net.polarsystems.proto.LinkFrame
import net.polarsystems.proto.LinkFrameException
import net.polarsystems.proto.MAX_FRAME_BYTES
import net.polarsystems.proto.Origin
import net.polarsystems.proto.decodeLinkFrame
import net.polarsystems.proto.encode
import org.slf4j.LoggerFactory
import java.net.URI
import java.security.SecureRandom

const val DEFAULT_BOT_URL = "wss://bot.polarsystems.net/v1/manager"

/** What a paired bot may be granted at all (the bot clamps again). `console` and `moderate` only when the owner says so explicitly (`moderate` also lets the bot issue bans and kicks in the games). */
val DEFAULT_GRANT = listOf(Capability.CHAT, Capability.SERVER_READ, Capability.SERVER_CONTROL, Capability.LINK_CONFIRM, Capability.RANKS)
val GRANTABLE = DEFAULT_GRANT + Capability.CONSOLE + Capability.MODERATE + Capability.SERVER_CREATE

/** The default of polarmanager before 0.8.0 (no game-account linking, no ranks): a link that holds all of it and nothing of the new two is topped up when it connects. */
private val OLD_DEFAULT = listOf(Capability.CHAT, Capability.SERVER_READ, Capability.SERVER_CONTROL)
fun upgradedCaps(caps: List<Capability>): List<Capability> =
    if (OLD_DEFAULT.all { it in caps } && Capability.LINK_CONFIRM !in caps && Capability.RANKS !in caps) caps + Capability.LINK_CONFIRM + Capability.RANKS else caps

class PairingFailed(message: String) : Exception(message)

/** The token travels to the bot: TLS, or loopback for a bot on this machine. */
fun checkBotUrl(url: String): String {
    val uri = try { URI(url) } catch (_: Exception) { throw PairingFailed("not a valid URL: $url") }
    val local = uri.host in setOf("127.0.0.1", "localhost", "[::1]")
    if (uri.host == null || !(uri.scheme == "wss" || (uri.scheme == "ws" && local))) throw PairingFailed("the bot's address must be wss:// (or ws:// to this machine)")
    return url
}

fun newHttpClient(): HttpClient = HttpClient(CIO) { install(WebSockets) { maxFrameSize = MAX_FRAME_BYTES.toLong() } }

private suspend fun DefaultClientWebSocketSession.recv(timeoutMs: Long): LinkFrame? = withTimeoutOrNull(timeoutMs) {
    while (true) {
        val f = try { incoming.receive() } catch (_: ClosedReceiveChannelException) { return@withTimeoutOrNull null }
        if (f is Frame.Text) return@withTimeoutOrNull try { decodeLinkFrame(f.readText()) } catch (_: LinkFrameException) { null }
        if (f is Frame.Close) return@withTimeoutOrNull null
    }
    @Suppress("UNREACHABLE_CODE") null
}

private suspend fun DefaultClientWebSocketSession.sendFrame(f: LinkFrame) = send(Frame.Text(f.encode()))

/**
 * `polarmanager link bot`: asks the bot for a code, shows it ([show]), waits for a guild Admin to redeem it, then lets the owner confirm the
 * guild ([confirm]) and hands the bot a fresh token. Returns the link to store; throws [PairingFailed] with something to tell the owner.
 */
suspend fun pair(
    http: HttpClient, botUrl: String, managerName: String, grant: List<Capability>, show: (String) -> Unit, confirm: (LinkFrame.PairOffer) -> Boolean,
    existingIds: Set<String> = emptySet(), random: SecureRandom = SecureRandom(),
): StoredLink {
    checkBotUrl(botUrl)
    var result: StoredLink? = null
    try {
        http.webSocket(botUrl) {
            sendFrame(LinkFrame.PairBegin(managerName, grant, "polarmanager"))
            val first = recv(10_000)
            if (first is LinkFrame.PairError) throw PairingFailed(first.reason)
            val code = first as? LinkFrame.PairCode ?: throw PairingFailed("the bot did not answer; try again in a few minutes")
            show(code.code)
            val offer = when (val f = recv((code.expiresSecs + 5) * 1000)) {
                is LinkFrame.PairOffer -> f
                is LinkFrame.PairError -> throw PairingFailed(f.reason)
                else -> throw PairingFailed("nobody redeemed the code in time")
            }
            if (!confirm(offer)) {
                sendFrame(LinkFrame.PairReject)
                throw PairingFailed("declined: nothing was linked")
            }
            val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            sendFrame(LinkFrame.PairAccept(token))
            val done = when (val f = recv(15_000)) {
                is LinkFrame.PairDone -> f
                is LinkFrame.PairError -> throw PairingFailed(f.reason)
                else -> throw PairingFailed("the bot did not confirm; nothing was linked")
            }
            if (done.linkId in existingIds) throw PairingFailed("the bot offered a link id that is already in use; nothing was linked")
            result = StoredLink(done.linkId, botUrl, offer.guildId, offer.guildName, managerName, grant, token)
            close()
        }
    } catch (e: PairingFailed) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw PairingFailed("could not reach the bot at $botUrl (${e.javaClass.simpleName})")
    }
    return result ?: throw PairingFailed("the pairing did not finish")
}

/**
 * Keeps one outgoing connection per stored link (listing [store] every [pollMs]): behind NAT the manager dials, the bot never
 * connects in. A link whose bot says `link_denied` (unlinked on the Discord side) is deleted here too; a link removed from [store]
 * (`polarmanager unlink`) is told to the bot and closed.
 */
class LinkDialer(
    private val store: LinkStore, private val hub: Hub, private val http: HttpClient, private val scope: CoroutineScope, private val pollMs: Long = 10_000,
    private val backoffMaxMs: Long = 30_000,
) {
    private val log = LoggerFactory.getLogger(LinkDialer::class.java)
    private class Live { lateinit var job: Job; @Volatile var session: DefaultClientWebSocketSession? = null }
    private val live = HashMap<String, Live>()

    fun start(): Job = scope.launch {
        while (isActive) {
            val links = store.list().associateBy { it.linkId }
            // Ranks of a link that is gone (unlinked by the CLI, revoked or denied) go, and the games hear it; also catches an unlink made while we were down.
            runCatching { for (src in hub.store.rankSources("link-")) if (src.removePrefix("link-") !in links) hub.dropRanks(src) }
            for ((id, l) in live.toMap()) if (id !in links) {
                runCatching { l.session?.sendFrame(LinkFrame.LinkRevoked); l.session?.close() }
                l.job.cancel()
                live.remove(id)
            }
            for ((id0, link0) in links) if (live[id0]?.job?.isActive != true) {
                // A pre-0.8.0 default link is topped up once and the file says so (`polarmanager links` shows what it may do).
                val up = upgradedCaps(link0.caps)
                val link = if (up != link0.caps) link0.copy(caps = up).also { store.add(it); audit(it, "link_caps_upgraded", "added link_confirm,ranks to the default grant") } else link0
                live[id0] = Live().also { it.job = dial(link, it) }
            }
            delay(pollMs)
        }
    }

    private fun dial(link: StoredLink, holder: Live): Job = scope.launch {
        var wait = 1_000L
        while (isActive) {
            var stop = false
            try {
                http.webSocket(link.botUrl) {
                    sendFrame(LinkFrame.LinkHello(link.linkId, link.token))
                    when (recv(10_000)) {
                        is LinkFrame.LinkWelcome -> {
                            wait = 1_000L
                            holder.session = this
                            audit(link, "link_up", "")
                            log.info("linked bot connected link={} guild={}", link.linkId, link.guildId)
                            val info = ClientInfo(ClientName("link-${link.linkId}"), ClientKind.BOT, link.caps, null, 20, 60)
                            wsSession(this, hub, "link:${link.linkId}", info) { raw ->
                                // The bot unlinked on its side (`/server unlink`): forget the link here too.
                                (runCatching { decodeLinkFrame(raw) }.getOrNull() == LinkFrame.LinkRevoked).also { revoked ->
                                    if (revoked) {
                                        store.remove(link.linkId)
                                        audit(link, "link_removed", "unlinked from Discord")
                                        log.info("the bot unlinked; removed the link link={} guild={}", link.linkId, link.guildId)
                                        stop = true
                                    }
                                }
                            }
                            holder.session = null
                        }
                        is LinkFrame.LinkDenied, is LinkFrame.LinkRevoked -> {
                            store.remove(link.linkId)
                            audit(link, "link_removed", "the bot no longer knows this link")
                            log.warn("the bot refused the link; removed it link={} guild={}", link.linkId, link.guildId)
                            stop = true
                        }
                        else -> {}
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.debug("link connection failed link={} error={}", link.linkId, e.javaClass.simpleName)
            }
            if (stop) return@launch
            delay(wait)
            wait = minOf(wait * 2, backoffMaxMs)
        }
    }

    private fun audit(link: StoredLink, action: String, detail: String) {
        runCatching { hub.store.audit("link-${link.linkId}", Origin.MANAGER, action, null, "guild ${link.guildId} ${link.guildName}: $detail".trim(), now()) }
    }
}
