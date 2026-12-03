package net.polarsystems.manager.config

import net.polarsystems.manager.platform.defaultDataDir
import net.polarsystems.manager.platform.isValidSecretName
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import net.polarsystems.proto.DiscordId
import net.polarsystems.proto.FieldError
import net.polarsystems.proto.GameId
import net.polarsystems.proto.MANAGER_NAME
import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlTable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path

// `config.toml` (Rust `config.rs`): strict (unknown keys are errors), validated before anything starts. Secrets never
// live here: each client names the systemd credential that holds its token.

class ConfigException(message: String) : Exception(message)

data class ServerConfig(
    /** WebSocket (`/v1/ws`) and Stormworks shim (`/stormworks/v1/...`) listener; 8080 is PolarScript's `HTTP_PORT`. */
    val bind: InetSocketAddress = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 8080),
    /** Must be set to bind anything but a loopback address (e.g. a WireGuard address). */
    val allowNonLoopback: Boolean = false,
    val heartbeatSecs: Long = 30,
    val maxConnections: Long = 32,
)

data class DatabaseConfig(val path: Path = defaultDataDir().resolve("polarmanager.db"))

/** [debug]: log every protocol frame and action into the event log (very spammy; entries are kept 24 hours at most). `polarmanager debug on|off` does the same at runtime. */
data class LogConfig(val level: String = "info", val json: Boolean = false, val debug: Boolean = false)

data class ScanConfig(
    val blockThreshold: Int = 70,
    val blockAdultLinks: Boolean = true,
    /** Directory of threat-list files (`*.txt`), read at startup and every `refresh_hours`. */
    val threatlistDir: Path? = null,
    val refreshHours: Long = 6,
)

data class ClientConfig(
    val name: ClientName,
    val kind: ClientKind,
    val capabilities: List<Capability>,
    /** Name of the systemd credential (or `POLARMANAGER_<NAME>` env var) holding the token. */
    val tokenCredential: String,
    val game: GameId? = null,
    val ratePerSec: Long = 20,
    val rateBurst: Long = 60,
    /** `web` only: the only Discord ids this client may act for (`link_confirm`, `link_remove`, `my_data`); `null` = any. */
    val allowedDiscordIds: Set<DiscordId>? = null,
)

enum class GameKind(val wire: String) { MINECRAFT("minecraft"), STORMWORKS("stormworks") }

enum class HealthKind(val wire: String) {
    /** Only the unit state. */
    NONE("none"),
    /** A TCP connect to `127.0.0.1:<port>`. */
    TCP("tcp"),
    /** The game client (PolarCraft message / PolarScript poll) within `max_silence_secs`. */
    HEARTBEAT("heartbeat"),
}

data class HealthConfig(
    val kind: HealthKind = HealthKind.NONE,
    val port: Int? = null,
    val maxSilenceSecs: Long = 180,
    val intervalSecs: Long = 30,
    val failuresBeforeRestart: Long = 3,
    val startupGraceSecs: Long = 300,
)

/** At most [max] automatic restarts per [windowSecs]; then auto-restart gives up until an admin starts the server. */
data class RestartLimit(val max: Long = 3, val windowSecs: Long = 3600)

data class GameConfig(
    val id: GameId,
    val kind: GameKind,
    val unit: String? = null,
    val autoRestart: Boolean = false,
    val health: HealthConfig = HealthConfig(),
    val restartLimit: RestartLimit = RestartLimit(),
    /** Stormworks: Discord ranks (from `ranks_update`) served as PolarScript admins. */
    val adminRanks: List<String> = emptyList(),
) {
    /** Defaults to `polar-game@<id>.service`. */
    val unitName: String get() = unit ?: "polar-game@${id.value}.service"
}

/** `[pairing]`: pairing with PolarBots (`polarmanager link bot`). [maxGuilds]: how many Discord servers may be linked at once. */
data class LinkConfig(val maxGuilds: Long = 8)

