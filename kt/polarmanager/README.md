# PolarManager: self-hosted Minecraft & Stormworks server manager

The PolarSystems hub. It starts, stops and restarts game servers through systemd (Linux), relays
chat between them and Discord (scanned by `polar-scan`), and stores identities, account links and
moderation history. It connects PolarBot (Discord), [PolarBridge](../../polarbridge) (Minecraft) and
[PolarScript](../../polarscript) (Stormworks). AGPL-3.0-or-later
([website](https://www.polarsystems.net), [docs](https://docs.polarsystems.net)). **Status:** in use
on Linux; the user documentation on the docs site is not written yet.

Build with `./gradlew :polarmanager:shadowJar` in the repository root; install with the installer
from the [download page](https://www.polarsystems.net/download). Protocol: the
[`polar-proto`](../polar-proto) module, JSON schema in
[`polar-protocol-v1.json`](../polar-proto/schema/polar-protocol-v1.json).

```
polarmanager [--config /etc/polarmanager/config.toml] [--list-clients [--json|--plain]]
```

`--list-clients` prints a table of the configured clients (NAME, KIND, GAME, CONNECTED / LAST SEEN from
the event log, CAPABILITIES) and exits; `--json` prints an array of objects; `--plain` prints one
tab-separated line per client (`name kind game credential`), which `deploy/polarmanager/install.sh` uses
to create a token for every client in the config. It never reads a token.

Exit status 78 (EX_CONFIG) for a bad config or a missing/weak token, so the unit's
`RestartPreventExitStatus=78` stops a restart loop.

## Configuration

See [`config.example.toml`](config.example.toml). Unknown keys are errors; keys named
`token`, `secret`, `password` or `api_key` are refused anywhere in the file.

* `[server] bind` must be loopback unless `allow_non_loopback = true` (WireGuard only). The
  default `127.0.0.1:8080` is PolarScript's `HTTP_PORT`; the WebSocket and the Stormworks shim
  share the listener.
* `[[clients]]`: `name`, `kind` (`bot | polarcraft | polarscript | admin | web`), `capabilities`,
  `token_credential`, `game` (required for PolarCraft/PolarScript), `rate_per_sec`,
  `rate_burst`. A capability a kind may never hold (PolarScript `console`, PolarCraft
  `server_control`, anyone but the bot and `web` `link_confirm`) is a config error. A `web` client (PolarWeb) may hold exactly `server_read`,
  `server_control`, `link_confirm` and `link_remove`; `link_remove` exists for `web` only; `server_read` for `web` and the bot (`/server setup` lists the games).
* `[[games]]`: `id`, `kind` (`minecraft | stormworks`), `unit` (default
  `polar-game@<id>.service`; any other unit is refused), `auto_restart`, `[games.health]`
  (`none | tcp | heartbeat`), `[games.restart_limit]`, `admin_ranks` (Stormworks).

### Tokens

Each client has its own random token (32..256 printable ASCII; the deploy uses 64 hex
characters). PolarManager reads it from the systemd credential named by
`token_credential` (`$CREDENTIALS_DIRECTORY/client_<name>`), or from the environment
variable `POLARMANAGER_<CREDENTIAL>` in development. Tokens are not kept in memory: each one
is replaced at startup by its HMAC-SHA256 under a random per-process key and checked with
`ring::hmac::verify` (constant time); unknown names are checked against a dummy tag.

### systemd D-Bus

Game servers are separate units; PolarManager calls `StartUnit`, `StopUnit` and
`RestartUnit` (mode `replace`) on `polar-game@<id>.service` and reads state with
`ListUnitsByNames` (no authorization needed). The service user needs a polkit rule
allowing exactly those three methods on `polar-game@*.service`. Nothing else is called.

## Protocol in short

WebSocket `GET /v1/ws`. Every frame is one JSON envelope
`{"v":1,"id":"…","type":"…","from":"<client name>","data":{…}}`, at most 64 KiB.
Decoding is strict (unknown fields/types, wrong version, over-long text are errors).

1. First frame within 10 s: `hello {kind, token, capabilities, software}`. Bad or missing
   token, unknown name or wrong kind → `error {code: auth_failed}` and close.
2. `welcome {capabilities, heartbeat_secs, game}`: granted = requested ∩ configured.
3. The manager pings every `heartbeat_secs`; silence for 3 intervals drops the client.
   A newer connection of the same client replaces the older one.

Per message the manager checks: `from` is the authenticated client, the capability for the
type, the `origin` matches the client's platform (bot → `discord`, PolarCraft →
`minecraft`, PolarScript → `stormworks`, web → `web`), game clients only talk about their own `game`.
Rate limits are token buckets per client name (they survive reconnects).

| Type | Sender → receivers |
|---|---|
| `chat` | game → bots (author expanded with linked accounts); bot → `game` or all games. Scanned first: blocked chat becomes `scan_report` → bots |
| `player_join` / `player_leave` | game → bots; on join, bans/mutes in force are sent back as `moderation` |
| `moderation` | any side → stored once (case id) → `moderation_result` to the sender, `moderation` with the full linked identity to everyone else |
| `link_request` → `link_code` | game → manager → game (10 digits, 5 min, single use) |
| `link_confirm` → `link_result` | bot → manager → bot and the game that asked |
| `unlink` → `link_result` | a client unlinks one account of its own platform |
| `ranks_update` | bot → stored → games |
| `server_control` → `server_status` | bot/admin/web → systemd → sender (audit-logged); `status` needs only `server_read` (web, bot), the rest `server_control` |
| `server_create` / `server_set` / `server_icon` → `server_status` | bot (`server_create`: create; `server_control`: set, icon) → request file for the root helper `polar-game-create` → the answer carries `message` (the refusal, or `starting` for create/set; none for a good icon, whose `iconHash` is set). `server_set` changes the Paper `version` or the release `channel`; a channel renames the game (`mc3` ↔ `mc3-staging`) and the answer's `channel` names the target. Icons are re-validated and re-encoded to 64x64 PNG here (≤ 2 MB in, ≤ 4096 px, ≤ 64 KB out) |
| `server_status` | game heartbeat → bots (the manager fills `channel`, `version`, `iconHash` where the game left them out); supervisor events → bots |
| `console_command` / `console_output` | bot/admin → the game's `console_host` → back to the issuer (audit-logged) |
| `games_list` → `games` | web, bot (`server_read`) → `[{id, kind, state}]` of every configured game |
| `log_tail` → `log_lines` | web (`server_read`): the last 1..500 lines of a configured game's journal, secrets masked; fewer if they don't fit one 64 KiB frame; `not_found` for an unknown game |
| `link_remove` → `link_result` | web (`link_remove`): removes one game account (`minecraft` or `stormworks`) from the person of `discord_id`; audit-logged; `error not_found` when that person has no such link |
| `my_data` → `my_data_result` | web (`link_remove`): `links` (`platform`, `account`, `linked_at`) and `moderation` (`action`, `reason`, `at`, `expires_at?`) of the person of `discord_id`, newest 64 records; empty lists for an unknown id |
| `ping` / `pong`, `error` | anyone |

Retention: moderation history and the audit log are purged after 180 days (hourly job),
except bans/tempbans/mutes still in force; expired link codes are deleted.

### Pairing with a PolarBot

`polarmanager link bot|server [--local | --bot wss://URL] [--grant LIST] [--console] [--name N]`, `links` and `unlink [ID]` pair this
manager with a Discord server (`/link polarmanager` there). The manager dials out (`wss://bot.polarsystems.net/v1/manager`, or
`ws://127.0.0.1:8790/v1/manager` with `--local`), so no port is opened. The bot makes a one-time code (60 bits, 10 minutes, single use,
checked only by the bot); an Admin redeems it in Discord, the owner confirms the Discord server's name here, and this side makes the
256-bit token (`/var/lib/polarmanager/links/<id>.json`, 0600; the bot keeps only its SHA-256). A paired bot is a client `link-<id>` of
kind `bot` with exactly the granted capabilities (default `chat`, `server_read`, `server_control`, `link_confirm`, `ranks`; `console` only with `--console`, `moderate`
only with `--grant ...,moderate`). `link_confirm` and `ranks` let the bot link game accounts and deliver the Discord staff ranks (Admin/Moderator, from the member's real roles) that give PolarBridge players their tools without OP; a link made before 0.8.0 that holds exactly the old default gets both when it next connects (so no re-pairing is needed). `[pairing] max_guilds` (default 8) caps the links. A bot that no longer knows a link answers
`link_denied` and the manager deletes it; `unlink` tells a connected bot. Pairing, link up and removal are in the audit log.

### The event log

`polarmanager log [--client NAME] [--since 30m|12h|7d] [--limit N]` (run it with `sudo`) prints the manager's event log, oldest first, secrets
masked: clients connecting and disconnecting (with peer, software, capabilities), console commands and server control with who ran them, moderation,
server state changes by the supervisor, and chat when `[events] chat = 1` (off by default: chat is personal data). It is the audit log, kept
as long as `[retention] days` (chat lines: `[events] chat_days`, default 30). Console commands are masked by pattern (`password=...`, tokens); a secret typed
as a bare argument (`login hunter2`) cannot be recognised, so do not put such commands through the console. Following (`--follow`) and export come later.

### Game logs

`log_tail` runs `journalctl -u polar-game@<id>.service -n <lines> -o cat --no-pager` (fixed arguments, no shell, only
`polar-game@` units, 5 s timeout, output capped). The service user needs `SupplementaryGroups=systemd-journal`
(already in `deploy/polarmanager/polarmanager-jvm.service`). Every line is cut to 2000 characters and passed through
`mask()`: Discord token shapes, `token|password|passwd|secret|api_key` `=`/`:` values and `Authorization:` credentials
become `[hidden]`. Masking is best effort; it is no reason to put secrets in game logs.

### The web client

A `web` client may carry `allowed_discord_ids = [...]`: `link_confirm`, `link_remove` and `my_data` for any other
Discord id are answered `forbidden` and audited (`web_denied`). It is required (and non-empty) for a client whose name
ends in `-testing`, so a staging site can only touch its owner's identity.

The manager cannot verify the person behind a `discord_id`: it trusts the `web` client completely. PolarWeb must take
the `discord_id` of `link_remove`, `link_confirm` and `my_data` only from the user's verified session, never from a
request parameter. `link_remove` and `my_data` are powerful for that token (they unlink accounts and read moderation
history of any Discord id), so treat it like the bot's. `link_remove` is refused (`forbidden`) while a ban, tempban or
mute is in force for the person or the account, because unlinking would lift it in game.

PolarWeb connects as a client of kind `web`. It never receives chat, moderation or scan reports (those go to the
bot), and it cannot reach the console. Without `server_control` (the `web-testing` example) it can read but not
start, stop or restart anything.

## Stormworks HTTP shim (PolarScript)

PolarScript can only `server.httpGet(port, path)`, so it uses
`GET /stormworks/v1/<endpoint>?token=<token>&…` with `text/plain` replies. Format details
are in [`Shim.kt`](src/main/kotlin/net/polarsystems/manager/shim/Shim.kt).

**Risk:** the token is in the query string. It never leaves the machine (the shim answers
loopback peers only, the unit is localhost-only) and PolarManager never logs URLs, but
anyone who can read PolarScript's config on the server can use it. Give the PolarScript
client only the capabilities it needs; a leaked token can at most act as PolarScript on
its own game server.

| Endpoint | Purpose |
|---|---|
| `verified` | Steam ids linked to Discord, one per line (old `/verified` format) |
| `admins` | Steam ids whose person holds one of the game's `admin_ranks` (old `/admins` format) |
| `warn&steam_id=&reason=[&by=]` | shared warning; replies `ok` |
| `poll[&events=<batch>]` | sends events (chat, join/leave, warn/kick/ban/mute, link, unlink, status, console_output, saved), replies `v=1` + pending commands |
| `save` | queues `t=save` for PolarScript's next poll, replies `ref=<id>`; used by `polar-game-stop` before it ends Wine |
| `save_status&ref=` | `pending`, `ok`, `failed` or `unknown` |

### PolarScript's side

`polarscript/script.lua` speaks this protocol (see `polarscript/README.md`): events queued as
records `t=chat&steam_id=…&name=…&text=…` (values with `urlEncode`), joined with `\n`, polled as
`/stormworks/v1/poll?token=<token>&events=<urlEncode(batch)>` every 2 s; the reply lines are
applied with a small `k=v&…` percent-decoder; the lists are fetched with `&v=1`. Each poll
counts as PolarScript's heartbeat for the `heartbeat` health check.

## Not in M1

* RCON fallback for Minecraft console commands (the `rcon_<id>` credential is not read yet);
  console commands need a connected `console_host` (PolarCraft).
* Admin HTTP API beyond the `admin` WebSocket client kind.
