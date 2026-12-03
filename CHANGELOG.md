# Changelog

All notable changes to PolarBot. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow [Semantic Versioning](https://semver.org/) (before 1.0, a minor bump may change behaviour).

Every release gets an entry here before it is deployed. The bot shows its version, commit and build date in `/about` and in the startup log, and announces a new version in each server's log channel.

## [Unreleased]

### Added
- **Everything on a game server is logged** (PolarBridge, PolarScript, PolarManager, PolarBot): new additive protocol message `game_event` (capability `presence`). PolarBridge reports deaths with cause, advancements, player commands (`events.commands`; credential and private-message commands such as `/login`, `/register`, `/msg` are never sent, and PolarManager drops them again), dimension changes, kicks, server start/stop/crash and, on Velocity, server switches. PolarScript sends death, respawn, command word, vehicle and start events. PolarBot posts each as an embed in `#logs-<id>` (deaths and advancements also as small cards in `#chat-<id>`); `/server logs` has a toggle per group (`commands` is off by default).
- **PolarManager logs everything it does**: connections, every request and its result (`request`, `request_refused`), game events, state changes, backups, errors. Kept `[events] days` = 7 by default (admin `server_control` entries keep `[retention] days`). `polarmanager log --follow` prints new entries live; `--export FILE` writes a new owner-only file.
- **Debug mode**: `polarmanager debug on|off|status` (or `[log] debug = true`) also logs every protocol frame and action as `debug_*` entries. Very spammy: kept 24 hours and 100000 entries at most, so the disk cannot fill; secrets and credential commands are masked, chat text only when `[events] chat` is on.
- **Backups can never fill a disk**: `[backup] dir` (chosen at install: the disk with the most free space, e.g. `/srv/polar-backups`; old archives are moved there safely), a free-space guard before every write (size × 1.2 + `[backup] reserve_gb`, default max(10 % of the disk, 5 GB); a skipped target alerts in the event log and keeps its older archives), partial archives deleted on a full disk, and `[backup] max_total` (default 25 % of the disk, oldest first, newest per target kept). `server set` / `polarmanager update NAME` refuse while their backup cannot be made; `--no-backup` proceeds without one.
- **PolarBridge warns on test channels**: a server whose name ends in `-staging`, `-nightly` or `-rawhide` tells every player on join "This is a STAGING test server: it is not stable, things may break and data may be reset." (channel name in it); stable servers show nothing.
- **Discord `/verify` and `/unverify`** replace `/link game`: `/verify code:<10 digits>` finishes the link the game started (PolarBridge now tells players to use it), `/unverify` removes the link of your Discord account. `/link` keeps only `polarmanager` (Admin), so it is no longer shown to everyone.
- **A Java package upgrade no longer blinds the services**: the PolarManager, PolarBot and PolarWeb units start the JVM with `-Djdk.lang.Process.launchMechanism=VFORK` (no `jspawnhelper` version check), and if a subprocess still cannot be started because Java was upgraded under the running process (`jspawnhelper` / "Incorrect Java version"), PolarManager and PolarBot log it once and exit with code 75 so systemd restarts them. Units are re-installed by the install scripts; run them (or edit the `ExecStart=`) once.
- **`polarmanager update NAME|all`**: `update` for a game server made by `polarmanager server create` refreshes its PolarBridge from its channel (like `server set ID --channel CH`); PolarInstall instances behave as before; unknown names and missing arguments print a message (it used to exit silently with code 2 when no PolarInstall instance was recorded). `update all` updates every instance and game server one at a time and prints a summary.
- **Staff tools without OP** (PolarManager, PolarBot, PolarBridge): the default pairing grant now includes `link_confirm` and `ranks`, so a bot paired with `polarmanager link` can link game accounts (`/link`) and deliver the Discord staff ranks (`admin` for Admin/owner, `moderator` for Mod, from the member's real roles). PolarBot sends them after a successful `/link` and whenever a staff role is gained or lost; PolarManager also sends a player's ranks on every join. PolarBridge refreshes the player's command tree (Paper `updateCommands()`, Fabric/NeoForge `sendCommands`) so `/ban`, `/warn`, `/kick`, `/polartool` appear or vanish at once (Velocity has no per-player refresh: a rank change shows after the player reconnects). A link paired before 0.8.0 with exactly the old default (`chat,server_read,server_control`) gets `link_confirm` and `ranks` when it next connects: no re-pairing. One whose owner narrowed the grant keeps it; add the two with a new `polarmanager link ... --grant`.
- **PolarBridge `/verify` and `/unverify`** replace `/link` and `/unlink` in Minecraft (the old names are gone): a player not linked to Discord sees only `/verify` (the code, click to copy), a linked player only `/unverify`; the command tree refreshes when the state changes (from the `identity` of `ranks_update`: the manager names the Discord account only for a linked person, and sends it on every join and when a link or unlink happens). Nodes `polarcraft.verify`/`polarcraft.unverify` are granted by PolarBridge by state.
- **PolarBot `#status` charts are dark** (Discord dark-mode background, light text and grid, coloured lines).
- **`polarmanager server admin add|remove ID PLAYER [admin|moderator]` and `server admin list ID`**: gives a Minecraft name a local rank on one server (stored in the manager database, migration `0002_server_ranks.sql`), so a fresh server has an admin before anyone links. Applied at the player's next join; matches the name (Minecraft servers only), so only use it on online-mode servers. Audit-logged. Discord ranks are now kept per sending bot link, and a link or unlink also updates the game at once.
- **PolarBot, `/server address`** (Admin, needs `server_create`): sets the address players join a server on (`host[:port]` or `none`); it shows on the `#status` card. **`#status` refreshes every 20 s** by default (`[game] status_refresh_secs`, 15 to 300).
- **Upgrade order (0.8.0 protocol additions)**: upgrade PolarManager first, then PolarBridge and the bot. 0.7.x peers reject unknown fields, so a 0.8 bridge or bot sending the new `server_status` fields (`uptime_secs`, `player_names`, `version`, `channel`, `icon_hash`, `address`) to a 0.7.x manager is refused. From 0.8.0 on, `server_status` ignores unknown fields (forward compatible).
- **`server_set`, `server_icon` and `server_address` need the `server_create` capability** (not `server_control`, which every bot gets by default): changing a server's version or channel runs other code in its JVM. Pair the bot with `--grant chat,server_read,server_control,server_create` to use `/server version|channel|icon|address`; without it the manager answers "not allowed to send `server_set` (the client needs the `server_create` capability ...)".
- **`polarmanager server set ID --address HOST[:PORT]|none`** and message `server_address`: the address players join on (hostname, IPv4 or IPv6, port 1..65535, at most 64 characters), shown in every `server_status` (`address`). Kept in `/var/lib/polarmanager/create/addresses/` (no root), follows a channel rename, audit-logged.
- **Helper fixes (`polar-game-create`)**: `running` is written as soon as a request is taken (so the manager refuses a second one meanwhile) and a request queued meanwhile is no longer deleted; an unfinished rename is undone at boot (the path unit also fires on the journal); a rename makes a second backup under the new name (`polar-backup one game-<new>`) so `backup restore game-<new>` works; a failed rename after a version change puts the old Paper jar back; oversized requests and icons are refused before they are moved into `/run`; `--icon FILE` unreadable by the user polarmanager says so.
- **`polarmanager server set`** (PolarManager): change a server's Paper version (stop, backup, swap the jar, start; world and config stay), its release channel (renames it `mc3` <-> `mc3-staging`/`-nightly`/`-rawhide`, undone if a step fails) or its icon (checked, cropped to a square, 64x64 PNG); `server create` takes `--channel` and `--icon`. Done by the root helper `polar-game-create` after it checks the request again; `polar-backup one` makes the backup first. Discord's `/server version|channel|icon` use the same messages (`server_set`, `server_icon`).
- **Game servers, tidier in Discord**: one category per kind of game (Minecraft, Stormworks) with one shared `#status` (an embed per server, edited in place: state, players with names, TPS, uptime, version and a chart of the last hour) and `#chat-<id>`, `#logs-<id>`, `#console-<id>` per server. `/server setup` moves channels of the old per-server layout (nothing is deleted). Joins and leaves also show in `#chat-<id>` as the player (`/server logs event:chat-joins`, on by default). New `/server version`, `/server channel` and `/server icon` (Admin), and `channel:` and `image:` on `/server create`; icons are checked, cropped square and scaled to 64x64. PolarBridge reports TPS, uptime, version and player names.
- **Game servers in Discord** (needs PolarManager): `[manager] url` in the bot's config and the `polarmanager_token` credential connect PolarBot to it. `/server setup` creates a category per game with `#console` (Admins only: messages are run as console commands, the answer is masked), `#logs`, `#chat` (two-way live chat) and `#status` (one updated message); run it again to repair, `/server remove` unlinks. `/server status|start|stop|restart` and `/link`. Migration `0011_v080.sql` (`game_channels`). The manager's `bot` client needs the `server_read` capability.

### Fixed
- **PolarBot, game servers**: a game served by a paired link is no longer also polled and shown through the `[manager] url` connection (it was polled over both); PolarManager logs the bot's internal `tps`/`version` polls at DEBUG instead of INFO (they filled the journal every 20 s).
- **PolarBot, game servers**: `/server channel` moves the server's channels, messages and icon to the new id (also when only the games list shows it later); `/server create` keeps its icon under the id the manager answers with; icons over 8 million pixels are refused and at most two are decoded at once; confirm buttons are capped per Discord server (the oldest go first) instead of all being wiped. PolarBridge sends status extras only when there is something to send.
- **PolarBot, `#status`**: setup and startup delete the bot's own stray messages in the shared `#status` (leftovers of older versions) and keep exactly one card per server; a deleted card is posted again at startup too. Minecraft cards say "TPS: n/a (update PolarBridge)" when no TPS is reported, uptime counts from the first sighting when the bridge sends none, and the cards and game log embeds use plain English "Updated HH:MM:SS UTC" text instead of Discord's locale-dependent timestamps.
- **PolarBot, `#chat`**: the webhook's avatar is the player's head by Minecraft UUID (by name if there is no UUID), and joins and leaves are small embeds with the head ("Name joined the game"); only normal chat goes through the webhook.
- **PolarBot, status cards for older bridges**: the card always has a Players and a TPS chart ("no data yet" when empty). When a running Minecraft server reports no TPS or version (PolarBridge 0.7.x), the bot reads them with the console commands `tps` (once per refresh) and `version` (every 30 minutes), quietly: nothing is posted to `#console` or `#logs`, and it backs off after failures or without the console grant. A field from the bridge always wins; the card says "n/a" only when both fail.
- **PolarBot, status polish**: the card's charts have their own titled panels with axes, ticks and filled lines (Paper Classic colours, drawn at 2x); the `version` fallback reads Paper's multi-line answer (`(MC: x)`, else the API version, else the Paper version) and asks again when it only says "Checking version"; an identical join or leave of one player within 5 s is shown once.

## [0.7.1] - 2026-11-17

### Fixed
- PolarManager refused to start on an existing database ("migration 1 was previously applied but has been modified"): a comment in the released migration `0001_init.sql` had been edited. The file is restored byte for byte, and `deploy/tests/migrations-frozen.sh` now fails if any released migration changes.

## [0.7.0] - 2026-11-17

**One version for every component.** From 0.7.0 a release bumps PolarBot, PolarManager, polarweb, PolarInstall (terminal and window app), PolarBridge (every adapter), PolarScript and the `polar-*` modules to the same number (the `VERSION` file; `install/tests/versions-test.sh` fails a release build if any artifact reports another). This first release collects everything since 0.4.0: the PolarBot 0.5 and 0.6 features that never reached stable, PolarInstall, the game stack, polarweb and the tuning settings.

**Before you update:** this release adds the database migrations `0009_v050.sql` and `0010_v060.sql` (see PolarBot below); older PolarBot versions cannot start on a migrated database, so keep the backup `install.sh` makes.

### PolarBot (the 0.5 and 0.6 work)

The first feature release on Kotlin: channel tools, raid mode, moderator notes, your own scam phrases, a weekly report, `/check` for everyone with reading of screenshots, and a "log everything" mode.
**Before you update:** this release adds database migration `0009_v050.sql`. **PolarBot 0.4.0 cannot start on a migrated database**, so going back to 0.4.0 needs the database backup `install.sh` makes before installing 0.5.0, together with `polarbot.jar.prev` (see the rollback page on docs.polarsystems.net). `install.sh` keeps only the 10 newest backups: copy that one somewhere safe. **Optional:** `sudo apt install tesseract-ocr` on the server lets `/check` and `/scanner analyze` read the text in screenshots (the English data is part of the package); restart PolarBot afterwards. Without it everything works on text only.

#### Added
- **`/purge amount: [user:] [contains:] [bots:]`** (Moderator): deletes up to `amount` (1 to 100) of the newest messages in the channel, optionally only a user's, only those containing some text, or only bots'. It looks through the latest 500 messages; pinned messages and messages older than 14 days are never deleted (Discord cannot bulk delete those) and you are told how many were skipped. The audit log and the log channel (level 2 or higher) record who did it and how many, never the deleted text; nothing is stored.
- **`/slowmode seconds: [channel:]`** (Moderator): 0 to 21600 seconds.
- **`/lock [channel:] [reason:] [server:]` and `/unlock [channel:] [server:]`** (Moderator): stop `@everyone` from sending messages, creating threads and adding reactions in a channel, or with `server:True` in every text, announcement, forum and media channel PolarBot can manage. Moderator-level roles and the bot keep access. What the permissions were is stored, and `/unlock` puts it back exactly, also after a restart. `/unlock server:True` restores only what a server lock locked; channels locked one by one stay locked until you unlock them. Voice channels are not locked.
- **Raid mode** (`/raid on|off|status|settings`): PolarBot alerts the staff role in the log channel (also at log level 0) when 10 or more members join within 60 seconds; accounts younger than 7 days count double. `/raid settings joins: window: auto-lock:` changes the numbers (Admin). **Locking the server automatically is off by default**: the alert then has *Lock server* and *Dismiss* buttons; with `auto-lock:True` the server is locked at once and the alert has *End raid mode*. `/raid on` and `/raid off` (Moderator) switch it by hand. Ending raid mode restores the channels it locked. Raid mode survives a restart.
- **Moderator notes** (`/note add|list|remove`, Moderator): notes of up to 1000 characters about a member, shown in `/lookup` (count and the three latest). **New personal data**: a note is kept 180 days like the punishment history, the member can see notes about them with `/privacy my-data`, and they are not deleted on request earlier because they are moderator records. The log channel gets the note's id, not its text.
- **Your own scam phrases** (`/scanner phrase add text: weight:`, `remove`, `list`, Admin): up to 50 per server, weight 1 (a little) to 5 (as much as the strongest built-in phrase). They only add to a score (together at most as much as one critical phrase, so a custom phrase alone does not reach the default log threshold of 60) and are matched like the built-in ones (whole words, ignoring case, punctuation and look-alike letters). A phrase needs a word of at least 4 characters or two words, and cannot equal a built-in phrase.
- **Weekly report** (`/config weekly-report enabled:`, Admin, on by default): every Monday at 09:00 UTC an embed in the log channel with last week's counts: messages flagged and acted on, punishments (bans, unbans, kicks, timeouts, warnings) by kind and by moderator, notes added and raids detected, compared with the week before. Counts only, never message text. Needs a log channel and log level 1 or higher (log everything counts as 10).
- **`/check text: image:`** and the message command **Check with PolarBot**, open to everyone, also in DMs with the bot and (with user install) anywhere: rates a text or a screenshot with the scanner's rules and tells only you, in plain words, how likely it is a scam, why and what to do. It uses no server's settings, lists or phrases. Five uses a minute per person. Nothing you send is stored.
- **Reading screenshots** (needs the `tesseract-ocr` package): `/check` and `/scanner analyze` read the text in an image and check it too; `/scanner analyze` shows it in a "Text in image" field. One image is read at a time on the whole bot (a few more wait, then "try again shortly"), at most 8 MB and 3000 x 3000 pixels, up to three images per request, 10 seconds each. The live scanner does not read images. The image and its text are not stored or logged.
- **`/config log-everything enabled:`** (Admin, off by default): logs at level 10 whatever the log level is, and also posts the full text of every message and edit (long messages over up to four embeds), attachment names, sizes and links, embeds, stickers and polls, PolarBot's own messages and actions, and the name, channel and IDs (never the contents) of every other Discord event. It never logs the log channel itself and never pings. **It produces a lot of posts and copies your members' messages into the log channel**: keep that channel staff-only and say so in your server's privacy notice. When posts pile up the oldest are dropped. Messages from other bots or webhooks without any text (embed-only posts, such as another logging bot's log) are skipped, so two logging bots cannot copy each other forever.
- `/help` lists the new commands, `/help topic:` Permission levels names them, `/privacy info` mentions `/check` and log everything. The documentation site has pages for all of this.

- **PolarInstall**, an installer that needs nothing installed first: one line in a terminal (`curl -fsSL https://get.polarsystems.net/install.sh | sh` on macOS and Linux, a PowerShell line on Windows 10/11 as Administrator) downloads a pinned Java runtime and the installer, checks them against SHA-256 sums, and installs PolarBot as a service that starts with the computer (a systemd unit on Linux, a LaunchDaemon on macOS, a Scheduled Task on Windows); PolarManager can be chosen on Linux. A menu (Recommended, Everything, Custom, Express, Plan), `--plan` (prints the commands, changes nothing), `--components`/`--token-file`/`--yes` for unattended installs, `--uninstall [--purge]`. Releases are built by CI on a `v*` tag and mirrored to get.polarsystems.net. The token is never on a command line; on macOS and Windows it is stored as a file readable only by the service account and administrators (not encrypted); on Linux it is encrypted with `systemd-creds`. Releases are checked with SHA-256 sums; signatures are still to come. See the documentation site, *PolarInstall*.
- **PolarInstall window app**: a wizard with a window (Recommended, Everything, Custom, Express, *Show the commands only*, token entry, uninstall) as five downloads with their own Java runtime: `PolarInstall-windows-x64.zip`, `PolarInstall-macos-arm64.zip`, `PolarInstall-macos-x64.zip`, `PolarInstall-linux-x64.tar.gz` and `PolarInstall-linux-aarch64.tar.gz`. They are not signed, so Windows SmartScreen and macOS Gatekeeper ask for a confirmation on first run (see the documentation site, *The window app*). On Linux the app offers a menu entry; the Windows build under Wine points to the Linux archive. Releases now hold 12 files. The bootstrap scripts detect the operating system, CPU and Linux distribution themselves, and `install.ps1` now asks for administrator rights (UAC) itself instead of stopping.
- `deploy/install.sh` and `deploy/polarmanager/install.sh` (Linux) gained `--token-file`, `--no-oauth` (the OAuth credentials become optional), `--config-template`, `--uninstall [--purge]` and a fallback to a bundled Java runtime in `/opt/polarsystems/jre` when `/usr/bin/java` is older than 21; behaviour without the new options is unchanged. New `deploy/linux/deps.sh`, `deploy/macos/install.sh` and `deploy/windows/install.ps1`.

- **Game servers through PolarInstall (Linux)**: `--components minecraft,stormworks` (or *Custom* in the menu and the window app) installs PolarManager if needed, a Paper Minecraft server with **PolarCraft**, and a Stormworks dedicated server under Wine with **PolarScript**, each as a `polar-game@` systemd service registered with PolarManager and given its token. The installer never accepts the Minecraft EULA for you (it prints the one command) and cannot download the Stormworks server files (Steam); it tells you where to put them. A Java 25 runtime is copied from the installer when the system has none. New scripts `deploy/games/register-game.sh` and `install-stormworks.sh`; `install-paper.sh --jre`; `install-polarcraft.sh` takes a jar path; the deploy tarball now holds `polarcraft/PolarCraft.jar` and `polarscript/`.

#### Changed
- PolarScript no longer fails on Lua 5.5 (a loop variable was assigned to); Stormworks itself runs Lua 5.3, so nothing changes in the game.
- `/scanner analyze` now reads an attached image for text (when `tesseract-ocr` is installed) instead of checking only its file name and type.
- The `/help` overview shows the Fun commands on one line so that the whole list fits in one message.

#### Known limits
- `/purge` never deletes messages older than 14 days or pinned ones. `/purge`, `/slowmode`, `/lock` and raid mode are recorded in the audit log and the log channel but not in `/modlog` or `/lookup`.
- The weekly report is claimed before it is posted: if Discord refuses the post, that week's report is lost rather than sent twice.
- Custom scam phrases are matched with look-alike letters folded (full-width and similar forms) but not across alphabets: a Cyrillic "а" does not match a Latin "a".
- Image reading is English only and one image at a time; a very busy bot answers "try again shortly".


### PolarBot, the 0.6 work: welcome messages, role menus, tickets, status page


**Before you update:** this release adds database migration `0010_v060.sql` (welcome settings, role menus and tickets); going back to 0.5.0 needs the database backup `install.sh` makes. **If you use the web server behind nginx, copy the new site file (now `deploy/nginx/sites/bot.example.org.conf`, with your host name in it) and reload nginx once** (see the install page for command visibility); without it `/status` answers 404 from nginx, everything else keeps working.

#### Added
- **Welcome messages** (`/welcome set channel: message:`, `test`, `off`, `autorole role:`, `autorole-off`, Admin): posts your text (up to 1000 characters, with `{user}`, `{server}` and `{count}`) when a member joins and can give new members a role. Only the new member is mentioned, and only when the text uses `{user}`. Bots are skipped, and nothing is posted or given while raid mode is on. The auto-role needs Manage Roles, must be below PolarBot's own role and cannot be a role with a powerful permission; a member in Membership Screening gets the message at once and the role once they pass it. Server settings, no member data.
- **Role menus** (`/rolemenu create channel: title: [description:]`, `add message: role: [label:] [emoji:]`, `remove message: role:`, Admin): a message with one button per role (up to 25). A member presses a button to get that role and again to give it up; only that role changes and only they see the answer. Roles at or above PolarBot's, from integrations or with a powerful permission are refused when added and checked again whenever a press adds a role; pressing is limited to once every 3 seconds per member; roles you add must be below your own highest role (the owner can add any); changes carry an audit log reason.
- **Tickets** (`/ticket panel channel:` Admin, `/ticket close [reason:]` the opener or a Moderator, `/ticket add user:` Moderator): a panel with an **Open a ticket** button; a press makes a private thread `ticket-<name>`, adds the member and pings the moderator role (`/scanner mod-role`) once. One open ticket per member and server. Closing archives and locks the thread; opening and closing are in the log channel (level 2 or higher) without message content; deleting a thread by hand closes its ticket. PolarBot needs Create Private Threads, Manage Threads and Send Messages in Threads in the panel's channel. **New personal data**: the opener's ID, the thread and the times (and the close reason), deleted 180 days after the ticket was closed and listed by `/privacy my-data`; the conversation itself is never stored.
- **Status page**: `https://bot.polarsystems.net/status` and `/status.json` show the version, release channel, uptime, number of servers, gateway ping and start time. No names and no personal data; cacheable for 30 seconds. The web server now also starts when the config has a `[web]` section but no OAuth credentials (then only `/status`, `/status.json` and `/healthz` work; the OAuth callback answers 503).

#### Changed
- `/help`, `/privacy info`, `/privacy my-data` and `/help topic:` Permission levels and Privacy mention the new commands and tickets. `/ticket` is visible to everyone (members close their own ticket); its `panel` and `add` subcommands are refused by PolarBot's level check.

#### Known limits
- Channel-level permission overwrites of a role menu's roles are not checked.
- A ticket that auto-archived and was never closed stays open until closed with `/ticket close`; deleting the panel's channel closes its open tickets.
- A ticket thread that Discord archived because nobody wrote in it for a week cannot be locked by PolarBot any more: `/ticket close` still records the close but the thread stays as it is. A ticket thread deleted while PolarBot was offline is closed when its member next presses the button.


### Game stack: PolarBridge (was PolarCraft), PolarScript, PolarManager
First releases of the game stack that PolarInstall can install (version numbers are per component; 1.0 comes after real use).
- **PolarBridge** (was PolarCraft; one core and an adapter each for Spigot/Paper/Purpur/Folia, Velocity, Fabric and NeoForge; Minecraft 26.x, Java 25; a PolarCraft data folder is moved over on first start) replaces the Paper-only PolarCraft 0.5.0 plugin: chat bridge, join/leave and moderation sync, `/link`, ranks, console host, status heartbeat. The old text follows (PolarCraft 0.5.0): chat bridge, join/leave and moderation sync, `/link`, ranks, console host, status heartbeat; its end-to-end test now runs against the Kotlin PolarManager.
- **PolarScript 0.5.0** (Stormworks addon, Lua): ownership and limits, economy, moderation, PolarManager link; no longer fails on Lua 5.5 (a loop variable was assigned to; the game runs 5.3, so nothing changes in play).
- **PolarManager** is installed together with a game server by PolarInstall and gets the game's client and `[[games]]` entry added to its config.


### polarweb


**polarweb**: accounts at `account.polarsystems.net`, the dashboard at `dash.polarsystems.net` and the docs search, with a TESTING twin. The dashboard needs PolarBot 0.7.0's internal API; the account site works without it.

#### Added
- **PolarSystems accounts:** sign up with an email address, sign in with a password, a passkey or an authenticator app, recovery codes, a list of sign-ins, linking your Discord account and your Minecraft and Stormworks accounts, a download of your data and account deletion. New personal data is listed on the Privacy page.
- **Dashboard:** change PolarBot's settings for a Discord server (scanner lists, role levels and the welcome auto-role stay read-only in this version), and see, start, stop and restart game servers.
- **Deployment:** `deploy/deploy.sh server polarweb`, `deploy/polarweb/` (unit, `install.sh` with `--reset`, `--uninstall [--purge]`, configs), nginx site templates for account and dash. New documentation pages: Accounts and dashboard, and Operations (polarweb, Email for polarweb).


### PolarInstall
- **Release channels**: `--channel stable|staging|nightly|rawhide` (stable is the default and recommended; asked first on a terminal). Each channel has a pointer `https://get.polarsystems.net/<channel>/VERSION`; every download (scripts, jars, the pinned Java runtimes under `/jre/`) comes from get.polarsystems.net, never from GitHub. A weekly, anonymous `countme` (installation age bucket 1-4, no identifier; `--no-countme` turns it off) accompanies the pointer request.
- **Never touches what is already there**: hand-deployed components are detected and left alone (`--adopt` updates one in place, after a backup, keeping config, credentials and data); `--uninstall` removes only what PolarInstall installed (`/var/lib/polarinstall/installed`); `--plan` shows the whole effect.
- **Running it again** offers Update (default; keeps everything, backs up first), Add or remove components, Repair, Uninstall and Quit; `--yes` just updates.
- **Minecraft**: the Minecraft EULA is asked inside PolarInstall (link and a yes/no; `--accept-minecraft-eula` when unattended, a dialog in the window app). A new server is Paper; for a server you already have, `--minecraft-dir DIR` (or the question) finds its platform (Paper, Purpur, Spigot, Folia, Fabric, NeoForge, Velocity) and version and drops in the matching PolarBridge jar.
- **`polarmanager`** works in any new terminal (`/usr/local/bin/polarmanager`: `--version`, `--help`, `--list-clients`).
- **Tested** on Debian 13, Ubuntu 24.04 and Fedora in systemd containers (`deploy/tests/e2e-install.sh`).

### Settings
- PolarBot, PolarManager and polarweb gained documented tuning settings with recommended defaults and safe ranges (runtime, GIF, `/check`, `/lookup`, OCR, retention, link codes, limits, sessions, sign-in limits, passwords).

## [0.4.0] - 2026-11-11

PolarBot and PolarManager are now written in Kotlin and run on Java 21 or newer instead of as a Rust binary. This is a port: the scanner, moderation, permissions, logging and the database work as in 0.3.2, and the same database file is used (all migrations carry over unchanged). Install: ship `polarbot.jar` with `deploy/deploy.sh` and run `sudo ./deploy/install.sh`. Roll back: put `polarbot.jar.prev` (or, for 0.3.x, the old binary and unit) back and restore the database backup; see the rollback page on docs.polarsystems.net.

### Changed
- **Runs on Java.** The server needs a Java 21+ runtime (`openjdk-25-jre-headless` on Debian). The unit is `deploy/polarbot-jvm.service`: the same sandbox as before except `MemoryDenyWriteExecute`, which the JVM's JIT cannot run with. `MemoryMax=1G` is unchanged. Memory use is about 200 to 400 MB instead of about 60 MB.
- **Install and update:** `deploy/deploy.sh` builds `polarbot.jar` and `polarmanager.jar` on your workstation with `./gradlew` (nothing is compiled on the server) and `deploy/install.sh` installs them to `/opt/<instance>/polarbot.jar`, keeping the previous one as `polarbot.jar.prev`. The first install over a 0.3.x unit keeps that unit as `polarbot.service.rust`, and the Rust binary stays in `/opt/polarbot`, so 0.3.x can be restored. `install.sh` keeps only the 10 newest database backups: copy the first one it makes to a safe place, it is your last backup from the Rust version.
- **Scanner: more look-alike domains.** A domain that needs a look-alike letter plus one typo to read as a brand of seven letters or more is now flagged (`dlsclord-gift.com` reads as `discord`). Shorter brands such as Apple or Steam keep the stricter rule, so ordinary words like "stern" are not flagged.
- **PolarManager** ships as `polarmanager.jar` with the same protocol, database, config, tokens and systemd/polkit setup.
- **Roadmap:** because the port is 0.4.0 and adds no features, the planned 0.4.0, 0.5.0 and 0.6.0 become 0.5.0, 0.6.0 and 0.7.0.

### Added
- Commands that were only on the rawhide bot so far reach PolarBot: the Fun commands (`/ping` with its easter egg, `/8ball`, `/coinflip`, `/roll`, `/ship`, `/hug` and a dozen more; nobody is pinged), `/gif image: [caption:]` and the **Make GIF** message command (PNG, JPEG, WebP or GIF, up to 150 frames, processed in memory), and `/steal [from:] [caption:]` (a GIF of the newest image someone else posted in the channel). The Fun commands and the two GIF commands also work in DMs and with user install.
- **DNS health alert** (`[dns_health]`, off by default): checks the local resolver (unbound, `127.0.0.1:5335`) every minute, including DNSSEC, and DMs the owner after three failed checks in a row and when it recovers. See `docs/dns-health.md`.

### Known differences from 0.3.2
- Integration events (Discord's GUILD_INTEGRATIONS) are no longer written to the server log at level 10, because the Java library used cannot subscribe to them.
- On a scanner card a press is also refused for 15 minutes after the card was handled even if updating the card failed, and `/scanner analyze` on a message in a private thread you cannot read is refused.
- `polarbot export-training` with a configuration error exits with status 78, like the bot (it was 1).
- PolarManager: error texts differ, a connection over the limit is closed with WebSocket code 1013 instead of getting HTTP 503, and a request line over about 8 KiB gets 400 instead of 414.

## [0.3.2] - 2026-10-22

### Fixed
- `/privacy info` now also lists the one other piece of personal data PolarBot keeps: the user ID of the admin who ran `/perms authorize` for a server, kept until the authorization is revoked or PolarBot leaves.

### Security
- Updated the async runtime (tokio 1.54.0 → 1.54.1): 1.54.0 was withdrawn because of a race condition in its timers (RUSTSEC-2026-0384).

### Documentation
- docs.polarsystems.net: complete PolarBot documentation — how it works, a reference generated from the code (commands, configuration, credentials, files, database tables with their personal data and retention, log levels, exit codes), and manual guides for install, update, backup, rollback, uninstall and troubleshooting.

## [0.3.1] - 2026-10-21

### Added
- **Critical scam phrases:** a few phrases that almost only ever appear in scams ("I accidentally reported you", "your account will be disabled … verify", "add my friend, he's Discord staff, he can unban you", "verify your account to avoid a ban", "Steam support … you were reported", "I'm quitting CS, giving away my skins") now score at least 90 even without a link. When a message is clearly *about* a scam (a warning, a "PSA", "someone sent me…", or the phrase in quotes) they count as an ordinary scam phrase instead.
- **"Move off Discord" pattern:** asking to continue on Snapchat/Telegram/WhatsApp ("it's in my bio"), "texting from my alt because I'm shy", "text me on my main account", "saw you were online" and links to a Discord user profile. One of these alone stays low (friends say "add me on snap"); two or more together reach the log threshold.
- **Adult-site links** as their own category, separate from the scam score: **`/scanner nsfw-links action:`** Ignore, Log, Delete, or Delete and time out. Never applies in channels Discord marks age-restricted (threads follow their parent), and only logs in log-only mode. New servers: Delete; servers that already had PolarBot: Log. The domains come from a public adult-domain list (StevenBlack/hosts, porn extension), refreshed daily like the threat lists. Cards and `/scanner analyze` show "Adult site link" as its own reason, and `/scanner status` shows the setting.
- **`/scanner analyze` explains itself:** a "Why" section says in plain words what the strongest reasons mean (e.g. a lookalike of discord.com and the real address, or why moving you to Snapchat is a red flag; for a scam phrase without a link, what the same text would score with a suspicious link), and from the Elevated band a "What to do" line.
- **`/config announcements-channel`** chooses the staff channel for PolarBot's "updated to vX.Y.Z" notices. Without one, PolarBot uses a channel named like "staff-announcements", "staff-news", "mod-announcements", "staff-updates" or "bot-updates" where it can post, otherwise the log channel. `/config view` shows where the notices go.
- Support and data-protection contact **contact@polarsystems.net** in `/about`, `/help` and `/privacy info`.

### Changed
- Update notices go to the staff announcements channel (see above) instead of always the log channel; still one notice per server and version.
- `/help` texts updated for `/scanner nsfw-links` and `/config announcements-channel`.

## [0.3.0] - 2026-10-21

### Added
- **`/help`** lists the commands you can run here (by your `/perms` level; in DMs the DM commands), grouped with a one-line description and an example. `/help command:<name>` explains a command, its required level, every subcommand and option, with examples. `/help topic:` explains how the scanner works, the permission levels and privacy. Works in DMs.
- **Version info:** `/about` and the startup log show the version, commit, build date and release channel.
- **Update notice:** after an update, each server's log channel gets one "PolarBot updated to vX.Y.Z" message with that version's changelog (not for servers with log level 0; never twice for the same version).
- **`/lookup user:<member>`** (Mod+): punishment history in this server for the last 180 days (counts per kind and the 5 most recent with date, moderator and reason), account age, join date, role count and highest role, the scanner's live activity for the user (messages tracked, flood, same link in several channels), and a **risk band** (Low / Elevated / High) computed on the spot with the reasons that produced it. Works for users who left (history only). Stores nothing.
- **`/scanner analyze`** (Mod+): a dry run of the scanner with this server's lists and settings on pasted `text`, a `message` link from this server (only channels you can read), and up to three `attachment`s. Shows a 0–100 rating with a band, what the scanner *would* do under the current settings (log-only mode included), the reasons with their weights, the domains (risky ones marked) and one line per attachment. Nothing is stored, deleted or posted, and the flood/burst tracker is not fed.
- **"Analyze with PolarBot"** message command (right-click a message → Apps, Mod+): the same dry run on that message, including forwarded text and attachments.
- Attachment checks in the dry run, from the file name and type only (nothing is downloaded): programs and installers (`.exe`, `.scr`, `.msi`, `.apk`, `.bat`, …), scripts (`.js`, `.vbs`, `.ps1`, `.hta`, …), double extensions (`photo.png.exe`) and a content type that contradicts the extension. Image content analysis (text in images, known-bad hashes, NSFW) comes in a later release.
- **Scanner counters** in `/scanner status`: messages flagged and acted on today (UTC) and over the last 7 days. Only per-server daily totals are stored (no users, no content), kept for 30 days and deleted when the bot leaves the server.

### Changed
- `/scanner status` is easier to read: punishment and hacked-account settings say *(inactive: log-only mode)* while actions are off; only the channel list that matters for the channel mode is shown; empty lists collapse into one "Exemptions and domain rules" field; without a mod role it explains that cards ping no one and how to set one.
- Mods now see `/scanner` in their command list (for `/scanner analyze`); every settings subcommand still needs Admin.

## [0.2.0] - 2026-10-21

Deployed from commit `e6ee176`. The binary still reported `0.1.0`; version numbers in the binary start with 0.3.0.

### Added
- **Scam/spam scanner** for every message in monitored channels, scored 0–100:
  - links: lookalike and Unicode-homoglyph domains (`dіscord.com`, `steamcommunlty.com`), punycode, IP links, shorteners, suspicious TLDs, deceptive masked links;
  - content: scam phrases (leetspeak-aware), invites, mass mentions, `@everyone` attempts, new or just-joined accounts (only together with a link or scam phrase);
  - behaviour: hacked-account bursts (the same link in 3+ channels within 120 s) and floods;
  - two public threat lists (about 250 000 phishing domains), refreshed every 24 h;
  - prior punishments.
- Modlog **cards** with *Scam* / *Not scam* / *Undo* buttons; *Scam* blocks only the risky domains, *Not scam* lifts the punishment.
- `/scanner` to configure thresholds, actions, channels, exempt roles and domain lists. Existing servers start in **log-only** mode; enable actions with `/scanner actions enabled:True`.
- **Log levels 0–10** (`/config log-level`): from nothing to every gateway event, batched into the log channel.
- **Command visibility:** after `/perms authorize`, each role sees exactly the commands its level allows.
- `/privacy info` and `/privacy my-data`; `/about` and `/privacy` work in DMs.
- `polarbot export-training` for anonymized training examples.

### Changed
- English only (Swedish locale removed).
- Punishment history (bans, kicks, timeouts, warnings) is kept for 180 days, then deleted automatically.

### Security
- OAuth state signed with HMAC-SHA256, refresh tokens encrypted with AES-256-GCM; the OAuth callback is served only on `127.0.0.1:8787` behind nginx.
- `install.sh` backs up the database and keeps the previous binary; config errors (e.g. missing intents) exit with status 78 and stop systemd restart loops.

## [0.1.0] - 2026-10-20

First Rust release, replacing the Python bot.

### Added
- `/setup`, `/config`, `/perms` (role → permission level).
- Moderation: `/ban`, `/unban`, `/kick`, `/timeout`, `/untimeout`, `/warn`, `/warnings`, `/modlog`, with hierarchy checks and modlog posts.
- `/about`.
- Hardened systemd unit, encrypted credentials, deploy and install scripts.
