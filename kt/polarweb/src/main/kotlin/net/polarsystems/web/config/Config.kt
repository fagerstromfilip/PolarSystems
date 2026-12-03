package net.polarsystems.web.config

import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlTable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path

// `config.toml`: strict (unknown keys are errors), validated before anything starts. Secrets never live here.

class ConfigException(message: String) : Exception(message)

data class Hosts(val account: String, val dash: String, val docs: String?)

data class MailConfig(
    val smtpHost: String = "127.0.0.1",
    val smtpPort: Int = 25,
    val fromNoreply: String,
    val fromSecurity: String,
    val accountBaseUrl: String,
)

data class BotConfig(val socket: Path)

data class ManagerConfig(
    val url: String = "ws://127.0.0.1:8080/v1/ws",
    val clientName: String,
    val canControl: Boolean,
)

data class DiscordConfig(
    val clientId: String,
    val redirectUri: String,
    val apiBase: String = "https://discord.com/api/v10",
)

data class WebConfig(
    val bind: InetSocketAddress,
    val hosts: Hosts,
    val dataDir: Path,
    val mail: MailConfig,
    val bot: BotConfig?,
    val manager: ManagerConfig?,
    val discord: DiscordConfig?,
    val testing: Boolean,
    /** The docs build's `search-index.json`; without it `/search` on the docs host does not exist. */
    val docsIndex: Path? = null,
    /** `[server] theme_domain` (like `.example.net`): the `Domain` of the theme cookie, so sibling sites can read it. Null: host-only. */
    val themeDomain: String? = null,
)

fun loadConfig(path: Path): WebConfig {
    val text = try {
        Files.readString(path)
    } catch (e: IOException) {
        throw ConfigException("could not read config file $path: ${e.javaClass.simpleName}")
    } catch (e: java.nio.charset.CharacterCodingException) {
        throw ConfigException("could not read config file $path: not valid UTF-8")
    }
    return parseConfig(text)
}

fun parseConfig(s: String): WebConfig {
    val root = parseTree(s)
    findSecretKey(root)?.let {
        throw ConfigException("secret-looking key `$it` found in config; secrets must come from credentials")
    }
    return read(root)
}

private val SECRET_KEYS = listOf("token", "secret", "password", "api_key")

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

private fun parseTree(s: String): Map<String, Any?> {
    if (s.isBlank()) return emptyMap()
    val result = Toml.parse(s)
    result.errors().firstOrNull()?.let { e ->
        // Never pass parser text through: it quotes the offending token, which may be a secret.
        throw ConfigException("invalid config: line ${e.position().line()}: syntax error")
    }
    return convertTable(result)
}

private fun convertTable(t: TomlTable): Map<String, Any?> = t.keySet().associateWith { convertValue(t.get(listOf(it))) }

private fun convertValue(v: Any?): Any? = when (v) {
    is TomlTable -> convertTable(v)
    is TomlArray -> (0 until v.size()).map { convertValue(v.get(it)) }
    else -> v
}

private fun fail(msg: String): Nothing = throw ConfigException("invalid config: $msg")

/** PolarManager's URL: `wss://` anywhere, plain `ws://` only to loopback (as PolarCraft); no userinfo, so the host is what it looks like. */
internal fun managerUrl(s: String): String {
    val u = try { java.net.URI(s) } catch (_: java.net.URISyntaxException) { fail("manager.url is not a valid URL") }
    val ok = u.userInfo == null && !u.host.isNullOrEmpty() &&
        (u.scheme == "wss" || (u.scheme == "ws" && u.host in setOf("127.0.0.1", "localhost", "[::1]", "::1")))
    if (!ok) fail("manager.url must be wss:// or ws:// to a loopback host without credentials")
    return s
}

/** A TOML table with its known keys; unknown keys and wrong types are errors. Messages name the key, never the value. */
private class Table(val path: String, value: Any?, known: List<String>) {
    @Suppress("UNCHECKED_CAST")
    val node: Map<String, Any?> = (value as? Map<String, Any?>) ?: fail("${path.ifEmpty { "config" }} must be a table")

    init {
        for (key in node.keys) if (key !in known) fail("unknown field `${name(key)}`")
    }

    fun name(key: String) = if (path.isEmpty()) key else "$path.$key"
    fun child(key: String, known: List<String>): Table? = node[key]?.let { Table(name(key), it, known) }
    fun str(key: String): String? = node[key]?.let { it as? String ?: fail("${name(key)} must be a string") }
    fun reqStr(key: String): String = str(key)?.takeIf { it.isNotBlank() } ?: fail("missing field `${name(key)}`")
    fun bool(key: String, default: Boolean): Boolean = node[key]?.let { it as? Boolean ?: fail("${name(key)} must be a boolean") } ?: default
    fun reqBool(key: String): Boolean = node[key]?.let { it as? Boolean ?: fail("${name(key)} must be a boolean") } ?: fail("missing field `${name(key)}`")