data class Config(
    val server: ServerConfig = ServerConfig(),
    val database: DatabaseConfig = DatabaseConfig(),
    val log: LogConfig = LogConfig(),
    val scan: ScanConfig = ScanConfig(),
    val clients: List<ClientConfig> = emptyList(),
    val games: List<GameConfig> = emptyList(),
    val link: LinkConfig = LinkConfig(),
    /** `[backup] dir`: where the root backup helper keeps its archives (and index.txt). */
    val backupDir: Path = Path.of("/var/backups/polarsystems"),
) {
    fun game(id: GameId): GameConfig? = games.firstOrNull { it.id == id }

    /** Cross-field rules; throws [ConfigException]. Messages never echo configured values except names. */
    fun validate() {
        fun bad(msg: String): Nothing = throw ConfigException("invalid config: $msg")
        val s = server
        if (!s.bind.address.isLoopbackAddress && !s.allowNonLoopback) {
            bad("server.bind must be a loopback address (set server.allow_non_loopback for a WireGuard address)")
        }
        if (s.heartbeatSecs !in 5..300) bad("server.heartbeat_secs must be between 5 and 300")
        if (s.maxConnections !in 1..1024) bad("server.max_connections must be between 1 and 1024")
        if (scan.blockThreshold !in 1..100) bad("scan.block_threshold must be between 1 and 100")
        if (scan.refreshHours !in 1..(24 * 30)) bad("scan.refresh_hours must be between 1 and 720")

        val gameIds = HashSet<GameId>()
        for ((i, g) in games.withIndex()) {
            if (!gameIds.add(g.id)) bad("games[$i].id `${g.id}` is a duplicate")
            if (!isGameUnit(g.unitName)) bad("games[$i].unit `${g.unitName}` must match polar-game@<name>.service with <name> of [a-z0-9][a-z0-9_-]{0,31} (the polkit rule allows nothing else)")
            val h = g.health
            if (h.kind == HealthKind.TCP && (h.port == null || h.port == 0)) bad("games[$i].health: kind = \"tcp\" needs a port")
            if (h.intervalSecs !in 5..3600) bad("games[$i].health.interval_secs must be between 5 and 3600")
            if (h.maxSilenceSecs !in 10..86_400) bad("games[$i].health.max_silence_secs must be between 10 and 86400")
            if (h.failuresBeforeRestart !in 1..100) bad("games[$i].health.failures_before_restart must be between 1 and 100")
            if (h.startupGraceSecs > 3600) bad("games[$i].health.startup_grace_secs must be at most 3600")
            if (g.restartLimit.max !in 1..100 || g.restartLimit.windowSecs !in 60..(7 * 86_400)) {
                bad("games[$i].restart_limit: max 1..=100, window_secs 60..=604800")
            }
            if (g.kind != GameKind.STORMWORKS && g.adminRanks.isNotEmpty()) bad("games[$i].admin_ranks only applies to stormworks servers")
        }

        val names = HashSet<ClientName>()
        for ((i, c) in clients.withIndex()) {
            if (c.name.value == MANAGER_NAME) bad("clients[$i].name `$MANAGER_NAME` is reserved")
            if (!names.add(c.name)) bad("clients[$i].name `${c.name}` is a duplicate")
            if (!isValidSecretName(c.tokenCredential)) bad("clients[$i].token_credential must match [a-z0-9_]+")
            for (cap in c.capabilities) {
                if (!cap.allowedFor(c.kind)) bad("clients[$i] (${c.name}): capability ${rustName(cap.name)} is not allowed for kind ${rustName(c.kind.name)}")
            }
            val needsGame = when (c.kind) {
                ClientKind.POLARCRAFT -> GameKind.MINECRAFT
                ClientKind.POLARSCRIPT -> GameKind.STORMWORKS
                ClientKind.BOT, ClientKind.ADMIN, ClientKind.WEB -> null
            }
            when {
                needsGame != null && c.game != null -> {
                    val g = game(c.game) ?: bad("clients[$i] (${c.name}): unknown game `${c.game}`")
                    if (g.kind != needsGame) bad("clients[$i] (${c.name}): game `${c.game}` is not a ${rustName(needsGame.name)} server")
                }
                needsGame != null -> bad("clients[$i] (${c.name}): needs `game`")
                c.game != null -> bad("clients[$i] (${c.name}): `game` only applies to game plugins")
            }
            if (c.allowedDiscordIds != null && c.kind != ClientKind.WEB) bad("clients[$i] (${c.name}): allowed_discord_ids only applies to web clients")
            if (c.kind == ClientKind.WEB && c.name.value.endsWith("-testing") && c.allowedDiscordIds.isNullOrEmpty()) {
                bad("clients[$i] (${c.name}): a -testing web client needs a non-empty allowed_discord_ids")
            }
            if (c.ratePerSec !in 1..1000 || c.rateBurst !in 1..10_000) bad("clients[$i]: rate_per_sec 1..=1000, rate_burst 1..=10000")
        }
    }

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
                throw ConfigException("secret-looking key `$it` found in config; secrets must come from credentials (see README)")
            }
            return read(root).also { it.validate() }
        }
    }
}

