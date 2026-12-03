# Uninstall

`--uninstall` removes what PolarInstall installed: the service, the program and (on macOS and
Windows) the bundled Java runtime. **By default your configuration, token, database and backups
are kept**, so a later install picks up where you left off. `--purge` deletes those too.

Give the options to the one line, as on [Install with PolarInstall](install.md#express-plan-and-unattended):

macOS and Linux:

```sh
curl -fsSL https://get.polarsystems.net/install.sh | sh -s -- --uninstall
curl -fsSL https://get.polarsystems.net/install.sh | sh -s -- --uninstall --purge
```

Windows (PowerShell as Administrator):

```powershell
& ([scriptblock]::Create((irm https://get.polarsystems.net/install.ps1))) --uninstall
& ([scriptblock]::Create((irm https://get.polarsystems.net/install.ps1))) --uninstall --purge
```

It lists what it will remove and asks `Remove now?` (default no); `--yes` skips the question,
and `--plan` with `--uninstall` prints the commands and changes nothing. It never needs a token.
(On Linux it removes PolarManager as well when it finds its unit.)

## What is removed

| | Kept by default (removed with `--purge`) | Always removed |
|---|---|---|
| **Linux** | `/etc/polarbot` (config and token), `/var/lib/private/polarbot` (database), `/var/backups/polarbot`; and for PolarManager `/etc/polarmanager`, `/var/lib/polarmanager`, `/var/backups/polarmanager` and the bot's `polarmanager_token.cred` | the units, `/opt/polarbot` jar, `/opt/polarmanager`, the polkit rule |
| **macOS** | `/Library/Application Support/PolarSystems/polarbot` (config, token, database, backups), `/Library/Logs/PolarSystems`, the user and group `_polarbot` | the LaunchDaemon, `/Library/PolarSystems` (program and Java runtime) |
| **Windows** | `%ProgramData%\PolarBot` (config, token, database, backups, logs) | the Scheduled Task, `%ProgramFiles%\PolarSystems` (program and Java runtime) |

With `--purge` on Linux, the bundled Java runtime in `/opt/polarsystems/jre` (present only if the
installer had to copy one) is removed as well, but only when no PolarManager unit and no other PolarBot
instance is left; otherwise it stays for them.

On Linux the Java package and Tesseract stay installed: they belong to the system and other
programs may use them (`sudo apt remove openjdk-25-jre-headless tesseract-ocr` if you want them
gone). PolarInstall's download cache is not touched either; delete it by hand if you like:
`~/.cache/polarinstall`, `/var/cache/polarinstall` or `%ProgramData%\PolarInstall`.

`--purge` **cannot be undone**: it deletes the database with every server's settings and
punishment history. Make a [backup](../polarbot/backup.md) first if you might want it.

PolarInstall does not remove the bot from your Discord servers: kick it there (that also
deletes that server's rows from the database, see the
[manual Uninstall](../polarbot/uninstall.md#remove-it-from-one-discord-server-only)), and delete
the application in the Developer Portal if you are done with it.

## Without PolarInstall

The same steps by hand are on [Uninstall PolarBot](../polarbot/uninstall.md) (Linux). The scripts can also be run directly from an
unpacked `polarsystems-deploy.tar.gz`: `sudo ./deploy/install.sh --uninstall [--purge]`,
`sudo ./deploy/polarmanager/install.sh --uninstall [--purge]`,
`sudo ./deploy/macos/install.sh --uninstall [--purge]`, or on Windows
`powershell -NoProfile -ExecutionPolicy Bypass -File deploy\windows\install.ps1 -Uninstall [-Purge]`.

If something is refused, the messages and what to do are on [Troubleshooting](install.md#troubleshooting).
