package net.polarsystems.polarbot.config

import java.nio.file.Path

private const val MAX_SOURCE_NAME_LEN = 64
private const val MAX_REFRESH_HOURS = 24L * 30
private const val MAX_LIST_BYTES_LIMIT = 1024L * 1024 * 1024
private const val U32_MAX = 4294967295L

private fun fail(msg: String): Nothing = throw ConfigException("invalid config: $msg")

/**
 * A TOML table with its known keys. Unknown keys and wrong types are errors, like serde's
 * `deny_unknown_fields`. Messages name the key, never the value.
 */
private class Table(val path: String, value: Any?, known: List<String>) {
    @Suppress("UNCHECKED_CAST")
    val node: Map<String, Any?> = (value as? Map<String, Any?>) ?: fail("${path.ifEmpty { "config" }} must be a table")

    init {
        for (key in node.keys) {
            if (key !in known) fail("unknown field `${name(key)}`")
        }
    }

    private fun name(key: String) = if (path.isEmpty()) key else "$path.$key"

    fun child(key: String, known: List<String>): Table? =
        node[key]?.let { Table(name(key), it, known) }

    fun array(key: String): List<Any?>? {
        val v = node[key] ?: return null
        return v as? List<Any?> ?: fail("${name(key)} must be an array")
    }

    fun elem(key: String, i: Int, v: Any?, known: List<String>) = Table("${name(key)}[$i]", v, known)

    fun str(key: String, default: String): String {
        val v = node[key] ?: return default
        return v as? String ?: fail("${name(key)} must be a string")
    }

    fun bool(key: String, default: Boolean): Boolean {
        val v = node[key] ?: return default
        return v as? Boolean ?: fail("${name(key)} must be a boolean")
    }

    /** An unsigned integer (Rust u64/u32): floats, negatives and out-of-range values are errors. */
    fun optUint(key: String, max: Long = Long.MAX_VALUE): Long? {
        val v = node[key] ?: return null
        // tomlj yields Long for every TOML integer; floats are Double, so no coercion.
        if (v !is Long || v < 0 || v > max) fail("${name(key)} must be a non-negative integer")
        return v
    }

    fun uint(key: String, default: Long, max: Long = Long.MAX_VALUE): Long = optUint(key, max) ?: default

    fun socket(key: String, default: SocketAddr): SocketAddr {
        val v = node[key] ?: return default
        if (v !is String) fail("${name(key)} must be a string")
        return SocketAddr.parse(v) ?: fail("${name(key)} must be an IP address and port")
    }

    fun strings(key: String, default: List<String>): List<String> {
        val v = node[key] ?: return default
        if (v !is List<*> || v.any { it !is String }) fail("${name(key)} must be an array of strings")
        return v.map { it as String }
    }
}

/** Every `[section]` and the keys it accepts, in file order (anything else is rejected; the docs reference lists exactly these). */
val CONFIG_SECTIONS: Map<String, List<String>> = linkedMapOf(
    "discord" to listOf("dev_guild_id"),
    "database" to listOf("path"),
    "log" to listOf("level", "json"),
    "scanner" to listOf("threatlists", "adultlists", "refresh_hours", "max_list_bytes"),
    "web" to listOf("bind", "public_url"),
    "internal_api" to listOf("socket", "socket_group"),
    "manager" to listOf("url", "name", "guilds"),
    "links" to listOf("listen"),
    "dns_health" to listOf(
        "enabled", "resolver", "interval_secs", "timeout_secs", "failures_before_alert",
        "successes_before_recovery", "canary_names", "check_resolved", "dnssec_good_name",
        "dnssec_bad_name", "notify_user_id", "notify_channel_id",
    ),
)

/** The keys of a `[[scanner.threatlists]]` / `[[scanner.adultlists]]` entry. */
val THREAT_SOURCE_KEYS: List<String> = listOf("name", "url")

internal object ConfigReader {
    fun read(root: Map<String, Any?>): Config {
        val t = Table("", root, CONFIG_SECTIONS.keys.toList() + BOT_TUNING.sections)
        BOT_TUNING.sections.forEach { s -> t.child(s, BOT_TUNING.keys(s)) }
        BOT_TUNING.load(root)
        fun keys(section: String) = CONFIG_SECTIONS.getValue(section)
        val config = Config(
            discord = t.child("discord", keys("discord"))?.let(::discord) ?: DiscordConfig(),
            database = t.child("database", keys("database"))?.let(::database) ?: DatabaseConfig(),
            log = t.child("log", keys("log"))?.let(::log) ?: LogConfig(),
            scanner = t.child("scanner", keys("scanner"))?.let(::scanner) ?: ScannerConfig(),
            web = t.child("web", keys("web"))?.let(::web) ?: WebConfig(),
            dnsHealth = t.child("dns_health", keys("dns_health"))?.let(::dnsHealth) ?: DnsHealthConfig(),
            internalApi = t.child("internal_api", keys("internal_api"))?.let(::internalApi) ?: InternalApiConfig(),
            manager = t.child("manager", keys("manager"))?.let(::manager) ?: ManagerConfig(),
            links = t.child("links", keys("links"))?.let(::links) ?: LinksConfig(),
        )
        validateDns(config.dnsHealth)
        return config
    }