/** Rust's `Debug` of an enum variant (`LINK_CONFIRM` → `LinkConfirm`). */
private fun rustName(constant: String) = constant.lowercase().split('_').joinToString("") { it.replaceFirstChar(Char::uppercase) }

/**
 * `polar-game@<instance>.service` with a `[a-z0-9][a-z0-9_-]{0,31}` instance: exactly what the polkit rule
 * (`deploy/polarmanager/50-polarmanager.rules`) allows, so PolarManager never asks for any other unit.
 */
private val GAME_UNIT = Regex("^polar-game@[a-z0-9][a-z0-9_-]{0,31}\\.service$")

fun isGameUnit(unit: String): Boolean = GAME_UNIT.matches(unit)

// ---- reading ----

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

/** A TOML table with its known keys; unknown keys and wrong types are errors. Messages name the key, never the value. */
private class Table(val path: String, value: Any?, known: List<String>) {
    @Suppress("UNCHECKED_CAST")
    val node: Map<String, Any?> = (value as? Map<String, Any?>) ?: fail("${path.ifEmpty { "config" }} must be a table")

    init {
        for (key in node.keys) if (key !in known) fail("unknown field `${name(key)}`")
    }

    fun name(key: String) = if (path.isEmpty()) key else "$path.$key"
    fun child(key: String, known: List<String>): Table? = node[key]?.let { Table(name(key), it, known) }

    fun tables(key: String, known: List<String>): List<Table> {
        val v = node[key] ?: return emptyList()
        val list = v as? List<*> ?: fail("${name(key)} must be an array of tables")
        return list.mapIndexed { i, e -> Table("${name(key)}[$i]", e, known) }
    }

    fun has(key: String) = node[key] != null

    fun str(key: String): String? = node[key]?.let { it as? String ?: fail("${name(key)} must be a string") }
    fun reqStr(key: String): String = str(key) ?: fail("missing field `${name(key)}`")
    fun bool(key: String, default: Boolean): Boolean = node[key]?.let { it as? Boolean ?: fail("${name(key)} must be a boolean") } ?: default

    fun uint(key: String, default: Long, max: Long = Long.MAX_VALUE): Long {
        val v = node[key] ?: return default
        if (v !is Long || v < 0 || v > max) fail("${name(key)} must be a non-negative integer")
        return v
    }

    fun strings(key: String): List<String>? {
        val v = node[key] ?: return null
        if (v !is List<*> || v.any { it !is String }) fail("${name(key)} must be an array of strings")
        return v.map { it as String }
    }

    fun <T> checked(key: String, make: (String) -> T): T? = str(key)?.let {
        try {
            make(it)
        } catch (e: FieldError) {
            fail("${name(key)}: ${e.message}")
        }
    }

    fun <E> enum(key: String, values: List<E>, wire: (E) -> String): E? =
        str(key)?.let { s -> values.firstOrNull { wire(it) == s } ?: fail("${name(key)}: unknown variant") }
}

private const val U32 = 4_294_967_295L

private fun socket(t: Table, key: String, default: InetSocketAddress): InetSocketAddress {
    val s = t.str(key) ?: return default
    return parseSocketAddr(s) ?: fail("${t.name(key)} must be an IP address and port")
}

/** `1.2.3.4:5` or `[::1]:5`, literal IPs only (Rust `SocketAddr::from_str`). */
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

