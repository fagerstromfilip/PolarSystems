package net.polarsystems.manager

import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import java.nio.file.Files
import java.time.Instant

/** `--list-clients` as a human table or JSON (`--plain` keeps the old tab-separated [clientList]). */
fun kindWords(k: ClientKind): String = when (k) {
    ClientKind.BOT -> "Discord bot"
    ClientKind.POLARCRAFT -> "Minecraft server (PolarBridge)"
    ClientKind.POLARSCRIPT -> "Stormworks server"
    ClientKind.ADMIN -> "admin tool"
    ClientKind.WEB -> "website"
}

/** "chat, console, moderation": the wire capabilities grouped into words, "-" for none. */
fun capabilitySummary(caps: List<Capability>): String = caps.map {
    when (it) {
        Capability.CHAT, Capability.PRESENCE -> "chat"
        Capability.MODERATE -> "moderation"
        Capability.CONSOLE, Capability.CONSOLE_HOST -> "console"
        Capability.SERVER_CONTROL, Capability.SERVER_STATUS, Capability.SERVER_READ, Capability.SERVER_CREATE -> "servers"
        Capability.LINK_REQUEST, Capability.LINK_CONFIRM, Capability.LINK_REMOVE -> "account linking"
        Capability.RANKS -> "ranks"
    }
}.distinct().sorted().joinToString(", ").ifEmpty { "-" }

class ClientRow(val name: String, val kind: ClientKind, val game: String?, val capabilities: List<Capability>, val connected: Boolean?, val lastSeen: Long?)

/** Connection state from the event log (`client_connected`/`client_disconnected`); `connected == null` when the log cannot be read. */
fun clientRows(config: Config): List<ClientRow> {
    val store = runCatching { if (Files.exists(config.database.path)) Store.open(config.database.path) else null }.getOrNull()
    val unreadable = store == null && Files.exists(config.database.path)
    return config.clients.map { c ->
        val last = store?.let { s -> runCatching { s.auditList(0, c.name.value, 1000).firstOrNull { it.action.startsWith("client_") } }.getOrNull() }
        ClientRow(c.name.value, c.kind, c.game?.value, c.capabilities, if (unreadable) null else last?.let { it.action == "client_connected" } ?: false, last?.at)
    }
}

private fun at(t: Long) = Instant.ofEpochSecond(t).toString().replace('T', ' ').removeSuffix("Z").substringBeforeLast(':') + " UTC"

private fun connectedText(r: ClientRow) = when {
    r.connected == null -> "unknown"
    r.connected -> "connected since ${at(r.lastSeen!!)}"
    r.lastSeen != null -> "last seen ${at(r.lastSeen)}"
    else -> "never connected"
}

fun clientTable(rows: List<ClientRow>): String {
    val cells = listOf(listOf("NAME", "KIND", "GAME", "CONNECTED / LAST SEEN", "CAPABILITIES")) +
        rows.map { listOf(it.name, kindWords(it.kind), it.game ?: "-", connectedText(it), capabilitySummary(it.capabilities)) }
    val w = (0..4).map { i -> cells.maxOf { it[i].length } }
    return cells.joinToString("\n", postfix = "\n") { r -> r.indices.joinToString("  ") { i -> r[i].padEnd(w[i]) }.trimEnd() }
}

private fun js(s: String) = buildString { append('"'); for (c in s) when { c == '"' -> append("\\\""); c == '\\' -> append("\\\\"); c < ' ' -> append("\\u%04x".format(c.code)); else -> append(c) }; append('"') }

/** `[{"name","kind","kind_label","game","connected","last_seen","capabilities"}]`; `connected`/`last_seen` are null when unknown. */
fun clientJson(rows: List<ClientRow>): String = if (rows.isEmpty()) "[]\n" else rows.joinToString(",", "[", "\n]\n") { r ->
    "\n  {\"name\":${js(r.name)},\"kind\":${js(r.kind.wire)},\"kind_label\":${js(kindWords(r.kind))},\"game\":${r.game?.let(::js) ?: "null"}," +
        "\"connected\":${r.connected ?: "null"},\"last_seen\":${r.lastSeen ?: "null"},\"capabilities\":[${r.capabilities.joinToString(",") { js(it.wire) }}]}"
}
