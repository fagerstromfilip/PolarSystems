package net.polarsystems.polarbot.config

import net.polarsystems.polarbot.platform.defaultDataDir
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlTable

/** Raised for every unreadable, unparsable or invalid config. Messages never echo configured values. */
class ConfigException(message: String) : Exception(message)

/** A socket address as Rust's `SocketAddr` parses it: `ip:port` or `[ipv6]:port`, no host names. */
data class SocketAddr(val address: InetAddress, val port: Int) {
    override fun toString(): String {
        val bytes = address.address
        if (bytes.size == 4) return bytes.joinToString(".") { (it.toInt() and 0xff).toString() } + ":$port"
        return "[${compressV6(bytes)}]:$port"
    }

    companion object {
        fun parse(s: String): SocketAddr? {
            val host: String
            val portText: String
            if (s.startsWith("[")) {
                val close = s.indexOf(']')
                if (close < 0 || s.getOrNull(close + 1) != ':') return null
                host = s.substring(1, close)
                portText = s.substring(close + 2)
                if (!host.all { it in "0123456789abcdefABCDEF:." } || ':' !in host) return null
            } else {
                val colon = s.lastIndexOf(':')
                if (colon < 0) return null
                host = s.substring(0, colon)
                portText = s.substring(colon + 1)
                if (!isIpv4(host)) return null
            }
            if (portText.isEmpty() || portText.length > 5 || !portText.all { it in '0'..'9' }) return null
            val port = portText.toInt()
            if (port > 65535) return null
            val address = try {
                InetAddress.getByName(host) // literals only: validated above, no DNS lookup
            } catch (_: Exception) {
                return null
            }
            return SocketAddr(address, port)
        }

        private fun isIpv4(s: String): Boolean {
            val parts = s.split('.')
            return parts.size == 4 && parts.all {
                it.isNotEmpty() && it.length <= 3 && it.all { c -> c in '0'..'9' } &&
                    (it.length == 1 || it[0] != '0') && it.toInt() <= 255
            }
        }

        /** RFC 5952: lower-case hex, longest zero run (length >= 2) collapsed to `::`. */
        private fun compressV6(bytes: ByteArray): String {
            val groups = IntArray(8) { ((bytes[it * 2].toInt() and 0xff) shl 8) or (bytes[it * 2 + 1].toInt() and 0xff) }
            var bestStart = -1
            var bestLen = 0
            var i = 0
            while (i < 8) {
                if (groups[i] == 0) {
                    var j = i
                    while (j < 8 && groups[j] == 0) j++
                    if (j - i > bestLen) { bestStart = i; bestLen = j - i }
                    i = j
                } else {
                    i++
                }
            }
            if (bestLen < 2) return groups.joinToString(":") { it.toString(16) }
            val head = groups.take(bestStart).joinToString(":") { it.toString(16) }
            val tail = groups.drop(bestStart + bestLen).joinToString(":") { it.toString(16) }
            return "$head::$tail"
        }
    }
}

data class ThreatSource(val name: String, val url: String)

data class DiscordConfig(val devGuildId: Long? = null)

data class DatabaseConfig(val path: Path = defaultDataDir().resolve("polarbot.db"))

data class LogConfig(val level: String = "info", val json: Boolean = false)

data class ScannerConfig(
    val threatlists: List<ThreatSource> = listOf(
        ThreatSource(
            "destroylist",
            "https://raw.githubusercontent.com/phishdestroy/destroylist/main/list.txt",
        ),
        ThreatSource(
            "discord-phishing-links",
            "https://raw.githubusercontent.com/nikolaischunk/discord-phishing-links/main/txt/domain-list.txt",
        ),
    ),
    val adultlists: List<ThreatSource> = listOf(
        ThreatSource(
            "stevenblack-porn",
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/porn-only/hosts",
        ),
    ),
    val refreshHours: Long = 24,
    val maxListBytes: Long = 64L * 1024 * 1024,
)

data class WebConfig(
    val bind: SocketAddr = SocketAddr.parse("127.0.0.1:8787")!!,
    val publicUrl: String = "https://bot.polarsystems.net",
    /** The `[web]` section is in the config file: the web server then also runs without OAuth credentials (for `/status`). */
    val configured: Boolean = false,
)

/** `[internal_api]`: the Unix socket the dashboard talks to (no `socket`, no internal API) and the group that may connect to it. */
data class InternalApiConfig(val socket: Path? = null, val socketGroup: String? = null)

