package net.polarsystems.manager.auth

import net.polarsystems.manager.config.ClientConfig
import net.polarsystems.manager.platform.SecretException
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.FieldError
import net.polarsystems.proto.GameId
import net.polarsystems.proto.Token
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// Client registry and token checks (Rust `auth.rs`). Tokens are never kept: at startup each one is replaced by its
// HMAC-SHA256 under a random per-process key, and a presented token is compared in constant time. Unknown names are
// checked against a dummy tag so a failed login takes the same time whether or not the name exists.

/** A configured client, without its token. Capabilities sorted, without duplicates. */
data class ClientInfo(
    val name: ClientName,
    val kind: ClientKind,
    val capabilities: List<Capability>,
    val game: GameId?,
    val ratePerSec: Long,
    val rateBurst: Long,
    val allowedDiscordIds: Set<net.polarsystems.proto.DiscordId>? = null,
    /** False for a 0.7 bot (it never asked for server_read/server_create): its strict decoder refuses the newer `server_status` fields. */
    val modern: Boolean = true,
)

class AuthSetupException(message: String) : Exception(message)

class Clients private constructor(private val key: ByteArray, private val byName: Map<ClientName, Pair<ClientInfo, ByteArray>>) {
    private val dummy = tag(key, "polarmanager-dummy-token")

    /** The client named [name] if [token] is its token (constant time). */
    fun verify(name: ClientName, token: String): ClientInfo? {
        val entry = byName[name]
        val ok = MessageDigest.isEqual(tag(key, token), entry?.second ?: dummy)
        return if (ok && entry != null) entry.first else null
    }

    /** The client of [kind] whose token is [token], checking every such client (no early exit), for the Stormworks shim. */
    fun verifyAny(kind: ClientKind, token: String): ClientInfo? {
        val t = tag(key, token)
        var found: ClientInfo? = null
        for ((info, tag) in byName.values) {
            if (info.kind == kind && MessageDigest.isEqual(t, tag)) found = info
        }
        return found
    }

    fun get(name: ClientName): ClientInfo? = byName[name]?.first

    val all: List<ClientInfo> get() = byName.values.map { it.first }

    companion object {
        private fun tag(key: ByteArray, token: String): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(token.toByteArray())

        /** [secret] reads a credential (see `readSecret`); throws [AuthSetupException]. */
        fun load(configs: List<ClientConfig>, secret: (String) -> String): Clients {
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val byName = sortedMapOf<ClientName, Pair<ClientInfo, ByteArray>>()
            for (c in configs) {
                val raw = try {
                    secret(c.tokenCredential)
                } catch (e: SecretException) {
                    throw AuthSetupException("client `${c.name}`: ${e.message}")
                }
                val token = try {
                    Token(raw)
                } catch (_: FieldError) {
                    throw AuthSetupException(
                        "client `${c.name}`: the token must be ${Token.MIN_LEN}..=${Token.MAX_LEN} printable ASCII characters (e.g. `openssl rand -base64 48`)",
                    )
                }
                val info = ClientInfo(c.name, c.kind, c.capabilities.distinct().sortedBy { it.ordinal }, c.game, c.ratePerSec, c.rateBurst, c.allowedDiscordIds)
                byName[c.name] = info to tag(key, token.expose())
            }
            return Clients(key, byName)
        }
    }
}