private fun read(root: Map<String, Any?>): Config {
    val t = Table("", root, (listOf("server", "database", "log", "scan", "clients", "games", "pairing") + MANAGER_TUNING.sections).distinct())
    var backupDir = Config().backupDir
    MANAGER_TUNING.sections.filter { it !in SHARED_SECTIONS }.forEach { s ->
        val c = t.child(s, MANAGER_TUNING.keys(s) + if (s == "backup") listOf("dir") else emptyList())
        if (s == "backup") c?.str("dir")?.let { v ->
            if (!Regex("/[A-Za-z0-9_./-]+").matches(v) || ".." in v) fail("backup.dir must be an absolute path (letters, digits, _ . - /)")
            backupDir = Path.of(v)
        }
    }
    MANAGER_TUNING.load(root)
    val d = Config()
    val server = t.child("server", listOf("bind", "allow_non_loopback", "heartbeat_secs", "max_connections"))?.let { s ->
        ServerConfig(
            socket(s, "bind", d.server.bind), s.bool("allow_non_loopback", false), s.uint("heartbeat_secs", 30, U32),
            s.uint("max_connections", 32),
        )
    } ?: d.server
    val database = t.child("database", listOf("path"))?.let { DatabaseConfig(it.str("path")?.let(Path::of) ?: d.database.path) } ?: d.database
    val log = t.child("log", listOf("level", "json", "debug"))?.let { LogConfig(it.str("level") ?: "info", it.bool("json", false), it.bool("debug", false)) } ?: d.log
    val scan = t.child("scan", listOf("block_threshold", "block_adult_links", "threatlist_dir", "refresh_hours") + MANAGER_TUNING.keys("scan"))?.let { s ->
        ScanConfig(s.uint("block_threshold", 70, 255).toInt(), s.bool("block_adult_links", true), s.str("threatlist_dir")?.let(Path::of), s.uint("refresh_hours", 6))
    } ?: d.scan
    val clients = t.tables("clients", listOf("name", "kind", "capabilities", "token_credential", "game", "rate_per_sec", "rate_burst", "allowed_discord_ids")).map { c ->
        ClientConfig(
            (c.checked("name", ::ClientName) ?: fail("missing field `${c.name("name")}`")).also { if (it.value.startsWith("link-")) fail("${c.name("name")}: the prefix `link-` is reserved for paired bots") },
            c.enum("kind", ClientKind.entries.toList()) { it.wire } ?: fail("missing field `${c.name("kind")}`"),
            (c.strings("capabilities") ?: fail("missing field `${c.name("capabilities")}`")).map { cap ->
                Capability.entries.firstOrNull { it.wire == cap } ?: fail("${c.name("capabilities")}: unknown variant")
            },
            c.reqStr("token_credential"),
            c.checked("game", ::GameId),
            c.uint("rate_per_sec", 20, U32),
            c.uint("rate_burst", 60, U32),
            c.node["allowed_discord_ids"]?.let { v ->
                val list = v as? List<*> ?: fail("${c.name("allowed_discord_ids")} must be an array of Discord ids")
                list.map { e ->
                    try {
                        DiscordId(e as? String ?: (e as? Long)?.toString() ?: fail("${c.name("allowed_discord_ids")} must be an array of Discord ids"))
                    } catch (_: FieldError) {
                        fail("${c.name("allowed_discord_ids")}: invalid Discord id")
                    }
                }.toSet()
            },
        )
    }
    val games = t.tables("games", listOf("id", "kind", "unit", "auto_restart", "health", "restart_limit", "admin_ranks")).map { g ->
        val hd = HealthConfig()
        val health = g.child("health", listOf("kind", "port", "max_silence_secs", "interval_secs", "failures_before_restart", "startup_grace_secs"))?.let { h ->
            HealthConfig(
                h.enum("kind", HealthKind.entries.toList()) { it.wire } ?: hd.kind,
                if (h.has("port")) h.uint("port", 0, 65535).toInt() else null,
                h.uint("max_silence_secs", hd.maxSilenceSecs), h.uint("interval_secs", hd.intervalSecs),
                h.uint("failures_before_restart", hd.failuresBeforeRestart, U32), h.uint("startup_grace_secs", hd.startupGraceSecs),
            )
        } ?: hd
        val limit = g.child("restart_limit", listOf("max", "window_secs"))?.let { r -> RestartLimit(r.uint("max", 3, U32), r.uint("window_secs", 3600)) } ?: RestartLimit()
        GameConfig(
            g.checked("id", ::GameId) ?: fail("missing field `${g.name("id")}`"),
            g.enum("kind", GameKind.entries.toList()) { it.wire } ?: fail("missing field `${g.name("kind")}`"),
            g.str("unit"), g.bool("auto_restart", false), health, limit, g.strings("admin_ranks") ?: emptyList(),
        )
    }
    val link = t.child("pairing", listOf("max_guilds"))?.let { LinkConfig(it.uint("max_guilds", 8, 64)) } ?: d.link
    return Config(server, database, log, scan, clients, games, link, backupDir)
}
