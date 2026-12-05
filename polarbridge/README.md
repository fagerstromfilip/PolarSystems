# PolarBridge (formerly PolarCraft): Minecraft to Discord bridge

Minecraft server plugin/mod (Bukkit family incl. Folia, Velocity, Fabric, NeoForge) that connects to
PolarManager for Discord chat relay, account linking, shared bans and mutes, and server console from
Discord. Self-hosted, AGPL-3.0-or-later, part of [PolarSystems](../README.md)
([website](https://www.polarsystems.net), [docs](https://docs.polarsystems.net)).
**Status: testing**; needs Java 25, tested on Minecraft 26.3.

One platform-neutral `core/` and a thin adapter per platform. See [PLATFORMS.md](PLATFORMS.md) for
the platform table, artifacts, install steps and detection rules. No shaded dependencies: the
WebSocket is the JDK's `java.net.http`, JSON is the Gson every platform ships.

| Feature | How |
|---|---|
| Connection | WebSocket to `ws://127.0.0.1:8080/v1/ws` (loopback only), `hello` with the token, reconnect with backoff (1 s → 60 s, jitter; 5 min after a refused token), dropped after three silent heartbeats |
| Token | `<data folder>/polarmanager.token` (`plugins/PolarBridge/` on Bukkit), written by `deploy/polarmanager/install.sh`; refused unless a regular file with mode 0600/0400 holding 32..256 printable characters; never logged |
| Chat | Minecraft chat → Discord (PolarManager scans it); Discord and Stormworks chat shown as `[Discord] Name: text` |
| Joins/leaves | sent to PolarManager, which answers with any ban or mute in force for the linked person |
| `/verify`, `/unverify` | `/verify` (shown only to players not linked) gives a 10-digit code (click to copy) for `/verify code:` in Discord; `/unverify` (shown only to linked players) removes the link. The command tree is refreshed when the state changes. They replace `/link` and `/unlink` |
| Moderation | `/ban`, `/tempban <player> <30m\|2h\|7d>`, `/kick`, `/warn`, `/mute [duration]`, `/unmute`, `/unban` (also `/polarcraft:<name>`), permission `polarcraft.moderate`. Applied here at once, sent to PolarManager (kept while it is unreachable), enforced wherever the person is linked. Bans and mutes from anywhere are stored in `players.json` and enforced at login |
| Ranks | Discord ranks → permission nodes (`ranks:` in `config.yml`) |
| Status | `server_status` heartbeat every 30 s (players online/max and names, TPS on Paper, uptime, game version) |
| Console | console host for `/server console` in Discord: runs the command as the console and returns its output |
| No OP | `/op` is blocked (players, console, RCON, Discord console by the word `op`, `/execute run`; a trusted console can still do other harmful things); ops are removed at start and every 5 s (logged). `/polartool gamemode\|tp\|give\|time\|weather\|whitelist` with `polarcraft.tool.<name>` replaces it; arguments are strictly checked, command blocks cannot be given. `allow_op: true` is the escape hatch |
| Admin | `/polarcraft status`, `/polarcraft reload` (`polarcraft.admin`) |

Not in this release (design phase M4): saved locations, the anti-grief log with `/inspect` and
`/rollback`, LuckPerms groups.

## Build and test

```sh
cd polarbridge && ./gradlew build     # core, bukkit, velocity; fabric/ and neoforge/ are separate builds
```

The jars are `<module>/build/libs/PolarBridge-<platform>-<version>.jar`. The tests cover the protocol against the
fixtures that `kt/polar-proto` (ProtoTest) decodes strictly, the token file checks,
durations, the backoff, `players.json`. `ManagerClientE2ETest` (login, a link code, reconnecting after a restart, a refused token) runs the Kotlin PolarManager jar: build it first with `./gradlew :polarmanager:shadowJar` in the repository root (the test is skipped without it).

## Install

`deploy/deploy.sh` builds the jar on the workstation and ships it; on the server
`sudo ./deploy/games/install-polarbridge.sh mc1` puts it into the server's `plugins/` folder (as
`polargame`). See `docs/games.md`.

## Personal data

`players.json` holds Minecraft UUIDs with bans/mutes in force (removed when lifted or expired)
and Discord rank names of linked players. Linking itself is stored by PolarManager.