    private fun discord(t: Table) = DiscordConfig(devGuildId = t.optUint("dev_guild_id"))

    private fun database(t: Table): DatabaseConfig {
        val d = DatabaseConfig()
        val path = try {
            Path.of(t.str("path", d.path.toString()))
        } catch (_: java.nio.file.InvalidPathException) {
            fail("database.path is not a valid path")
        }
        return DatabaseConfig(path = path)
    }

    private fun internalApi(t: Table): InternalApiConfig {
        val raw = t.str("socket", "")
        if (raw.isEmpty()) return InternalApiConfig()
        val path = try {
            Path.of(raw)
        } catch (_: java.nio.file.InvalidPathException) {
            fail("internal_api.socket is not a valid path")
        }
        if (!path.isAbsolute) fail("internal_api.socket must be an absolute path")
        val group = t.str("socket_group", "").ifEmpty { null }
        if (group != null && !Regex("[a-z_][a-z0-9_-]{0,31}").matches(group)) fail("internal_api.socket_group is not a valid group name")
        return InternalApiConfig(socket = path, socketGroup = group)
    }

    /** The pairing endpoint carries a manager's token: loopback only, a reverse proxy adds TLS. */
    private fun links(t: Table): LinksConfig {
        val addr = if ("listen" in t.node) t.socket("listen", SocketAddr.parse("127.0.0.1:8790")!!) else return LinksConfig()
        if (!addr.address.isLoopbackAddress) fail("links.listen must be a loopback address (put a TLS reverse proxy in front)")
        return LinksConfig(addr)
    }

    /** The token travels in the first frame, so plain `ws://` is only for this machine. */
    private fun manager(t: Table): ManagerConfig {
        val url = t.str("url", "").ifEmpty { null }
        val name = t.str("name", "polarbot")
        if (!Regex("[a-z0-9][a-z0-9_-]{0,31}").matches(name)) fail("manager.name is not a valid client name")
        if (url != null) {
            val uri = try { java.net.URI(url) } catch (_: java.net.URISyntaxException) { fail("manager.url is not a valid URL") }
            val local = uri.host in setOf("127.0.0.1", "localhost", "[::1]")
            if (uri.host == null || !(uri.scheme == "wss" || (uri.scheme == "ws" && local))) fail("manager.url must be wss://, or ws:// to this machine")
        }
        val guilds = t.strings("guilds", emptyList()).map { it.toLongOrNull()?.takeIf { id -> id > 0 } ?: fail("manager.guilds must be Discord server IDs as strings") }
        return ManagerConfig(url, name, guilds)
    }

    private fun log(t: Table): LogConfig {
        val d = LogConfig()
        return LogConfig(level = t.str("level", d.level), json = t.bool("json", d.json))
    }

    private fun web(t: Table): WebConfig {
        val d = WebConfig()
        return WebConfig(bind = t.socket("bind", d.bind), publicUrl = t.str("public_url", d.publicUrl), configured = true)
    }


    private fun sources(t: Table, key: String, default: List<ThreatSource>): List<ThreatSource> {
        val items = t.array(key) ?: return default
        return items.mapIndexed { i, v ->
            val e = t.elem(key, i, v, THREAT_SOURCE_KEYS)
            // Both keys are required, as for the Rust struct (no `default` on ThreatSource).
            if ("name" !in e.node || "url" !in e.node) fail("missing field in ${e.path}")
            ThreatSource(name = e.str("name", ""), url = e.str("url", ""))
        }
    }

    private fun scanner(t: Table): ScannerConfig {
        val d = ScannerConfig()
        val cfg = ScannerConfig(
            threatlists = sources(t, "threatlists", d.threatlists),
            adultlists = sources(t, "adultlists", d.adultlists),
            refreshHours = t.uint("refresh_hours", d.refreshHours),
            maxListBytes = t.uint("max_list_bytes", d.maxListBytes),
        )
        validateScanner(cfg)
        return cfg
    }

    private fun validateScanner(c: ScannerConfig) {
        if (c.refreshHours !in 1..MAX_REFRESH_HOURS) {
            fail("scanner.refresh_hours must be between 1 and $MAX_REFRESH_HOURS")
        }
        if (c.maxListBytes !in 1..MAX_LIST_BYTES_LIMIT) {
            fail("scanner.max_list_bytes must be between 1 and $MAX_LIST_BYTES_LIMIT")
        }
        validateSources("threatlists", c.threatlists)
        validateSources("adultlists", c.adultlists)
    }

