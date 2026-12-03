package net.polarsystems.manager.games

import kotlinx.coroutines.runBlocking
import net.polarsystems.manager.app.now
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.GameId
import net.polarsystems.proto.Origin

const val SERVER_USAGE = """usage: polarmanager server list
       polarmanager server status|start|stop|restart ID
       polarmanager server create ID [--type paper] [--version latest|1.21.4] [--memory 4G] [--port auto|N] [--channel stable|staging|nightly|rawhide] [--icon FILE] [--accept-eula]
       polarmanager server admin add|remove ID PLAYER [admin|moderator]
       polarmanager server admin list ID
       polarmanager server set ID [--version latest|1.21.4] [--channel stable|staging|nightly|rawhide] [--icon FILE] [--address HOST[:PORT]|none] [--no-backup]"""

const val EULA_TEXT = "Creating a Minecraft server means you accept the Minecraft EULA: https://aka.ms/MinecraftEULA"

/** Who did it, for the event log: `cli`, plus the sudo user when there is one. */
fun cliActor(sudoUser: String? = System.getenv("SUDO_USER")): String = "cli" + (sudoUser?.takeIf { it.matches(Regex("[a-z_][a-z0-9_-]{0,31}")) }?.let { ":$it" } ?: "")

/** `polarmanager server ...`; the exit status. Everything the terminal or systemd does is a parameter (tests replace them). */
fun runServerCommand(
    rest: List<String>, config: Config, type: String?, version: String?, memory: String?, port: String?, acceptEula: Boolean,
    out: (String) -> Unit = ::println, err: (String) -> Unit = System.err::println, readLine: () -> String? = ::readlnOrNull,
    control: UnitControl = SystemctlUnitControl(), actor: String = cliActor(), interactive: Boolean = System.console() != null,
    creator: GameCreator = GameCreator.forConfig(config),
    pollMs: Long = 2_000, timeoutSecs: Long = 900, channel: String? = null, icon: String? = null, address: String? = null, noBackup: Boolean = false,
): Int {
    fun audit(action: String, game: String, detail: String) {
        runCatching { Store.open(config.database.path).audit(actor, Origin.ADMIN, action, GameId(game), detail, now()) }
    }
    val sub = rest.firstOrNull()
    val id = rest.getOrNull(1)
    when (sub) {
        "list" -> return runBlocking {
            for (g in config.games) {
                val s = runCatching { control.status(g.unitName).gameState.wire }.getOrDefault("unknown")
                out("${g.id.value}\t${g.kind.wire}\t$s")
            }
            0
        }
        "status", "start", "stop", "restart" -> {
            if (id == null || rest.size != 2) { err(SERVER_USAGE); return 2 }
            val g = config.games.firstOrNull { it.id.value == id }
            if (g == null) {
                // A server being created is not configured yet.
                val s = creator.status(id)
                if (s != null && sub == "status") { out("$id\tcreating: $s"); return 0 }
                err("no game server called $id (polarmanager server list)")
                return 1
            }
            return try {
                runBlocking {
                    if (sub != "status") {
                        audit("server_control", id, sub)
                        when (sub) { "start" -> control.start(g.unitName); "stop" -> control.stop(g.unitName); else -> control.restart(g.unitName) }
                    }
                    out("$id\t${control.status(g.unitName).gameState.wire}" + if (sub == "status") "" else "\t($sub requested)")
                }
                0
            } catch (e: ControlException) {
                err("polarmanager: ${e.message}")
                1
            }
        }
        "admin" -> {
            // Local ranks by player name, applied at the player's next join; the Discord ranks (from real roles) come on top.
            val op = rest.getOrNull(1); val game = rest.getOrNull(2); val player = rest.getOrNull(3); val rank = rest.getOrNull(4) ?: "admin"
            if (op !in setOf("add", "remove", "list") || game == null || (op == "list") != (player == null) || rank !in setOf("admin", "moderator") || rest.size > 5) { err(SERVER_USAGE); return 2 }
            if (config.games.none { it.id.value == game }) { err("no game server called $game (polarmanager server list)"); return 1 }
            // Names are only trustworthy on Minecraft (Stormworks names are free Steam display names).
            if (config.games.first { it.id.value == game }.kind != net.polarsystems.manager.config.GameKind.MINECRAFT) { err("server admin works for Minecraft servers only"); return 1 }
            val store = Store.open(config.database.path)
            if (op == "list") { store.serverRankList(game).forEach { (p, r) -> out("$p\t$r") }; return 0 }
            if (player == null || !Regex("[A-Za-z0-9_]{1,16}").matches(player)) { err("PLAYER must be a Minecraft name (1-16 letters, digits or _)"); return 2 }
            if (op == "add") store.addServerRank(game, player, rank) else if (!store.removeServerRank(game, player, rest.getOrNull(4))) { err("$player has no such rank on $game"); return 1 }
            audit("server_admin", game, "$op $player ${rest.getOrNull(4) ?: if (op == "add") "admin" else "all"}")
            out("$op $player on $game done; it applies when $player next joins (a restart of the game server applies it to everyone online)")
            return 0
        }
        "create" -> {
            if (id == null || rest.size != 2) { err(SERVER_USAGE); return 2 }
            if ((type ?: "paper") != "paper") { err("only --type paper exists so far"); return 2 }
            val gb = parseMemoryGb(memory ?: "4G") ?: run { err("--memory must be like 4G (1G..64G)"); return 2 }
            val p = if (port == null || port == "auto") null else port.toIntOrNull() ?: run { err("--port must be auto or a number"); return 2 }
            var accepted = acceptEula
            if (!accepted) {
                if (!interactive) { err("$EULA_TEXT\nrun again with --accept-eula to accept it"); return 2 }
                out(EULA_TEXT)
                out("Type yes to accept it and create the server (anything else cancels):")
                accepted = readLine()?.trim() == "yes"
                if (!accepted) { err("cancelled"); return 1 }
            }
            val t0 = System.currentTimeMillis() - 1000
            val newId = try {
                creator.submit(CreateRequest(id, version ?: "latest", gb, p, channel ?: "stable", icon?.let(::readIcon)), actor, accepted)
            } catch (e: CreateRefused) {
                err("polarmanager: ${e.message}")
                return 1
            }
            audit("server_create", newId, "paper ${version ?: "latest"} ${gb}G port ${port ?: "auto"} channel ${channel ?: "stable"}${if (icon != null) " icon" else ""}; EULA accepted")
            out("Creating $newId (a few minutes: Java check, Paper download, first start). PolarManager restarts once when it is registered.")
            return wait(newId, creator, out, err, pollMs, timeoutSecs, t0)
        }
        "set" -> {
            if (id == null || rest.size != 2) { err(SERVER_USAGE); return 2 }
            if (version == null && channel == null && icon == null && address == null) { err("polarmanager: nothing to change: give --version, --channel, --icon or --address\n$SERVER_USAGE"); return 2 }
            if (address != null) {
                try { creator.setAddress(id, address.takeIf { it != "none" }) } catch (e: CreateRefused) { err("polarmanager: ${e.message}"); return 1 }
                audit("server_address", id, "address $address")
                out("The join address of $id is ${if (address == "none") "cleared" else address}.")
                if (version == null && channel == null && icon == null) return 0
            }
            val t0 = System.currentTimeMillis() - 1000
            val newId = try {
                creator.submitSet(SetRequest(id, version, channel, icon?.let(::readIcon), noBackup), actor)
            } catch (e: CreateRefused) {
                err("polarmanager: ${e.message}")
                return 1
            }
            audit("server_set", id, listOfNotNull(version?.let { "version $it" }, channel?.let { "channel $it" }, icon?.let { "icon" }, newId.takeIf { it != id }?.let { "now $it" }).joinToString(", "))
            if (version != null || channel != null) out("Changing $id: the server stops, " + (if (noBackup) "NO backup is made (--no-backup)" else "a backup is made") + ", then it starts again" + if (newId != id) " as $newId (name, folder and unit change; world, config and token stay)." else ".")
            else out("Setting the icon of $id (the server does not need a restart; players see it after they refresh the list).")
            return wait(id, creator, out, err, pollMs, timeoutSecs, t0)
        }
    }
    err(SERVER_USAGE)
    return 2
}

