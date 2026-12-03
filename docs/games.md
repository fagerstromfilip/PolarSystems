# Game servers and PolarManager

How the Minecraft and Stormworks servers run on the PolarSystems server (Debian, systemd), and how
PolarManager controls them. For PolarBot itself see the [PolarBot docs](site/src/polarbot/overview.md).

Every command below is a single line you can paste into your login shell (fish). Where several
steps belong together they are chained with `; and`, which runs the next command only if the
previous one succeeded (fish's version of `&&`). The scripts themselves run under bash.

## Overview

| What | Where |
|---|---|
| systemd template for every game server | `/etc/systemd/system/polar-game@.service` (from `deploy/games/polar-game@.service`) |
| one game server = one instance | `polar-game@mc1.service`, `polar-game@stormworks.service` |
| instance settings (no secrets) | `/etc/polar-games/<id>.env` (root, 0644) |
| settings systemd cannot read from the env file | `/etc/systemd/system/polar-game@<id>.service.d/10-polar-game.conf`, written by `sudo polar-game-apply <id>` |
| all files of a server (worlds, plugins, Wine prefix) | `/srv/polar-games/<id>/` (owned by `polargame`) |
| Minecraft RCON password, root-only copy | `/etc/polar-games/secrets/<id>.rcon` |
| helpers | `/usr/local/lib/polar-games/` (launcher, stop script), `/usr/local/sbin/polar-game-apply`, `/usr/local/sbin/polar-game-rcon` |
| logs | the journal: `sudo journalctl -u polar-game@<id> -f` (Paper also writes `logs/latest.log`) |
| PolarManager | `polarmanager.service`, `/opt/polarmanager/`, `/etc/polarmanager/`, `/var/lib/polarmanager/` |

All game servers run as the system user `polargame` (no login, no home), with no capabilities,
a read-only system, no access to `/home`, and only their own `/srv/polar-games/<id>` writable;
they cannot see each other's files. Each gets lower CPU and I/O priority than PolarBot and
PolarManager (`Nice=5`, `CPUWeight=50`, `IOWeight=50`) and is the first thing the kernel kills
if memory runs out. The sandbox is relaxed only where Java or Wine need it; every relaxed option
is commented in `deploy/games/polar-game@.service` and `deploy/games/wine.conf`.

Game servers are separate from PolarManager on purpose: restarting or updating PolarManager never
stops a game.

## Install with PolarInstall (any Debian/Ubuntu/Fedora)

`curl -fsSL https://get.polarsystems.net/install.sh | sh`, choose *Custom* and tick the game servers, or
unattended: `polarinstall --components minecraft,stormworks --yes`. It runs `install-paper.sh`,
`install-polarcraft.sh`, `install-stormworks.sh` and `register-game.sh` from the release (PolarManager is installed
first; the Minecraft EULA is not accepted for you and the Stormworks server files are yours to supply). The sections
below describe the same steps by hand.

## 0. Get the files onto the server

On your workstation, in the repository:

```sh
git pull --ff-only; and ./deploy/deploy.sh server
```

This ships the committed tree to `~/deploy/polarbot/src` on the server (and builds PolarBot and PolarManager, as
usual). Everything below runs on the server from that directory:

```sh
cd ~/deploy/polarbot/src
```

## 1. Java 25 (for Minecraft)

Paper for Minecraft 26.x needs Java 25 or newer. Check which Debian release you have:

```sh
cat /etc/debian_version
```

- **13.x (trixie):** use Debian's own package. It gets security updates from Debian through
  `apt upgrade` like everything else, with no extra repository or signing key to trust:

  ```sh
  sudo apt update; and sudo apt install openjdk-25-jre-headless
  ```

- **12.x (bookworm):** Debian 12 only ships Java 17, which is too old. Use **Eclipse Temurin 25**
  from Adoptium's apt repository (a well-maintained OpenJDK build; updates also arrive through
  `apt upgrade`):

  ```sh
  sudo install -d -m 0755 /etc/apt/keyrings; and curl -fsSL https://packages.adoptium.net/artifactory/api/gpg/key/public | sudo gpg --dearmor -o /etc/apt/keyrings/adoptium.gpg
  echo "deb [signed-by=/etc/apt/keyrings/adoptium.gpg] https://packages.adoptium.net/artifactory/deb bookworm main" | sudo tee /etc/apt/sources.list.d/adoptium.list
  sudo apt update; and sudo apt install temurin-25-jre
  ```

