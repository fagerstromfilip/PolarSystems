# Run polarweb

`polarweb` is the program behind `account.polarsystems.net`, `dash.polarsystems.net` and the search on `docs.polarsystems.net`. It is a Java 21 jar behind nginx, with its own SQLite database.

| | polarweb |
|---|---|
| Unit | `polarweb` |
| Port (loopback) | 8790 |
| Jar, config | `/opt/polarweb`, `/etc/polarweb` |
| Database | `/var/lib/polarweb/polarweb.db` |
| Hosts | account, dash, docs |
| PolarManager client | `web` (can start and stop) |

The unit runs as the system user `polarweb` under the same kind of sandbox as PolarBot: read-only system, no home directories, no capabilities, only the internet, IPv6 and Unix sockets, and a writable state directory only. Every step that needs `sudo` is yours: DNS, certificates (see the nginx templates in `deploy/nginx/sites/`) and the Discord application.

## Install and update

On your workstation, with a clean checkout of what you ship:

```sh
./deploy/deploy.sh server polarweb             # the newest v* tag (or: polarweb <ref>)
```

On the server, from the staged directory:

```sh
cd ~/deploy/polarweb/src && sudo ./deploy/polarweb/install.sh
```

`install.sh` creates the user `polarweb` and the group `polarweb-bot`, backs up the database to `/var/backups/polarweb/` (10 newest kept) before installing the jar, keeps the previous jar as `polarweb.jar.prev`, installs the unit and starts it. On the first run it installs `/etc/polarweb/config.toml` from a template and already asks for the secrets of the tables enabled in it (`[discord]`, `[manager]`). Edit the template afterwards (for example `client_id`) and restart the unit; to enable `[bot]`, edit it and run `install.sh` again.

### Credentials

`install.sh` makes the random secrets itself, never prints them and encrypts them with `systemd-creds`; it asks (hidden input) only for the two that come from elsewhere.

| Credential | Source | Used for |
|---|---|---|
| `session_key` | generated | hashes of email codes and recovery codes, form tokens |
| `device_key` | generated | the trusted-device marks of the sign-in limiter |
| `audit_key` | generated | the audit log's hash chain |
| `pepper` | generated | added to every password before hashing |
| `totp_key` | generated | encrypts authenticator-app secrets |
| `bot_api_key` | generated, only with a `[bot]` table | shared with PolarBot: the same value is written to `/etc/polarweb/` and `/etc/polarbot/` in one run |
| `manager_token` | the PolarManager client's token | taken from `/etc/polarmanager/handoff/<client>.token` when it exists (then deleted), else typed |
| `discord_client_secret` | typed, with a `[discord]` table | the Discord application's OAuth2 secret |

Which of the last three are asked for depends on which tables are in the config, so enabling `[bot]` later is: edit the config, run `install.sh` again, restart the bot. `--reset NAME` replaces one credential.

Each secret is at least 32 bytes (`discord_client_secret`: 16; `manager_token`: 32 to 256 printable characters) and has no trailing newline. polarweb refuses to start (exit status 78, not restarted) when one is missing or too short; the journal says which.

## Back up and restore

Back up, together:

1. **The database**: copy `polarweb.db`, `polarweb.db-wal` **and** `polarweb.db-shm` together while the unit is stopped, or better, make a consistent copy while it runs, **as the service user** (never as root: a root-owned `-wal` or `-shm` file stops the service from opening the database):
   `sudo -u polarweb sqlite3 /var/lib/polarweb/polarweb.db ".backup '/var/lib/polarweb/manual.db'"` (or `VACUUM INTO '...'`), then move the copy out of the state directory. `install.sh` already makes a copy at every update.
2. **The keys**: `/etc/polarweb/*.cred` **and** `/var/lib/systemd/credential.secret`. The database holds data that only the keys can read, and the `.cred` files only decrypt on this machine (with its host key). Keep both in your encrypted backup. Without the keys a restored database has users who cannot sign in.

What each key does when lost or changed:

| Key | Effect |
|---|---|
| `session_key` | Open email codes and links and **every recovery code stop working** (recovery codes are checked with it). |
| `pepper` | Every password stops working; everyone must reset. |
| `totp_key` | Every authenticator app stops working; its owners need a passkey or a recovery code. |
| `device_key` | Trusted-device marks reset; people get the extra checks again. |
| `audit_key` | Old audit rows no longer verify. |

Restore: stop the unit, put the database back (remove its `-wal` and `-shm`), start it. The jar must be the same version or newer than the one that wrote the database.

## Check the audit log

```sh
sudo polarweb audit verify
```

Prints whether the hash chain is unbroken; it exits non-zero when a row was changed or removed.

## Accounts and roles from the server

`install.sh` installs `/usr/local/sbin/polarweb`, which runs the program as the service user with its credentials. Every change is audited.

```sh
sudo polarweb account make-owner you@example.org      # the first owner: the account must exist and be confirmed
sudo polarweb account demote-owner you@example.org
sudo polarweb account recover person@example.org      # removes password and second steps, ends sign-ins, emails a reset link
sudo polarweb role grant person@example.org game_admin            # all game servers
sudo polarweb role grant person@example.org game_admin --game mc1 # one game server
sudo polarweb role revoke person@example.org game_admin [--game mc1]
```

`role grant` needs the person to have a passkey or an authenticator app. `recover` is for people who lost every way to sign in; make sure the request really comes from that address.

## Troubleshooting

```sh
sudo systemctl status polarweb
sudo journalctl -u polarweb -n 50 --no-pager
curl -s -H 'Host: account.polarsystems.net' http://127.0.0.1:8790/healthz   # ok
```

- **Exit 78 right after start:** a secret or the config is wrong; the first journal line says which key. Fix, `sudo ./deploy/polarweb/install.sh` again.
- **421 from the site:** the `Host` is not one of the configured hosts, or nginx does not pass it. Check `[hosts]` and the nginx file.
- **No emails:** `sudo postqueue -p`, and [Email for polarweb](email.md).
- **"PolarBot is not reachable":** the bot has no internal API yet, or the socket group is wrong. Check `ls -l /run/polarbot/web.sock` (group `polarweb-bot`, mode 0660) and the bot's journal. The bot's drop-in needs `PrivateUsers=no` as well (its unit has `PrivateUsers=yes`, which hides the group).
- **"The game-server manager is not reachable":** `sudo systemctl status polarmanager`, and that the `web` client exists in its config and the token was installed (`install.sh` again).
- **Rate limited (429 from nginx):** more than 10 requests a second from one address.
- **Roll back:** stop the unit, copy `polarweb.jar.prev` over `polarweb.jar`, restore the backup from `/var/backups/polarweb/`, start it.
- **Uninstall:** `sudo ./deploy/polarweb/install.sh --uninstall [--purge]`; `--purge` also removes the config, credentials, database and backups, and the bot's `bot_api_key.cred`: remove the bot's drop-in (the `LoadCredentialEncrypted=bot_api_key` line) first, or the bot will not start.