/** The icon file, checked and turned into a 64x64 PNG; [CreateRefused] says what is wrong with it. */
private fun readIcon(path: String): ByteArray {
    val p = java.nio.file.Path.of(path)
    // The wrapper runs this as user polarmanager: a file in a private folder looks missing.
    if (!java.nio.file.Files.isRegularFile(p) || !java.nio.file.Files.isReadable(p)) throw CreateRefused("the icon file $path does not exist or cannot be read by the user polarmanager (copy it to /tmp first)")
    if (java.nio.file.Files.size(p) > MAX_ICON_BYTES) throw CreateRefused("the icon is larger than ${MAX_ICON_BYTES / 1024 / 1024} MB")
    return normalizeIcon(java.nio.file.Files.readAllBytes(p))
}

/** Follows the helper's status for [id] until it says done (0) or failed (1). */
private fun wait(id: String, creator: GameCreator, out: (String) -> Unit, err: (String) -> Unit, pollMs: Long, timeoutSecs: Long, since: Long): Int {
    var last: String? = null
    val deadline = System.currentTimeMillis() + timeoutSecs * 1000
    while (System.currentTimeMillis() < deadline) {
        val s = creator.status(id, since)
        if (s != last && s != null) { out("$id: $s"); last = s }
        if (s == "done") return 0
        if (s?.startsWith("failed") == true) return 1
        Thread.sleep(pollMs)
    }
    err("still not finished; follow it with: journalctl -u polar-game-create -f")
    return 1
}
