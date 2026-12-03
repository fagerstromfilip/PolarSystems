# Install with PolarInstall

PolarInstall installs PolarBot (and, on Linux, PolarManager) on the computer you are sitting at,
with one line pasted into a terminal. You do not need to install Java, Python, Homebrew or
anything else first: the one line downloads what it needs. It works on **Windows 10/11 (64-bit)**,
**macOS (Intel and Apple silicon)** and **Linux** with systemd 250 or newer (for example Ubuntu
24.04+, Debian 12+, Fedora 40+; x86-64 and aarch64). Alpine, 32-bit systems and Windows on ARM are not
supported.

The one line below needs no download: the script works out your operating system, CPU and Linux
distribution itself, and on Windows it asks for administrator rights (UAC) itself if PowerShell was
not started as Administrator.

It does the same thing as the [manual guide](../polarbot/install.md): on Linux it runs that
guide's own `deploy/install.sh`, so a PolarInstall setup and a manual setup are one and the
same. What it puts where is on [What it changes on your system](changes.md).

> **Before you start:** create the Discord application and copy the bot token, as in
> [step 1 of the manual guide](../polarbot/install.md#1-create-the-discord-application)
> (enable the three privileged intents, or the bot stops with exit status 78). PolarInstall
> asks for the token in a hidden prompt. You need an account that may use `sudo` (Linux and
> macOS) or administrator rights (Windows).

## The one line

### macOS and Linux

Open Terminal and run it as your normal user. PolarInstall asks for your password through
`sudo` once, before it changes anything.

```sh
curl -fsSL https://get.polarsystems.net/install.sh | sh
```

Ubuntu desktop has no `curl` by default; use `wget` there:

```sh
wget -qO- https://get.polarsystems.net/install.sh | sh
```

To pass options, add `-s --` after `sh`:

```sh
curl -fsSL https://get.polarsystems.net/install.sh | sh -s -- --express
```

### Windows

Open PowerShell (as Administrator, or let the script ask for administrator rights) and run:

```powershell
[Net.ServicePointManager]::SecurityProtocol='Tls12'; irm https://get.polarsystems.net/install.ps1 | iex
```

The first part switches TLS 1.2 on, which Windows PowerShell 5.1 needs before it can talk to
the site. To pass options, run the script as a script block:

```powershell
& ([scriptblock]::Create((irm https://get.polarsystems.net/install.ps1))) --express
```

If PowerShell is not elevated, the script asks for administrator rights (UAC) and continues in
an elevated window. If you decline, it stops without changing anything.

## Read it before you run it

`curl … | sh` runs a script you have not seen, and `irm … | iex` does the same. Both are
common, and both are fine if you trust the site; if you would rather read it first, download
it, read it, then run the file. The script is short and written to be read.

macOS and Linux:

```sh
curl -fsSLO https://get.polarsystems.net/install.sh
less install.sh
sh install.sh
```

(`wget https://get.polarsystems.net/install.sh` on Ubuntu desktop.) Options go after the file
name: `sh install.sh --express`.

Windows, in PowerShell as Administrator:

```powershell
[Net.ServicePointManager]::SecurityProtocol='Tls12'
irm https://get.polarsystems.net/install.ps1 -OutFile install.ps1
notepad install.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\install.ps1
```

`-ExecutionPolicy Bypass` applies to this one command only; it does not change your system's
policy. Options go at the end: `… -File .\install.ps1 --express`.

To install a specific release instead of the newest, replace the address with
`https://get.polarsystems.net/<tag>/install.sh` (or `install.ps1`), for example `v0.6.0`.
Tags that contain a `-` (`v0.6.0-rc1`) are pre-releases: they are only reachable by their own address, never
through the plain `https://get.polarsystems.net/install.sh`.

## What the script does

Each script is a bootstrap with the release's checksums written into it. It:

1. checks your system (operating system, CPU, administrator rights on Windows, `curl` or
   `wget` and `tar` on macOS/Linux);
2. downloads a pinned **Eclipse Temurin 25 Java runtime** (about 50 MB) from Adoptium's
   GitHub releases and checks its SHA-256 against a value written into the script;
3. downloads `polarinstall.jar` from `https://get.polarsystems.net/<release>/` (or, if that
   fails, from the same release on GitHub) and checks its SHA-256;
4. runs `polarinstall.jar` with that runtime, passing on your options.

The runtime and the jar are kept in a cache so the next run is faster:

| OS | Cache |
|---|---|
| Linux, as a normal user | `~/.cache/polarinstall` |
| Linux or macOS, run as root | `/var/cache/polarinstall` (root only; it is emptied if anything in it is not root's) |
| macOS, as a normal user | `~/.cache/polarinstall` |
| Windows | `%ProgramData%\PolarInstall` (Administrators and SYSTEM only) |

PolarInstall then downloads `polarbot.jar`, `polarmanager.jar` (only if you picked it) and
`polarsystems-deploy.tar.gz` (the repository's `deploy/` folder: the install scripts and unit
templates), checks each against the release's `SHA256SUMS`, and unpacks them into a temporary
folder that it deletes at the end. **Nothing is run that has not matched its SHA-256.** How far
that trust goes is on [Verify a release](../security/verify-release.md).

## The menu

Run with no options and PolarInstall shows a menu. Move with the arrow keys, tick with Space,
confirm with Enter. If your terminal cannot do that (or there is no terminal control at all) it
asks the same questions with numbers instead.

| Choice | What it installs |
|---|---|
| **Recommended** (default) | PolarBot, and on Linux Tesseract (reads text in screenshots for `/check` and `/scanner analyze`) |
| **Everything** | everything available on this OS: PolarBot and Tesseract, plus PolarManager on Linux (game servers only through *Custom* or `--components`) |
| **Custom** | a checkbox list of components; unavailable ones are greyed out with the reason |
| **Express** | Recommended, and asks only for the token |
| **Plan** | asks the questions, prints the exact commands and changes nothing |

The components:

| Component | Windows | macOS | Linux |
|---|---|---|---|
| PolarBot | yes | yes | yes |
| PolarManager | Linux only for now | Linux only for now | yes, not in *Recommended*; installed automatically with a game server |
| Tesseract | not available on this OS yet | not available on this OS yet | yes, in *Recommended* |
| Minecraft server (Paper + PolarCraft), Stormworks server (Wine + PolarScript) | Linux only for now | Linux only for now | yes, only when chosen |

**Game servers** (Linux, `--components minecraft,stormworks`) also install PolarManager and register the game with it.
The Minecraft server is installed but **not started**: the Minecraft EULA is yours to accept, and the installer
prints the one command that does it (`https://aka.ms/MinecraftEULA`). The Stormworks server files come from Steam
and cannot be downloaded by PolarInstall: it sets up Wine, the service and PolarScript, and tells you where to put
`server64.exe` (or run `deploy/games/install-stormworks.sh --server-dir DIR` by hand). Uninstalling PolarInstall does
not remove game servers (see *Removing everything* in `docs/games.md`).

After the choice it asks for the **bot token** (typed hidden; nothing is shown and nothing is
written to the screen or a log), prints a summary of what will happen and asks `Install now?`
(Express does not ask). If a token is already stored from an earlier install it asks `A token is
already stored. Replace it?` (default no) and otherwise keeps it.

When it is done it prints the service's name and status, where the configuration, data and logs
are, and the Discord invite link. Put your application ID into the link and open it to invite
the bot ([step 4 of the manual guide](../polarbot/install.md#1-create-the-discord-application)).

PolarInstall leaves the OAuth part (command visibility with `/perms authorize`) off: it needs a
public HTTPS address and a web server. Add it afterwards with
[Command visibility: OAuth and nginx](../polarbot/install-web.md); the bot works without it.

## Express, plan and unattended

```text
polarinstall                       the menu
polarinstall --express             Recommended; asks only for the token
polarinstall --plan [options]      prints the commands it would run; changes nothing
polarinstall --components polarbot,tesseract --token-file F --yes     unattended
polarinstall --uninstall [--purge] see Uninstall
```

You do not call `polarinstall` yourself: give these options to the one line (after `sh -s --`,
or after the script block / `-File .\install.ps1` on Windows).

| Option | Meaning |
|---|---|
| `--express` | the Recommended set, no questions except the token, no confirmation |
| `--plan` | print the commands and change nothing (see below) |
| `--components a,b` | comma-separated list of `polarbot`, `polarmanager`, `tesseract`, `minecraft`, `stormworks`. An id that is unknown or not available on this OS is refused with the reason |
| `--token-file FILE` | read the bot token from `FILE` instead of asking; always sets the token, replacing a stored one |
| `--yes` | do not ask for confirmation; a stored token is kept unless `--token-file` is given |
| `--release V` | the release to install; the default is the one the script was built for |
| `--sums FILE` | a local `SHA256SUMS` file; the bootstrap passes its own, you do not need this |
| `--uninstall`, `--purge` | see [Uninstall](uninstall.md) |
| `-h`, `--help` | print the options |

### Plan: the exact commands, nothing changed

`--plan` asks the same questions (so you can see what a choice does), then prints the commands
PolarInstall would run, and changes nothing: it downloads no programs, writes no files and
touches no service (the one line itself has already fetched the Java runtime and `polarinstall.jar`).
The commands are those of the per-OS install scripts, the same steps as the manual pages. On
Linux, as a normal user, it prints something like this (`<random>` stands for a temporary
folder that PolarInstall makes when it really installs):

```text
# Install Java and system dependencies
sudo /bin/bash /tmp/polarinstall-stage-<random>/deploy/linux/deps.sh --java --tesseract --jre /tmp/polarinstall-stage-<random>/jre
# Install PolarBot
sudo /bin/bash /tmp/polarinstall-stage-<random>/deploy/install.sh --no-oauth --token-file <token file>
```

```sh
curl -fsSL https://get.polarsystems.net/install.sh | sh -s -- --plan --components polarbot
```

### Unattended

With no terminal at all (a script, cron, CI) PolarInstall cannot ask, so it needs `--yes` and
`--components`, and the token in a file. On Linux and macOS run it as root (`sudo sh`), since
there is nobody to type a `sudo` password:

```sh
(umask 077; : > /root/token.txt)     # then put the token in it with an editor
curl -fsSL https://get.polarsystems.net/install.sh | sudo sh -s -- --components polarbot --token-file /root/token.txt --yes
```

The token travels only in that file: PolarInstall copies it into a private temporary folder
(mode 0600, or an owner-only ACL on Windows), hands the install script the *path*, and deletes
the copy afterwards, also when the install fails. The token is never on a command line, in an
environment variable, in a log or on the screen. Delete your own file when you are done.

## Update

Run the same line again, with the newest release's script: it replaces the jar (keeping the
previous one as `polarbot.jar.prev`), backs up the database before the new jar can change it,
and keeps your configuration and stored token. On macOS and Windows it also replaces the
bundled Java runtime with the one of that release. To go back, see [Roll back](../polarbot/rollback.md)
(Linux; on macOS and Windows put `polarbot.jar.prev` back by hand and restore the backup;
the paths are on [What it changes](changes.md)).

## Troubleshooting

The installer is careful about what it overwrites, and refuses, with a message that says what
to do, when something is not as it expects. The log of the service itself is in the places
listed on [What it changes](changes.md); for bot problems see
[Troubleshooting PolarBot](../polarbot/troubleshooting.md).

| Message (shortened) | Meaning and what to do |
|---|---|
| `PolarInstall needs administrator rights: open PowerShell as Administrator…` / `run this from PowerShell opened as Administrator` | Windows: close the window and open PowerShell with *Run as administrator*. |
| `needs curl or wget; install one and run this again` / `needs sha256sum or shasum` / `needs tar` | Linux/macOS: install the missing tool (`sudo apt install curl`) and run the line again. |
| `unsupported operating system` / `unsupported CPU` | Not Windows, macOS or Linux on x86-64 or aarch64. |
| `checksum mismatch for …` | A download did not match the SHA-256 written in the script. Nothing was run. Try again; if it repeats, do not continue and [report it](../security.md). |
| `could not download …` | No network, a proxy, or the site and GitHub are both unreachable. |
| `missing: systemd >= 250 …` / `systemd-creds` | Linux: the system is too old or has no systemd; the bot's secrets are stored with `systemd-creds`. Use a newer system. |
| `… was created by another account; remove it and run again` (`%ProgramData%\PolarInstall`) | Windows: the cache directory exists and was not made by an administrator. Look at it, delete it, run again. |
| `… cannot be read or removed by Administrators (its permissions deny it); remove it and run again` | Windows: same directory; take ownership (`takeown /F <path> /R`) or delete it as the account that made it. |
| `… is a junction or symbolic link; remove it and run again` | Windows: a PolarBot directory (in `%ProgramData%\PolarBot` or `%ProgramFiles%\PolarSystems`) is a link. Someone may have planted it; check where it points, remove it, run again. |
| `… is owned by …, not SYSTEM or Administrators; remove it and run again` | Windows: `%ProgramData%\PolarBot\data` or `\logs` exists but was made by another account. Check it, move or remove it, run again. |
| `… exists and is not a directory` / `… is a directory; remove it and run again` | Windows: a file is where a directory belongs (or the other way round, for the token file). Remove it. |
| `config.toml has unexpected permissions: fix or remove …` | Windows: `%ProgramData%\PolarBot\config.toml` is owned by someone else or has extra permissions. The bot reads it, so the installer will not use it as it is: if it is yours, delete it (it is recreated; copy your settings back) and run again. |
| `stored token has unexpected permissions; set it again with -TokenFile` / `… is not a regular file; set the token again with -TokenFile` | Windows: the stored token was changed by someone else. Run the install again with `--token-file` (a new token file) to replace it. |
| `… is a symbolic link; remove it and run again` / `… is a directory; remove it and run again` | macOS: the same for `/Library/Application Support/PolarSystems/polarbot/{data,credentials}`, `/Library/Logs/PolarSystems` and the token file. |
| `… is not a root-owned file; set the token again with --token or --token-file` | macOS: the stored token is not owned by root. Run the install again with `--token-file`. |
| `the new JRE (…) does not run; the previous JRE (if any) was put back` | The bundled runtime did not start on this system; the old one was restored. Report it with your OS version. |
| `installation failed (exit status N); see the output above` | The install script stopped. It prints what to do to go back to the previous version if the bot was already stopped. |