Check: `ls /usr/lib/jvm/` shows `java-25-openjdk-amd64` (Debian) or `temurin-25-jre-amd64`
(Temurin). `install-paper.sh` finds either one by itself; it does not install Java for you.

## 2. First Minecraft server (`mc1`)

1. **Install** (downloads the pinned Paper build, checks its SHA-256, creates everything, does
   *not* start the server yet):

   ```sh
   sudo ./deploy/games/install-paper.sh
   ```

   Expected output (abridged):

   ```
   == Java 25
      /usr/lib/jvm/java-25-openjdk-amd64/bin/java (Java 25)
   == User polargame
      created system user polargame
   == Paper 26.3 build 214
      downloaded and verified (sha256 5ffef465…)
   == RCON password (root-only copy: /etc/polar-games/secrets/mc1.rcon)
      generated
   == server.properties
      written (online-mode=true, RCON on 127.0.0.1:25575, white-list off)
   == EULA
      NOT accepted. Read https://aka.ms/MinecraftEULA; if you agree, rerun with --accept-eula.
   == /etc/polar-games/mc1.env
      written (heap 6G, MemoryMax 8G)
   == Not starting polar-game@mc1
   ```

   Options: `--heap 8G` (Java heap; the unit's memory limit is heap + 2G), `--motd "text"`,
   `--port 25565`, `--id mc2` for a second server. Existing `server.properties` and env files
   are never overwritten.

2. **Accept the Minecraft EULA and start.** Read <https://aka.ms/MinecraftEULA>. Only if you
   agree:

   ```sh
   sudo ./deploy/games/install-paper.sh --accept-eula
   ```

   This writes `eula=true`, enables `polar-game@mc1` (starts at boot) and starts it. The first
   start downloads Mojang's server jar and builds Paper from it, which takes a minute.

3. **Watch it come up** (Ctrl+C stops watching, not the server):

   ```sh
   sudo journalctl -u polar-game@mc1 -f
   ```

   Wait for `Done (…s)! For help, type "help"`. Then check what listens:

   ```sh
   sudo ss -tlnp | grep -E ':25575|:25565'
   ```

   Expected: `*:25565` (players, all interfaces) and `127.0.0.1:25575` (RCON, local only).

4. **Open the game port** (only 25565/TCP, never 25575): with ufw, `sudo ufw allow 25565/tcp`;
   on the router, forward TCP 25565 to the server.

5. **Make yourself operator** through RCON (`polar-game-rcon` reads the password from the
   root-only file and never prints it):

   ```sh
   sudo polar-game-rcon mc1 op YourMinecraftName
   ```

   Expected: `Made YourMinecraftName a server operator`. Any console command works the same way,
   e.g. `sudo polar-game-rcon mc1 list`.

### Day to day

| Task | Command |
|---|---|
| status | `systemctl status polar-game@mc1` |
| live log | `sudo journalctl -u polar-game@mc1 -f` |
| stop / start / restart | `sudo systemctl stop polar-game@mc1` (`start`, `restart`) |
| don't start at boot | `sudo systemctl disable polar-game@mc1` |
| change heap/memory | `sudoedit /etc/polar-games/mc1.env` (`HEAP`, `MEMORY_MAX` ≈ HEAP + 2G), then `sudo polar-game-apply mc1; and sudo systemctl restart polar-game@mc1` |
| plugins | copy the jar to `/srv/polar-games/mc1/plugins/` and `sudo chown polargame:polargame /srv/polar-games/mc1/plugins/<file>.jar`, then restart |
| crash loop | after 3 failed starts in 15 min systemd gives up: fix the cause (journal), then `sudo systemctl reset-failed polar-game@mc1; and sudo systemctl start polar-game@mc1` |

Stopping sends SIGTERM; Paper saves every world and exits by itself (up to 150 s before systemd
forces it).

**Backup of the world** (stop first so the files are consistent):

```sh
sudo systemctl stop polar-game@mc1; and sudo tar -C /srv/polar-games -czf /var/backups/mc1-world.tar.gz mc1/world mc1/world_nether mc1/world_the_end; and sudo systemctl start polar-game@mc1
```

### More servers: `polarmanager server`

On a machine installed with PolarInstall (or `deploy/polarmanager/install.sh`), PolarManager creates and controls servers itself:

```sh
sudo polarmanager server create mc2 --accept-eula [--type paper] [--version latest|1.21.4] [--memory 4G] [--port auto|N] [--channel stable|staging|nightly|rawhide] [--icon FILE]
polarmanager server list
sudo polarmanager server status|start|stop|restart mc2
sudo polarmanager server set mc2 [--version latest|1.21.4] [--channel stable|staging|nightly|rawhide] [--icon FILE.png|.jpg] [--address HOST[:PORT]|none]
```

`create` needs the Minecraft EULA accepted explicitly (`--accept-eula`, or typing `yes` at the prompt). PolarManager has no root: it
drops a request into `/var/lib/polarmanager/create/`, and the root helper `polar-game-create` (started by the systemd path unit
`polar-game-create.path`, installed by `deploy/games/install-create-helper.sh`, which `deploy/polarmanager/install.sh` runs) checks
it again from scratch (name, version, memory, port, EULA; it never touches a name that exists), then runs `install-paper.sh`,
`install-polarbridge.sh` and `register-game.sh` with fixed arguments and starts the server. Progress: `polarmanager server status mc2`,
`journalctl -u polar-game-create`. Ports come from the same allocator as PolarInstall's instances, so they never collide. PolarManager
restarts once when the new server is registered. Every create, start, stop and restart is in the event log with who did it
(`sudo polarmanager log`). From Discord: `/server create` (Admin, with a confirm button); the owner enables it with
`polarmanager link bot --grant chat,server_read,server_control,server_create`. Deleting servers is not possible yet.

**`server set`** changes an existing Paper server through the same helper (same request file, checked again as root, fixed
arguments):

- `--version`: the server stops, a backup of it is made first (`polar-backup one game-mc2`; no backup, no change), the Paper jar is
  swapped (the download is checksum-verified, the old jar stays for a rollback; world and config are kept) and the server starts again.
  Paper cannot open a world from a newer version with an older one: go forward, or restore the backup.
- `--channel`: the server follows that release channel for its PolarBridge jar (downloaded from the site this machine was installed
  from and checked against that release's `SHA256SUMS`). A non-stable channel adds a suffix to the name: `mc3-staging`,
  `mc3-nightly`, `mc3-rawhide`; stable has none. Changing the channel **renames** the server (id, `polar-game@` unit, folder
  `/srv/polar-games/<id>`, env file, RCON secret, the manager's `[[games]]`/`[[clients]]` entries and the client's token credential)
  and keeps the world, the config and the token. It refuses when the new name exists. Every step is journalled; if one fails, or the
  machine dies half-way, the rename is undone (at the next run for a crash) and the server starts as before. Names are at most 32
  characters including the suffix. `polarmanager list` (PolarInstall's list) follows the new name and channel when the server was
  installed by PolarInstall.
- `--icon`: PolarManager checks the file (PNG or JPEG magic, at most 2 MB, at most 4096x4096 px read from the header before anything is
  decoded), cuts a centred square, scales it to 64x64 and re-encodes it as PNG; the root helper only gets that small PNG, checks it
  once more (64x64, at most 64 KB) and installs it as `server-icon.png` (owner polargame, 0644). No restart is needed; players see
  it when they refresh their server list. The file is read as the user `polarmanager`: put it where that user can read it (`/tmp`).
- `--address`: the address players join on (hostname, IPv4 or IPv6, optional port 1..65535, at most 64 characters; `none` clears it). Stored by
  PolarManager itself, no helper and no restart; Discord shows it in `#status`. Changing a server over Discord (`server_set`, `server_icon`,
  `server_address`) needs the `server_create` capability on the bot's client.

Discord's `/server version|channel|icon` and `/server create` with a channel or icon use the same code. The manager keeps what it
knows next to the env file (`/etc/polar-games/<id>.version`, `<id>.icon.sha256`) and reports channel, version and icon hash in
`server_status`.

### Backups: `polarmanager backup`

PolarManager backs up everything daily (a systemd timer, `polar-backup.timer`, with a random delay of up to an hour; missed runs catch
up) and keeps the **5 newest per target** (`[backup] keep`, 1..100). Targets: `manager`, `bot`, `web` (their databases by SQLite's online
backup, plus their `/etc` folders: credentials stay the encrypted `.cred` files they are) and `game-<id>` (a world: PolarManager's
helper sends `save-off` and `save-all flush` over RCON, copies, sends `save-on`; a stopped server is just copied). Archives are
`<dir>/<target>/<timestamp>.tar.zst` (root only, 0600) with a `.sha256` next to each. `<dir>` is `[backup] dir`, chosen at install: the disk
with the most free space of the games' disk (`/srv/polar-backups`) and `/var/backups/polarsystems`; archives from the old folder are moved
there by the helper (copy, checksum, then delete). Backups can never fill a disk: a target is skipped (alert in the event log, older
archives stay) unless free space is at least its size × 1.2 plus a reserve (`[backup] reserve_gb`, default the bigger of 10 % of the disk and
5 GB); a write that still fails (disk full) deletes its partial archive; and all archives together stay under `[backup] max_total` (default
25 % of the disk), oldest first, the newest of each target always kept. If the pre-change backup of `server set` / `update` is skipped or
fails, the server is **not** changed; repeat with `--no-backup` to change it without a backup.

```sh
polarmanager backup list [TARGET]
sudo polarmanager backup now [TARGET]              # TARGET: manager, bot, web or game-ID; default everything
sudo polarmanager backup restore TARGET TIMESTAMP [--yes]
```

`restore` asks you to confirm, checks the archive's checksum and that it only holds the target's own paths (no `..`, no links out), stops
the target's unit, puts the backup in place of its current data and starts the unit again if it was running. Everything since the
backup is gone. Everything is in the event log (`sudo polarmanager log`). Restoring `manager` replaces PolarManager's own database, so
that restore's own request is not in the restored log. Same privilege split as `server create`: PolarManager drops a request into
`/var/lib/polarmanager/backup/`; the root helper `polar-backup` (path unit `polar-backup-request.path`, installed by
`deploy/polarmanager/install-backup-helper.sh`, which `install.sh` runs) validates it again. Backups stay on this machine (no offsite
copy yet): copy the backup folder (`[backup] dir`) elsewhere yourself.

### Updating Paper

The build is pinned in `deploy/games/install-paper.sh` (`PAPER_VERSION`, `PAPER_BUILD`,
`PAPER_SHA256`, from PaperMC's downloads API). After a newer build is committed there and shipped
with `deploy.sh`:

```sh
sudo systemctl stop polar-game@mc1; and sudo tar -C /srv/polar-games -czf /var/backups/mc1-before-update.tar.gz mc1/world mc1/world_nether mc1/world_the_end; and sudo ./deploy/games/install-paper.sh --accept-eula
```

The old jar stays next to the new one; `server.jar` is a symlink to the active one.

**Rollback of an update:** a world opened by a newer Minecraft version cannot be opened by an
older one, so a rollback restores the world backup too:

```sh
sudo systemctl stop polar-game@mc1
sudo ln -sfn paper-<old version>-<old build>.jar /srv/polar-games/mc1/server.jar
sudo rm -rf /srv/polar-games/mc1/world /srv/polar-games/mc1/world_nether /srv/polar-games/mc1/world_the_end; and sudo tar -C /srv/polar-games -xzf /var/backups/mc1-before-update.tar.gz
sudo systemctl start polar-game@mc1
```

## 3. Stormworks migration

Today the Stormworks dedicated server runs under Wine from `~/stormworks-server`, started in a
way we first need to find out. The migration **copies** everything into
`/srv/polar-games/stormworks` and leaves the original untouched, so going back is always
possible.

### 3.1 Find out how it runs today

Run these and note what they print:

```sh
systemctl list-units --all | grep -i storm
systemctl --user list-units --all | grep -i storm
ps aux | grep -i -E 'storm|server64|wine|xvfb' | grep -v grep
crontab -l | grep -i -E 'storm|wine'
sudo grep -r -i -E 'storm|server64' /etc/cron.d /etc/crontab /etc/rc.local /etc/systemd/system 2>/dev/null
tmux ls; screen -ls
```

- A unit name in the first two → it is a systemd (user) service; note the name.
- A crontab line (often `@reboot …`) → started by cron; note the line.
- Only a `tmux`/`screen` session → started by hand in that session.

Find the server's process ID (the number in the second column of the `server64.exe` line from
`ps`), then look at exactly how it was started (replace `PID`):

```sh
sudo cat /proc/PID/cmdline | tr '\0' ' '; echo
sudo readlink /proc/PID/cwd
sudo cat /proc/PID/environ | tr '\0' '\n' | grep -E '^(WINE|DISPLAY)'
which wine wine64; wine --version
```

Note: the **command** (e.g. `wine server64.exe` or `wine64 server64.exe +server_dir …`), the
**working directory** (normally `/home/<user>/stormworks-server`), **WINEPREFIX**
(none printed = the default `~/.wine`) and **DISPLAY** (printed, or an `Xvfb` in `ps` = it runs
with a virtual display; otherwise it runs headless).

Now find the server's data (use the WINEPREFIX you found instead of `~/.wine` if it differs):

```sh
find ~/stormworks-server ~/.wine -name server_config.xml 2>/dev/null
find ~/stormworks-server ~/.wine -path '*missions*' -name script.lua 2>/dev/null
```

The folder containing `server_config.xml` is the **Stormworks data folder**. It also holds
`saves/` (the world) and `data/missions/<addon>/` (the addons; the one whose `script.lua` is
PolarScript has `HTTP_PORT` near the top). It is one of:

- **A:** inside `~/stormworks-server` (the server is started with `+server_dir`, or the build keeps
  its data next to the exe): copying the server folder carries everything.
- **B:** `~/.wine/drive_c/users/<user>/AppData/Roaming/Stormworks` (Windows default):
  it has to be copied into the new Wine prefix separately (step 3.3, item 6).

Also note the server's port from `server_config.xml` (`grep -o 'port="[0-9]*"' <path>/server_config.xml`;
default 25564, UDP, plus the next two).

### 3.2 Stop the old server and its autostart

Tell the players, then stop it the way it was started:

- systemd unit: `sudo systemctl disable --now NAME` (user unit: `systemctl --user disable --now NAME`)
- cron: `crontab -e` and put `#` in front of the line; then stop the process as below
- tmux/screen: attach (`tmux attach`), press Ctrl+C in the server window, wait until it exits
- otherwise: `kill -INT PID`, wait ~30 s, check with `ps aux | grep -i server64 | grep -v grep`

When `ps` no longer shows `server64.exe`, it is stopped. Optional extra safety copy (can be
large):

```sh
tar -czf ~/stormworks-before-migration.tar.gz -C ~ stormworks-server .wine
```

### 3.3 Set up `polar-game@stormworks`

1. Install the shared parts (user `polargame`, template unit, helpers):

   ```sh
   cd ~/deploy/polarbot/src; and sudo ./deploy/games/install-units.sh
   ```

2. Create the env file and adjust it to what you found in 3.1:

   ```sh
   sudo install -m 0644 deploy/games/stormworks.env.example /etc/polar-games/stormworks.env; and sudoedit /etc/polar-games/stormworks.env
   ```

   - `START`: the command from 3.1 (e.g. `wine server64.exe`; keep `+server_dir` if it was used,
     pointing to the new location, with forward slashes, e.g.
     `+server_dir Z:/srv/polar-games/stormworks/data`).
   - `XVFB=1` only if a DISPLAY/Xvfb was in use (then also `sudo apt install xvfb`).
   - `MEMORY_MAX`: 8G is a safe start.

3. Create the directories and the unit drop-in:

   ```sh
   sudo polar-game-apply stormworks
   ```

   Expected: `created /srv/polar-games/stormworks`, `created /srv/polar-games/stormworks/server`,
   `wrote …/10-polar-game.conf (profile wine, MemoryMax=8G)`.

4. Copy the server files (the trailing `/.` copies the folder's contents, hidden files included):

   ```sh
   sudo cp -a ~/stormworks-server/. /srv/polar-games/stormworks/server/
   ```

   If `+server_dir` pointed somewhere else under your home, copy that folder too, e.g.
   `sudo cp -a ~/stormworks-data /srv/polar-games/stormworks/data`.

5. Create a fresh Wine prefix owned by `polargame` (Wine refuses a prefix owned by another user,
   and the Windows profile folder is named after the user, so the old prefix is not reused):

   ```sh
   sudo -u polargame env HOME=/srv/polar-games/stormworks WINEPREFIX=/srv/polar-games/stormworks/wineprefix WINEARCH=win64 WINEDEBUG=-all WINEDLLOVERRIDES='mscoree,mshtml=' wineboot -i
   ```

   Expected: it returns after some seconds, maybe with a line like `wine: configuration in
   '/srv/polar-games/stormworks/wineprefix' has been created`. Check:
   `sudo ls /srv/polar-games/stormworks/wineprefix/drive_c/users/polargame/AppData/Roaming`.

6. **Only in case B** (data in the old prefix): copy the Stormworks data folder into the new
   profile (use your old WINEPREFIX if it was not `~/.wine`):

   ```sh
   sudo cp -a ~/.wine/drive_c/users/<user>/AppData/Roaming/Stormworks /srv/polar-games/stormworks/wineprefix/drive_c/users/polargame/AppData/Roaming/
   ```

7. Give everything to `polargame` and check the result:

   ```sh
   sudo chown -R polargame:polargame /srv/polar-games/stormworks; and sudo find /srv/polar-games/stormworks -name server_config.xml
   ```

   Expected: one `server_config.xml`, in `server/` (case A, or your `+server_dir` folder) or under
   `wineprefix/drive_c/users/polargame/AppData/Roaming/Stormworks/` (case B).

8. Start it and watch the log:

   ```sh
   sudo systemctl enable --now polar-game@stormworks; and sudo journalctl -u polar-game@stormworks -f
   ```

   Expected: `polar-game-run: starting stormworks in /srv/polar-games/stormworks/server`, then the
   server's own output. Check the port: `sudo ss -ulnp | grep 2556` shows the UDP port(s) from
   `server_config.xml`.

9. Join the server and check that the world, your vehicles and the addon are there (`?help` in
   chat answers from PolarScript).

10. Test a clean stop:

    ```sh
    sudo systemctl stop polar-game@stormworks; and sudo journalctl -u polar-game@stormworks -n 20 --no-pager
    ```

    The dedicated server ignores Ctrl+C (SIGINT) and SIGTERM under Wine, so the stop does not
    rely on them: with the settings from `stormworks.env.example` (`STOP_SAVE=polarscript`,
    `STOP_COMMAND="wineserver -k"`) `polar-game-stop` first asks PolarScript to save through
    PolarManager, then ends Wine at once. Expected, once PolarScript talks to PolarManager
    (section 4.4): `asked PolarScript to save`, `PolarScript saved after Ns`, `running
    STOP_COMMAND`, `stopped after 0s`, and `systemctl status polar-game@stormworks` says
    `inactive (dead)`, not `failed`. Before that (HTTP_ENABLED off) the save request times out
    after 30 s (`no save answer within 30s`) and the stop goes on; the world then only keeps
    what autosave wrote, so keep autosave enabled in `server_config.xml`. Either way an explicit
    stop never triggers a restart. Start it again with
    `sudo systemctl start polar-game@stormworks`.

### 3.4 If it does not start

First check whether Wine runs the server as `polargame` outside the sandbox (stop with Ctrl+C):

```sh
sudo -u polargame env HOME=/srv/polar-games/stormworks WINEPREFIX=/srv/polar-games/stormworks/wineprefix WINEDEBUG=err+all bash -c 'cd /srv/polar-games/stormworks/server && wine server64.exe'
```

- **Fails here too:** a Wine/data problem (missing files, wrong prefix, missing `xvfb`); the
  messages say which. Fix it and retry.
- **Works here but not as a unit:** a sandbox option is in the way. Add relaxations one at a time
  with `sudo systemctl edit polar-game@stormworks`, writing for example

  ```ini
  [Service]
  PrivateUsers=no
  ```

  then `sudo systemctl restart polar-game@stormworks`. Try in this order: `PrivateUsers=no`,
  `SystemCallFilter=` (empty = no syscall filter), `ProtectProc=default`, `PrivateDevices=no`.
  Keep only the one that fixed it and tell the developers, so `deploy/games/wine.conf` can be
  updated.
- `status=226/NAMESPACE`: `/srv/polar-games/stormworks` is missing; run `sudo polar-game-apply stormworks`.
- `status=78`: the launcher rejected the env file; the journal line before it says why.

### 3.5 Updating the Stormworks server

With the Debian `steamcmd` package (`/usr/games/steamcmd`), as `polargame`, server stopped (1247090
is the Stormworks dedicated server's Steam app id; check it against your current update command):

```sh
sudo systemctl stop polar-game@stormworks; and sudo -u polargame env HOME=/srv/polar-games/stormworks /usr/games/steamcmd +@sSteamCmdForcePlatformType windows +force_install_dir /srv/polar-games/stormworks/server +login anonymous +app_update 1247090 validate +quit; and sudo systemctl start polar-game@stormworks
```

### 3.6 Rollback to the old setup

The original files were only copied, never changed:

```sh
sudo systemctl disable --now polar-game@stormworks
```

Then start the old server exactly as before (re-enable the old unit, uncomment the cron line, or
start it in tmux). To keep progress made on the new setup, copy its saves back first, e.g. case A:
`sudo cp -a /srv/polar-games/stormworks/server/saves/. ~/stormworks-server/saves/; and sudo chown -R <user>: ~/stormworks-server/saves`
(case B: the `saves` folder under the new prefix's `AppData/Roaming/Stormworks` into the old one).

Once the new setup has run fine for a while, the old copy can go:
`rm -rf ~/stormworks-server` (and the Stormworks folder in the old prefix).

## 4. PolarManager

PolarManager is the hub between PolarBot, the game servers and their plugins. It runs as its own
hardened unit as the system user `polarmanager`: the Kotlin hub from `polarmanager.jar` on Java 21+
(`deploy/polarmanager/polarmanager-jvm.service`). Since 0.4.0 the Rust manager is gone from the
repository; it used the same database, config, tokens and polkit rule, so a server that still has
`/opt/polarmanager/polarmanager` from before can go back to it (see Rollback).

### How it controls the game servers

- It **starts, stops and restarts** `polar-game@<id>.service` through systemd's D-Bus API (the Kotlin
  hub runs `systemctl --no-block start|stop|restart`, which makes the same D-Bus calls). A polkit
  rule (`/etc/polkit-1/rules.d/50-polarmanager.rules`) allows the user `polarmanager` exactly
  these three actions on `polar-game@*.service` units and refuses everything else (other units,
  enable/disable, reset-failed, daemon-reload, power off, …).
- It **reads their logs** from the journal (member of `systemd-journal`) and their state from
  systemd (needs no permission).
- **Console commands** go through PolarCraft (Minecraft; RCON as fallback, password loaded as
  credential `rcon_<id>`) and PolarScript (Stormworks).
- Systemd itself restarts a crashed server (`Restart=on-failure`, at most 3 times in 15 min);
  if a server ends up in `start-limit-hit`, only you can clear it (`systemctl reset-failed`),
  not PolarManager.
- PolarManager's own supervisor (`auto_restart`) only restarts a unit that is `failed` or
  running but unhealthy. It never starts a stopped (`inactive`) server: a stop is always
  somebody's decision (`/server stop`, `systemctl stop`, a clean shutdown in game). A stop
  through PolarManager is remembered (in the audit log, so across manager restarts) and also
  suppresses restarts of a unit that ends up `failed` while stopping.
- Every client (PolarBot, PolarCraft on `mc1`, PolarScript on `stormworks`) logs in with its own
  random token. PolarManager listens on 127.0.0.1 only and can reach nothing but localhost.

### Install / update

PolarManager ships together with PolarBot: `./deploy/deploy.sh server` on the
workstation builds `polarbot.jar` and `polarmanager.jar` locally and copies both to the server. Then,
on the server:

```sh
cd ~/deploy/polarbot/src; and sudo ./deploy/polarmanager/install.sh
```

`install.sh` creates the user `polarmanager`, backs up the database (if any) to
`/var/backups/polarmanager/` (10 newest kept), keeps the previous jar as
`/opt/polarmanager/polarmanager.jar.prev`, installs the config (first time only, then
`sudoedit /etc/polarmanager/config.toml`), the polkit rule and the unit, and creates a token
for **every client in the config** (`polarmanager --list-clients`), so the manager never
starts with a missing token. A game client whose `/srv/polar-games/<game>` does not exist yet
gets its token in `/etc/polarmanager/handoff/` instead. Expected output for the tokens on a
fresh install (in config order):

```
== Client tokens
   polarbot: /etc/polarbot/polarmanager_token.cred (systemd-creds, credential polarmanager_token)
   mc1: /srv/polar-games/mc1/plugins/PolarBridge/polarmanager.token (polargame, 0600)
   stormworks: /srv/polar-games/stormworks/polarmanager.token (polargame, 0600)
```

Game tokens are written **as the user `polargame`** (temp file, `chmod 0600`, atomic rename),
never by root into a directory `polargame` owns, and a symlinked directory or destination is
refused.

### Client tokens: where each one goes

Each token is 32 random bytes (64 hex characters). The manager's copy is encrypted with
`systemd-creds` in `/etc/polarmanager/<token_credential>.cred` (`client_<name>` by
convention); the script hands the client its copy and only prints *where* it went, never the
token:

| Client | Token location | What to do |
|---|---|---|
| PolarBot | `/etc/polarbot/polarmanager_token.cred` (encrypted) | nothing; the PolarBot release that talks to PolarManager loads it as credential `polarmanager_token` |
| PolarBridge on `mc1` | `<WORKDIR>/plugins/PolarBridge/polarmanager.token` (`/srv/polar-games/mc1/plugins/PolarBridge/…`) | nothing; PolarCraft reads it from its data folder and refuses it unless the mode is 0600 |
| PolarScript on `stormworks` | `/srv/polar-games/stormworks/polarmanager.token` | PolarScript cannot read files: copy it into `CONFIG.HTTP_TOKEN` of the addon's `script.lua` with the command in section 4.4 (it never shows the token). `polar-game-stop` also reads this file to ask for a save. |
| any other client in the config | `/etc/polarmanager/handoff/NAME.token` | copy it to that client, then delete the file |

A new client (a `[[clients]]` entry added to the config) gets its token on the next
`sudo ./deploy/polarmanager/install.sh`; `--client` is gone.
To replace a token (e.g. it leaked): `sudo ./deploy/polarmanager/install.sh --rotate mc1`, then
restart that client (`sudo systemctl restart polar-game@mc1`; for Stormworks paste the new token
into `script.lua` first).

### 4.4 PolarScript (Stormworks) ↔ PolarManager

PolarScript polls PolarManager on `127.0.0.1:8080` (`polarscript/README.md`). The addon lives
in the server's mission folder; the repository has `script.lua` with the link **off** and no
token. On the server (the deploy unpacks the repository to `~/deploy/polarbot/src`):

```sh
set ADDON /srv/polar-games/stormworks/wineprefix/drive_c/users/polargame/AppData/Roaming/Stormworks/data/missions/PolarScript
sudo cp -a $ADDON/script.lua $ADDON/script.lua.bak; and sudo install -o polargame -g polargame -m 0640 ~/deploy/polarbot/src/polarscript/script.lua $ADDON/script.lua
sudo -u polargame perl -i -pe 'BEGIN { open(my $f, "<", "/srv/polar-games/stormworks/polarmanager.token") or die "no token file\n"; $t = <$f>; chomp $t; die "bad token\n" unless $t =~ /^[0-9a-f]{64}$/ } s/^(\s*HTTP_TOKEN\s*=\s*)"[^"]*"/$1"$t"/; s/^(\s*HTTP_ENABLED\s*=\s*)false/${1}true/' $ADDON/script.lua
sudo grep -cE '^\s*HTTP_(ENABLED\s*=\s*true|TOKEN\s*=\s*"[0-9a-f]{64}")' $ADDON/script.lua
```

The `perl` line reads the token from its file and writes it into `CONFIG.HTTP_TOKEN` (and turns
`HTTP_ENABLED` on) without the token ever appearing in a command line or on screen. The last
line must print `2`. Then restart the server (`sudo systemctl restart polar-game@stormworks`)
and check that PolarScript polls:

```sh
sudo journalctl -u polarmanager --since -2min --no-pager | grep -i -E 'stormworks|shim'
```

Expected: no `Stormworks shim: authentication failed` lines. In game, `?link` shows a 6-digit
code. To undo: `sudo cp -a $ADDON/script.lua.bak $ADDON/script.lua` and restart.

Updating PolarScript later repeats the `install` and `perl` lines (the repository copy never
has the token).

### Check the polkit rule

```sh
sudo -u polarmanager systemctl --no-ask-password start polar-game@mc1; and echo allowed
sudo -u polarmanager systemctl --no-ask-password start polarbot
```

Both are harmless (`start` on a running unit changes nothing), but both go through polkit.
Expected: the first prints `allowed`; the second fails with
`Failed to start polarbot.service: Access denied`.

### Rollback

```sh
sudo systemctl stop polarmanager
sudo cp -a /opt/polarmanager/polarmanager.jar.prev /opt/polarmanager/polarmanager.jar
sudo cp -a /var/backups/polarmanager/polarmanager-<STAMP>.db /var/lib/polarmanager/polarmanager.db; and sudo rm -f /var/lib/polarmanager/polarmanager.db-wal /var/lib/polarmanager/polarmanager.db-shm
sudo cp -a /var/backups/polarmanager/polarmanager-<STAMP>.db-wal /var/lib/polarmanager/polarmanager.db-wal 2>/dev/null
sudo chown polarmanager:polarmanager /var/lib/polarmanager/polarmanager.db*; and sudo systemctl start polarmanager
```

Stopping or rolling back PolarManager does not touch the game servers; they keep running.

## 5. Removing everything

```sh
sudo systemctl disable --now polarmanager polar-game@mc1 polar-game@stormworks
sudo rm -rf /etc/systemd/system/polarmanager.service /etc/systemd/system/polarmanager.service.d /etc/systemd/system/polar-game@.service /etc/systemd/system/polar-game@mc1.service.d /etc/systemd/system/polar-game@stormworks.service.d /etc/polkit-1/rules.d/50-polarmanager.rules; and sudo systemctl daemon-reload
```

The data stays in `/srv/polar-games`, `/etc/polar-games`, `/etc/polarmanager` and
`/var/lib/polarmanager` until you delete it yourself.