    fun int(key: String, default: Int, max: Int): Int {
        val v = node[key] ?: return default
        if (v !is Long || v < 1 || v > max) fail("${name(key)} must be an integer between 1 and $max")
        return v.toInt()
    }
}

/** `1.2.3.4:5` or `[::1]:5`, literal IPs only. */
internal fun parseSocketAddr(s: String): InetSocketAddress? {
    val (host, port) = if (s.startsWith("[")) {
        val close = s.indexOf(']')
        if (close < 0 || s.getOrNull(close + 1) != ':') return null
        s.substring(1, close) to s.substring(close + 2)
    } else {
        val colon = s.lastIndexOf(':')
        if (colon < 0) return null
        s.substring(0, colon) to s.substring(colon + 1)
    }
    if (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' } || port.toInt() > 65535) return null
    val ipv4 = Regex("(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])){3}")
    val ok = if (s.startsWith("[")) ':' in host && host.all { it in "0123456789abcdefABCDEF:." } else ipv4.matches(host)
    if (!ok) return null
    return try {
        InetSocketAddress(InetAddress.getByName(host), port.toInt())
    } catch (_: Exception) {
        null
    }
}

private val HOST_NAME = Regex("[a-z0-9]([a-z0-9.-]*[a-z0-9])?")

/** A bare lowercase host name: no port, no trailing dot, no uppercase (the `Host` comparison is exact). */
private fun validHost(t: Table, key: String, value: String): String =
    if (HOST_NAME.matches(value)) value else fail("${t.name(key)} must be a bare lowercase host name (no port or trailing dot)")

private val DEFAULT_BIND = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 8090)

private fun read(root: Map<String, Any?>): WebConfig {
    val t = Table("", root, listOf("server", "hosts", "mail", "bot", "manager", "discord") + WEB_TUNING.sections)
    WEB_TUNING.sections.forEach { s -> t.child(s, WEB_TUNING.keys(s)) }
    WEB_TUNING.load(root)
    val server = t.child("server", listOf("bind", "data_dir", "testing", "docs_index", "theme_domain"))
    val bind = server?.str("bind")?.let { parseSocketAddr(it) ?: fail("server.bind must be an IP address and port") } ?: DEFAULT_BIND
    if (!bind.address.isLoopbackAddress) fail("server.bind must be a loopback address (nginx terminates TLS in front)")
    val dataDir = Path.of(server?.str("data_dir") ?: "/var/lib/polarweb")
    val testing = server?.bool("testing", false) ?: false

    val h = t.child("hosts", listOf("account", "dash", "docs")) ?: fail("missing table `hosts`")
    val hosts = Hosts(
        validHost(h, "account", h.reqStr("account")),
        validHost(h, "dash", h.reqStr("dash")),
        h.str("docs")?.let { validHost(h, "docs", it) },
    )
    val themeDomain = server?.str("theme_domain")?.also {
        if (!it.startsWith(".") || !HOST_NAME.matches(it.drop(1))) fail("server.theme_domain must be a host name with a leading dot, like .example.net")
    }
    val docsIndex = server?.str("docs_index")?.let { Path.of(it) }
    if (docsIndex != null && hosts.docs == null) fail("server.docs_index needs hosts.docs")
    val configured = listOfNotNull(hosts.account, hosts.dash, hosts.docs)
    if (configured.toSet().size != configured.size) fail("hosts must be distinct")

    val m = t.child("mail", listOf("smtp_host", "smtp_port", "from_noreply", "from_security", "account_base_url"))
        ?: fail("missing table `mail`")
    val mail = MailConfig(
        m.str("smtp_host") ?: "127.0.0.1",
        m.int("smtp_port", 25, 65535),
        m.reqStr("from_noreply"),
        m.reqStr("from_security"),
        m.reqStr("account_base_url"),
    )
    val bot = t.child("bot", listOf("socket"))?.let { BotConfig(Path.of(it.reqStr("socket"))) }
    val manager = t.child("manager", listOf("url", "client_name", "can_control"))?.let {
        ManagerConfig(managerUrl(it.str("url") ?: "ws://127.0.0.1:8080/v1/ws"), it.reqStr("client_name"), it.reqBool("can_control"))
    }
    val discord = t.child("discord", listOf("client_id", "redirect_uri"))?.let {
        DiscordConfig(it.reqStr("client_id"), it.reqStr("redirect_uri"))
    }
    if (testing && manager?.canControl == true) fail("server.testing must not be combined with manager.can_control = true")
    return WebConfig(bind, hosts, dataDir, mail, bot, manager, discord, testing, docsIndex, themeDomain)
}
