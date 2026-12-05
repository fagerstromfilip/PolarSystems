# PolarScript: Stormworks dedicated server addon

Stormworks: Build and Rescue server script in Lua: vehicle ownership and limits, anti-lag,
anti-steal and PvP settings, a wallet/economy, cargo jobs, moderation (`?warn`, escalating to kick
and ban), a profanity filter, teleport/repair/refuel tools, map markers and an on-screen UI. Players
use `?help` in chat for the command list. Optional Discord link through PolarManager.
AGPL-3.0-or-later, part of [PolarSystems](../README.md) ([website](https://www.polarsystems.net),
[docs](https://docs.polarsystems.net)). **Status: testing.**

| Path | What |
|---|---|
| `script.lua` | the addon (CONFIG table at the top) |
| `playlist.xml` | the addon's playlist (locations, cargo components) |
| `tests/suite.lua`, `tests/simlib.lua` | the test suite on a simulated server (`lua tests/suite.lua script.lua`) |
| `tests/sim.lua` | a scripted walk-through of one simulated session |
| `tools/pads.json` | cargo platforms found by the (not imported) asset tools; used by the suite |

The creations the playlist spawns (`vehicle_*.xml`, about 25 MB) are not in the repository;
they stay in the server's addon folder. The suite skips the tests that inspect them when they
are missing.

## PolarManager link

With `HTTP_ENABLED = true` and `HTTP_TOKEN` set, PolarScript talks to PolarManager through its
Stormworks shim on `127.0.0.1:HTTP_PORT` (Stormworks only allows `server.httpGet` to
localhost). Protocol: [PolarManager README](../kt/polarmanager/README.md).

- **Poll** (`HTTP_POLL_SEC`, default 2 s): one request carries up to 32 queued events up and
  brings commands down. Events: chat, join/leave, `?warn`/`?ban`/`?unban` and the automatic
  kicks/bans, `?link`/`?unlink`, a status heartbeat (`HTTP_STATUS_SEC`), console output, save
  answers. Commands: chat from Discord and Minecraft (shown as `[Discord] Name` /
  `[Minecraft] Name`), ban/tempban/unban/kick/warn/mute/unmute from anywhere, link codes and
  results, Discord ranks (the `HTTP_BOOSTER_RANK` tag), console commands (`say`, `players`,
  `status`, `save`) and save requests from `polar-game-stop`.
- **Lists** (`HTTP_LISTS_SEC`, default 60 s): the verified (linked to Discord) and admin Steam
  ids. A failed request keeps the previous list.
- **Reliability:** a poll without a reply (`HTTP_TIMEOUT_SEC`) or with an empty one
  (PolarManager down, wrong token, rate limited) is sent again; a batch PolarManager refuses as
  malformed is dropped instead of looping. Names and text are cleaned so one odd player name
  cannot make a whole batch invalid.
- **Moderation** from Discord or Minecraft is enforced here and not reported back; bans are
  kept in `g_savedata.bans` so they hold while PolarManager is down. Tempbans and mutes last for
  the session; PolarManager sends whatever is in force again when a player joins.
- **Mute:** Stormworks cannot hide chat, so a muted player's chat is simply not relayed.

`HTTP_TOKEN` is the token `deploy/polarmanager/install.sh` writes to
`/srv/polar-games/stormworks/polarmanager.token`. It is copied into the addon on the server
(`docs/games.md`, section 4.4) and never committed; the repository copy has `HTTP_TOKEN = ""`
and `HTTP_ENABLED = false`.

## Tests

`cd crates/polarscript-tests && cargo test` runs the suite in a vendored Lua 5.4 (no system Lua
needed). The flows between the real `script.lua` and PolarManager (chat both ways, the link
flow, a Discord ban and unban, an in-game warn, the save round trip, a bad token) are covered by
the Kotlin `ServerTest` in `kt/polarmanager`.

## Origin

Imported from `Polar-Systems/PolarScript` (commit `934ab2a`, 2026-07-15) and updated from the
owner's working copy on 2026-10-23, where it had no license; from the import on it is
AGPL-3.0-or-later like the rest of PolarSystems. The old Python relay (`relay.py`, `bot.py`) is
retired; PolarManager replaces it.