data class DnsHealthConfig(
    val enabled: Boolean = false,
    val resolver: SocketAddr = SocketAddr.parse("127.0.0.1:5335")!!,
    val intervalSecs: Long = 60,
    val timeoutSecs: Long = 3,
    val failuresBeforeAlert: Long = 3,
    val successesBeforeRecovery: Long = 2,
    val canaryNames: List<String> = listOf("example.com", "debian.org"),
    val checkResolved: Boolean = true,
    val dnssecGoodName: String = "sigok.verteiltesysteme.net",
    val dnssecBadName: String = "sigfail.verteiltesysteme.net",
    val notifyUserId: Long? = null,
    val notifyChannelId: Long? = null,
)

/** `[manager]`: PolarManager's WebSocket (`ws://127.0.0.1:8080/v1/ws`) and the bot's client name there. No `url`: no game features. The token is the credential `polarmanager_token`. */
data class ManagerConfig(val url: String? = null, val name: String = "polarbot", val guilds: List<Long> = emptyList())

/** `[links]`: where PolarManagers dial in to pair and to run linked (loopback `host:port`; the reverse proxy serves `wss://<bot>/v1/manager`). Unset: no pairing. */
data class LinksConfig(val listen: SocketAddr? = null)

data class Config(
    val discord: DiscordConfig = DiscordConfig(),
    val database: DatabaseConfig = DatabaseConfig(),
    val log: LogConfig = LogConfig(),
    val scanner: ScannerConfig = ScannerConfig(),
    val web: WebConfig = WebConfig(),
    val dnsHealth: DnsHealthConfig = DnsHealthConfig(),
    val internalApi: InternalApiConfig = InternalApiConfig(),
    val manager: ManagerConfig = ManagerConfig(),
    val links: LinksConfig = LinksConfig(),
) {
    companion object {
        fun load(path: Path): Config {
            val text = try {
                Files.readString(path)
            } catch (e: IOException) {
                throw ConfigException("could not read config file $path: ${e.javaClass.simpleName}")
            } catch (e: java.nio.charset.CharacterCodingException) {
                throw ConfigException("could not read config file $path: not valid UTF-8")
            }
            return fromToml(text)
        }

        fun fromToml(s: String): Config {
            val root = parseTree(s)
            findSecretKey(root)?.let {
                throw ConfigException(
                    "secret-looking key `$it` found in config; secrets must come from credentials (see README)",
                )
            }
            return ConfigReader.read(root)
        }

        // tomlj is a TOML 1.0 parser with exact 64-bit integers (an integer beyond i64 is a parse error).
        private fun parseTree(s: String): Map<String, Any?> {
            if (s.isBlank()) return emptyMap()
            val result = Toml.parse(s)
            result.errors().firstOrNull()?.let { e ->
                // Never pass parser text through: it quotes the offending token, which may be a secret.
                val pos = e.position()
                throw ConfigException(
                    "invalid config: line ${pos.line()}, column ${pos.column()}: ${parseErrorCategory(e.message.orEmpty())}",
                )
            }
            return convertTable(result)
        }

        private fun parseErrorCategory(msg: String): String = when {
            msg.startsWith("Unexpected end of input") -> "unexpected end of input"
            msg.startsWith("Unexpected ") -> "unexpected character"
            "previously defined" in msg -> "duplicate key or table"
            "too large" in msg || "too small" in msg -> "integer out of range"
            msg.startsWith("Invalid escape") -> "invalid escape sequence"
            else -> "syntax error"
        }

        // Plain maps and lists, so the reader never depends on the parser's types. Keys are taken literally
        // (`get(List)`, not the dotted-path `get(String)`).
        private fun convertTable(t: TomlTable): Map<String, Any?> =
            t.keySet().associateWith { convertValue(t.get(listOf(it))) }

        private fun convertValue(v: Any?): Any? = when (v) {
            is TomlTable -> convertTable(v)
            is TomlArray -> (0 until v.size()).map { convertValue(v.get(it)) }
            else -> v
        }
    }
}

private val SECRET_KEYS = listOf("token", "secret", "password", "api_key")

/** Keys that must never appear in the config file, compared case-insensitively, at any depth. */
private fun findSecretKey(node: Any?): String? {
    when (node) {
        is Map<*, *> -> for ((key, value) in node) {
            if (key is String && SECRET_KEYS.any { it.equals(key, ignoreCase = true) }) return key
            findSecretKey(value)?.let { return it }
        }
        is List<*> -> for (item in node) findSecretKey(item)?.let { return it }
    }
    return null
}

/** Replaces the contents of every `"..."` with `…`. */
internal fun redactQuoted(msg: String): String {
    val out = StringBuilder()
    var inQuote = false
    for (c in msg) {
        if (c == '"') {
            if (!inQuote) out.append("\"…\"")
            inQuote = !inQuote
        } else if (!inQuote) {
            out.append(c)
        }
    }
    return out.toString()
}