    private fun validateSources(key: String, sources: List<ThreatSource>) {
        val names = HashSet<String>()
        sources.forEachIndexed { i, s ->
            if (!isValidSourceName(s.name)) {
                fail("scanner.$key[$i].name must match [a-z0-9_-]+ (at most $MAX_SOURCE_NAME_LEN characters)")
            }
            if (!names.add(s.name)) fail("scanner.$key[$i].name is a duplicate")
            if (!isValidSourceUrl(s.url)) fail("scanner.$key[$i].url must be an https URL without credentials")
        }
    }

    private fun dnsHealth(t: Table): DnsHealthConfig {
        val d = DnsHealthConfig()
        return DnsHealthConfig(
            enabled = t.bool("enabled", d.enabled),
            resolver = t.socket("resolver", d.resolver),
            intervalSecs = t.uint("interval_secs", d.intervalSecs),
            timeoutSecs = t.uint("timeout_secs", d.timeoutSecs),
            failuresBeforeAlert = t.uint("failures_before_alert", d.failuresBeforeAlert, U32_MAX),
            successesBeforeRecovery = t.uint("successes_before_recovery", d.successesBeforeRecovery, U32_MAX),
            canaryNames = t.strings("canary_names", d.canaryNames),
            checkResolved = t.bool("check_resolved", d.checkResolved),
            dnssecGoodName = t.str("dnssec_good_name", d.dnssecGoodName),
            dnssecBadName = t.str("dnssec_bad_name", d.dnssecBadName),
            notifyUserId = t.optUint("notify_user_id"),
            notifyChannelId = t.optUint("notify_channel_id"),
        )
    }

    private fun validateDns(c: DnsHealthConfig) {
        if (c.intervalSecs !in 10..3600) fail("dns_health.interval_secs must be between 10 and 3600")
        if (c.timeoutSecs !in 1..30 || c.timeoutSecs >= c.intervalSecs) {
            fail("dns_health.timeout_secs must be between 1 and 30 and below interval_secs")
        }
        if (c.failuresBeforeAlert !in 1..100 || c.successesBeforeRecovery !in 1..100) {
            fail("dns_health.failures_before_alert and successes_before_recovery must be between 1 and 100")
        }
        if (c.canaryNames.isEmpty() || c.canaryNames.size > 8) fail("dns_health.canary_names must hold 1 to 8 names")
        val names = c.canaryNames + c.dnssecGoodName + c.dnssecBadName
        if (names.any { it.isNotEmpty() && !isValidDnsName(it) }) fail("dns_health: a configured DNS name is not valid")
        if (c.notifyUserId == 0L || c.notifyChannelId == 0L) {
            fail("dns_health.notify_user_id/notify_channel_id must not be 0")
        }
    }
}

/** True if [name] matches `[a-z0-9_-]+` and is at most 64 characters, so it is safe as a cache file name. */
fun isValidSourceName(name: String): Boolean =
    name.isNotEmpty() && name.length <= MAX_SOURCE_NAME_LEN &&
        name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }

/** Port of `dns_health::is_valid_name`: ASCII labels of `[A-Za-z0-9_-]`, one trailing dot allowed. */
fun isValidDnsName(raw: String): Boolean {
    val name = raw.removeSuffix(".")
    // Rust measures bytes; non-ASCII is rejected below anyway, so length in chars is equivalent.
    return name.isNotEmpty() && name.length <= 253 && name.split('.').all { label ->
        label.isNotEmpty() && label.length <= 63 &&
            label.all { (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '-' || it == '_' }
    }
}

/** https, a host, no credentials (approximates `url::Url::parse` plus the Rust checks). */
fun isValidSourceUrl(input: String): Boolean {
    // Like the url crate: trim leading/trailing C0 controls and spaces, drop tab and newlines.
    val raw = input.trim { it <= ' ' }.filter { it != '\t' && it != '\n' && it != '\r' }
    if (raw.any { it.isWhitespace() || it.isISOControl() }) return false
    if (!raw.startsWith("https://", ignoreCase = true)) return false
    val rest = raw.substring("https://".length)
    val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
    val at = authority.lastIndexOf('@')
    if (at >= 0 && authority.substring(0, at) !in listOf("", ":")) return false
    val hostPort = authority.substring(at + 1)
    val host = if (hostPort.startsWith("[")) {
        val close = hostPort.indexOf(']')
        if (close < 0) return false
        val after = hostPort.substring(close + 1)
        if (after.isNotEmpty() && !isPort(after)) return false
        hostPort.substring(0, close + 1)
    } else {
        val colon = hostPort.indexOf(':')
        if (colon >= 0 && !isPort(hostPort.substring(colon))) return false
        if (colon >= 0) hostPort.substring(0, colon) else hostPort
    }
    return host.isNotEmpty() && (host.startsWith("[") || host.none { it in "<>^|\\@[]" })
}

private fun isPort(colonPort: String): Boolean {
    val digits = colonPort.removePrefix(":")
    return digits.isEmpty() || (digits.length <= 5 && digits.all { it in '0'..'9' } && digits.toInt() <= 65535)
}
