# PolarBridge platforms

PolarBridge connects a Minecraft server or proxy to PolarManager over a loopback WebSocket (chat relay,
`/link`, moderation sync, Discord ranks, status, console host). One platform-neutral `core/`, one thin
adapter per platform. All game/proxy jars need **Java 25** (Minecraft 26.x, Velocity 4); tested on MC **26.3**.

| Platform | Artifact (version 0.6.0) | Drop into | Build | Tested |
|---|---|---|---|---|
| Spigot, Paper, Purpur, Folia | `PolarBridge-bukkit-0.6.0.jar` | `plugins/` | `cd polarbridge && ./gradlew :bukkit:jar` | Paper 26.3, Folia 26.3 (headless smoke) |
| Velocity | `PolarBridge-velocity-0.6.0.jar` | `plugins/` | `./gradlew :velocity:jar` | Velocity 4.3.1 (headless smoke) |
| Fabric (server) | `PolarBridge-fabric-0.6.0.jar` | `mods/` (+ Fabric API) | `cd polarbridge/fabric && ./gradlew build` | Fabric 26.3, loader 0.20.1 (headless smoke) |
| NeoForge (server) | `PolarBridge-neoforge-0.6.0.jar` | `mods/` | `cd polarbridge/neoforge && ./gradlew build` | NeoForge 26.3.0.109 (headless smoke) |
| BungeeCord/Waterfall, Forge | not built | | | |

Jars land in `<module>/build/libs/`. Spigot caveats: no output capture for Discord console commands.
Velocity: muting a player on a pre-1.19.3 client with signed chat can disconnect them (Velocity limitation).
Fabric/NeoForge: a banned player is kicked right after joining (not at the login stage).
Velocity/Fabric/NeoForge find players by exact online name or UUID only; Fabric/NeoForge have no tab completion.

## Install (any platform)
1. Drop the jar in the folder above and start the server once (it writes `config.yml`).
2. Put PolarManager's token for this client in `polarmanager.token` (mode 0600) in the data folder; set
   `manager.client` in `config.yml` to the client name from PolarManager's config. `manager.url` must be
   `ws://127.0.0.1…` (loopback only).
3. `/polarcraft reload` (alias `/polarbridge` on Bukkit) reconnects; `/polarcraft status` shows the state.

| Platform | Data folder (config.yml, polarmanager.token, players.json) |
|---|---|
| Bukkit family | `plugins/PolarBridge/` (a previous `plugins/PolarCraft/` is moved there on first start) |
| Velocity | `plugins/polarbridge/` |
| Fabric, NeoForge | `config/polarbridge/` |

Commands: `/verify /unverify /ban /tempban /kick /warn /mute /unmute /unban /polarcraft`.
Permission nodes are unchanged from PolarCraft: `polarcraft.link` (default everyone), `polarcraft.moderate`,
`polarcraft.admin` (op). On Velocity the staff nodes come from Discord ranks or your permission plugin
(LuckPerms). `/verify` or `/unverify` is shown by link state (PolarBridge grants `polarcraft.verify` or `polarcraft.unverify`; never op level). On Fabric/NeoForge the vanilla `/ban` and `/kick` are replaced;
staff are ops with the matching level (moderator / admin) or hold the Discord rank; command blocks need that level too.

## Detecting the platform from a server directory (for PolarInstall)
Check in this order, first match wins. These markers describe how the servers normally look; they are
not verified against real server directories.

| Platform | Marker |
|---|---|
| Velocity | `velocity.toml` |
| BungeeCord/Waterfall | `config.yml` containing `listeners:`, no `server.properties` (unsupported) |
| NeoForge | `libraries/net/neoforged/` or `neoforge` in `unix_args.txt` / `run.sh` |
| Forge | `libraries/net/minecraftforge/` (unsupported: refuse with a clear error) |
| Fabric | `fabric-server-launch.jar`, `.fabric/`, or `fabric-server-launcher.properties` |
| Folia | jar named `folia*` or `version_history.json` mentioning Folia (the bukkit jar runs on it) |
| Purpur / Paper | `purpur.yml` / `config/paper-global.yml` (the bukkit jar) |
| Spigot / Bukkit | `spigot.yml` / `bukkit.yml` with `server.properties` (the bukkit jar) |

Minecraft version: `version_history.json` (`currentVersion`), else `version.json` inside the server jar
(`id`), else the folder name under `libraries/net/neoforged/neoforge/`. Older Minecraft than 26.x is not
supported by these jars.

## Smoke tests
`smoke/{bukkit,velocity,fabric,neoforge}-smoke.sh` boot a real server jar headless and check that the
mod loads, `polarcraft status` answers and `/ban` is ours.
