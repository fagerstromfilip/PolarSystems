# What it changes on your system

Everything PolarInstall installs, by operating system. All three install scripts do the same
things in the same order: stop the service, back up the database, replace the program, keep
the configuration and stored token, start the service again. Running PolarInstall again is an
update; it never overwrites your `config.toml`. No port is opened: the bot connects out to
Discord, nothing connects in (until you set up [command visibility](../polarbot/install-web.md)
yourself).

Besides the files below, PolarInstall only downloads what is listed on
[Install with PolarInstall](install.md#what-the-script-does), into a temporary folder it
deletes afterwards, and into its cache.

## Linux

Run through `sudo`; the scripts are `deploy/linux/deps.sh`, `deploy/install.sh` and, if chosen,
`deploy/polarmanager/install.sh`. The result is exactly the [manual install](../polarbot/install.md)
with the OAuth part left out (`--no-oauth`).

| What | Where |
|---|---|
| Java | the distribution's package, so it gets security updates with the system: `openjdk-25-jre-headless` (else `openjdk-21-jre-headless`) with apt, `java-25-openjdk-headless` (else `java-21-openjdk-headless`) with dnf. Only if neither can be installed, the Temurin runtime PolarInstall carries goes to `/opt/polarsystems/jre`. The units run `/usr/bin/java` when it is Java 21 or newer, else that runtime |
| Tesseract | the package `tesseract-ocr` (apt) / `tesseract` (dnf), when the component is ticked (it is in *Recommended*) |
| PolarBot program | `/opt/polarbot/polarbot.jar`, the previous one as `polarbot.jar.prev` |
| PolarBot config | `/etc/polarbot/config.toml` (kept when it exists) |
| Bot token | `/etc/polarbot/discord_token.cred`, encrypted with `systemd-creds` |
| PolarBot data | `/var/lib/private/polarbot` (the database), backups in `/var/backups/polarbot` (the 10 newest) |
| PolarBot service | the systemd unit `polarbot` (`/etc/systemd/system/polarbot.service`): starts at boot, runs sandboxed as a dynamic user, restarts after a crash but not after exit status 78 (a configuration error) |
| Logs | `journalctl -u polarbot` |
| PolarManager (if chosen) | `/opt/polarmanager/polarmanager.jar`, `/etc/polarmanager/config.toml` (from `config-standalone.toml`: one `polarbot` client, no game servers), its token and the bot's copy of it encrypted with `systemd-creds` (`/etc/polarmanager/*.cred`, `/etc/polarbot/polarmanager_token.cred`), `/var/lib/polarmanager`, `/var/backups/polarmanager`, the unit `polarmanager`, the system user `polarmanager` and the polkit rule `/etc/polkit-1/rules.d/50-polarmanager.rules` |

It needs systemd 250 or newer (for `systemd-creds`) and checks that first, before it installs
anything, naming what is missing.

## macOS

Run through `sudo` by `deploy/macos/install.sh`. PolarBot runs as a LaunchDaemon, so it starts
with the Mac, before anyone logs in.

| What | Where |
|---|---|
| Java | the Temurin runtime, copied to `/Library/PolarSystems/jre` (owned by root; replaced when you update) |
| PolarBot program | `/Library/PolarSystems/polarbot/polarbot.jar` (and `.prev`) |
| Config | `/Library/Application Support/PolarSystems/polarbot/config.toml` (kept when it exists) |
| Bot token | `/Library/Application Support/PolarSystems/polarbot/credentials/discord_token`, owner `root`, group `_polarbot`, mode 0640, in a directory owned by `root:_polarbot` with mode 0750. The service account can read the token but not replace it or put anything next to it |
| Data | `/Library/Application Support/PolarSystems/polarbot/data` (mode 0700, owner `_polarbot`); backups in `.../polarbot/backups` (the 10 newest) |
| Logs | `/Library/Logs/PolarSystems/polarbot.log` |
| Service | the LaunchDaemon `net.polarsystems.polarbot` (`/Library/LaunchDaemons/net.polarsystems.polarbot.plist`): runs at load, is restarted after a non-zero exit (at most once every 30 s; launchd cannot skip exit status 78, so a configuration error is retried until you fix it, the log says what is wrong) |
| User | a hidden system user and group `_polarbot` (cannot sign in, no home), created with a free ID below 500 |

Look at the service with `sudo launchctl print system/net.polarsystems.polarbot`; restart it
with `sudo launchctl kickstart -k system/net.polarsystems.polarbot`.

## Windows

Run from an elevated PowerShell by `deploy\windows\install.ps1`. The bot runs as a **Scheduled
Task**, not as a Windows Service: `java.exe` is not a service program, and a real service
would need a third-party wrapper that PolarInstall would have to download and trust as well.
The task starts when the computer starts, whether or not anyone is logged in.

| What | Where |
|---|---|
| Java | the Temurin runtime, copied to `%ProgramFiles%\PolarSystems\jre` (replaced when you update) |
| PolarBot program | `%ProgramFiles%\PolarSystems\PolarBot\polarbot.jar` (and `.prev`), and `run-polarbot.cmd` next to it |
| Config | `%ProgramData%\PolarBot\config.toml` (kept when it exists) |
| Bot token | `%ProgramData%\PolarBot\credentials\discord_token`. Only SYSTEM, Administrators and the service account (read only) can open the folder or the file; inheritance is switched off and the owner is Administrators |
| Data | `%ProgramData%\PolarBot\data`; backups (Administrators and SYSTEM only) in `%ProgramData%\PolarBot\backups`, the 10 newest |
| Logs | `%ProgramData%\PolarBot\logs\polarbot.log` |
| Service | the Scheduled Task `\PolarSystems\PolarBot`: trigger *At startup*, runs as `NT AUTHORITY\LOCAL SERVICE` (a low-privilege account), no time limit, keeps running on battery. Its action is `cmd.exe /d /c ""%ProgramFiles%\PolarSystems\PolarBot\run-polarbot.cmd""` |

`run-polarbot.cmd` sets the credentials folder, runs `java.exe -jar polarbot.jar --config …`
with its output appended to the log, and starts the bot again 10 seconds after it exits, except
after exit status 78 (a configuration error): fix `config.toml`, then start the task again with
`Start-ScheduledTask -TaskPath '\PolarSystems\' -TaskName PolarBot`. (The task's own restart
settings only cover a failed launch, so this loop is what restarts a crash.)

The installer sets the owner and permissions of its folders on every run and refuses to use a
folder or file that someone else made or changed; the messages are on
[Troubleshooting](install.md#troubleshooting).

## Secrets at rest: how well is the token protected?

Differently on the three systems, and not equally well:

- **Linux:** the token is **encrypted** with `systemd-creds` (with the machine's key) and only
  decrypted into the service's private memory when it starts.
- **macOS and Windows:** the token is stored as a **file that only the service account and
  administrators can read. It is not encrypted.** Anyone who can act as an administrator on
  that computer (or read its disk when it is not encrypted) can read it. This is weaker than
  Linux. Keep the disk encrypted (FileVault, BitLocker) and the administrator account
  yours alone. Using the Keychain or Windows' DPAPI would need changes to the bot and may
  come later.

In every case the token never appears on a command line, in an environment variable of the
installer, in a log or on screen. If you think a token has leaked, reset it in the Discord
Developer Portal (**Bot**, *Reset Token*) and set the new one by running the install again with
`--token-file`.
