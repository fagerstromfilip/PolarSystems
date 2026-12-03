# Install PolarBot (manual)

This page installs PolarBot on one Linux server, step by step: every command, what
it does and what you should see. The jar is built on your own computer and copied to the server;
nothing is compiled on the server. It takes under an hour.
The result is exactly what `deploy/install.sh` sets up; the [Reference](reference/index.md)
lists every file and setting by name.

Commands are for **Debian/Ubuntu** and **Fedora**; where they differ, both are shown. Lines
starting with `sudo` change the system; the others run as your normal user.

> **Before you start:** you need a Linux server with systemd 250 or newer (Debian 12+, Ubuntu
> 24.04+, Fedora 38+) and about 1 GB of free RAM (PolarBot uses about 200 to 400 MB; the unit caps
> it at 1 GB), a computer with Git and a JDK 21 or newer to build on (it can be your laptop), and a
> Discord account that can add bots to your server.

## 1. Create the Discord application

1. Open <https://discord.com/developers/applications> and choose **New Application**. Give it
   a name (members will see it as the bot's name).
2. On **General Information**, copy the **Application ID**. You need it for the invite link.
3. On **Bot**:
   - choose **Reset Token**, copy the token and keep it somewhere safe for step 7. It is shown
     only once, and anyone with it controls your bot;
   - under **Privileged Gateway Intents**, enable **Presence Intent**, **Server Members
     Intent** and **Message Content Intent**. Without them Discord refuses the connection and
     the bot stops with exit status 78.
4. Invite the bot to your server: open this link in a browser, with your application ID in
   it, and pick the server.

   ```text
   https://discord.com/oauth2/authorize?client_id=<APPLICATION_ID>&scope=bot%20applications.commands&permissions=1099511721094
   ```

   The number grants exactly: Kick Members, Ban Members, View Audit Log, View Channels, Send
   Messages, Manage Messages, Embed Links, Read Message History and Timeout Members.
   Optionally add **Manage Server** to the bot's role later so that joins can be attributed to
   invites at log level 5.
5. In your server's settings, drag PolarBot's role **above** the roles of members it should be
   able to moderate. Discord does not let a bot act on members whose top role is above its own.

## 2. Check the server

```sh
systemd --version | head -n1
systemd-creds --version | head -n1
```

Both print `systemd 250` or a higher number (for example `systemd 252 (252.33-1~deb12u1)`).
If `systemd-creds` is missing or older than 250, this guide does not work on that system:
the bot's secrets are stored with it.

## 3. Install Java on the server

PolarBot is written in Kotlin and runs on Java 21 or newer. The server only needs the runtime,
not the compiler.

Debian/Ubuntu:

```sh
sudo apt update
sudo apt install openjdk-25-jre-headless
```

(Use `openjdk-21-jre-headless` if your release has no 25.) Fedora:

```sh
sudo dnf install java-latest-openjdk-headless
```

Check it:

```sh
java -version
```

prints a version of 21 or higher, for example `openjdk version "25.0.4" …`. The unit runs
`/usr/bin/java`; if your Java is somewhere else, `command -v java` shows where.

### Optional: reading text in images

From 0.5.0, `/check` and `/scanner analyze` can read the text in a screenshot with Tesseract. It
is optional: without it they work on text only, and PolarBot logs one line at startup saying
image reading is off (`deploy/install.sh` also prints a hint at its end).

```sh
sudo apt install tesseract-ocr
sudo systemctl restart polarbot
```

The Debian and Ubuntu package already includes the English language data (`tesseract-ocr-eng`),
which is the only language PolarBot uses. PolarBot looks for `tesseract` on the unit's `PATH`
once, at startup, so restart it after installing. The program runs as the
bot's own service user inside the unit's sandbox and its memory limit; PolarBot reads one image
at a time (at most 8 MB and 3000 × 3000 pixels), see [Privacy and data](../privacy.md).

## 4. Get the source and build the jar (on your computer)

You need Git and a JDK 21 or newer (not just the runtime) on the machine you build on.

```sh
git clone https://github.com/fagerstromfilip/PolarSystems.git
cd PolarSystems
git checkout "$(git describe --tags --abbrev=0 --match 'v[0-9]*' origin/HEAD)"
git log -1 --oneline
```

The checkout is the newest release tag (for example `v0.4.0`); the last command shows the commit
you are about to build, and the running bot shows the same commit in `/about`. Then build:

```sh
./gradlew :polarbot:shadowJar -Ppolarbot.channel=stable \
  -Ppolarbot.gitRev="$(git rev-parse --short HEAD)" -Ppolarbot.buildDate="$(date -u +%Y-%m-%d)"
```

- The three `-P` settings are baked into the jar and shown by `/about` and the first log line.
  They are optional; without them the bot reports `unknown` and channel `dev`.
- The first build downloads Gradle and the dependencies and takes a few minutes.

It ends with `BUILD SUCCESSFUL`. The jar is `kt/polarbot/build/libs/polarbot.jar`:

```sh
java -jar kt/polarbot/build/libs/polarbot.jar --help
```

prints the usage (and exits with status 2, which is expected for `--help`):

```text
usage: polarbot [--config <path>]
       polarbot export-training --out <file.jsonl> [--config <path>]
```

## 5. Copy the jar to the server

Copy the jar and the `deploy/` folder to the server:

```sh
ssh <server> mkdir -p PolarSystems
scp kt/polarbot/build/libs/polarbot.jar <server>:PolarSystems/polarbot.jar
scp -r deploy <server>:PolarSystems/deploy
```

(The maintainers use `deploy/deploy.sh <ssh-host> stable` for this; see the shortcut at the end.)
The next steps run on the server, in `~/PolarSystems`.

## 6. Install the jar and the config file

```sh
sudo install -d -m 0755 /opt/polarbot
sudo install -m 0644 polarbot.jar /opt/polarbot/polarbot.jar
sudo install -d -m 0755 /etc/polarbot
sudo install -m 0644 deploy/config.toml /etc/polarbot/config.toml
```

- `/opt/polarbot/polarbot.jar` is the program the service runs (with `java -jar`).
- `/etc/polarbot/config.toml` is the [config file](reference/configuration.md). The one from
  `deploy/` only sets the log format; every other setting has a sensible default. It must never
  contain secrets (the bot refuses to start if it does).

If you will set up command visibility ([next page](install-web.md)), set your public URL now:

```sh
sudoedit /etc/polarbot/config.toml
```

and add:

```toml
[web]
public_url = "https://bot.example.org"
```

with your own host name instead of `bot.example.org`.

## 7. Store the secrets

The bot token is stored **encrypted** with `systemd-creds`: only systemd can decrypt it, and
only for the running service. `read -s` reads it without showing it and without putting it in
your shell history.

```sh
sudo -v
read -rsp "Bot token: " TOKEN; echo
printf '%s' "$TOKEN" | sudo systemd-creds encrypt --name=discord_token - /etc/polarbot/discord_token.cred
unset TOKEN
sudo chmod 0600 /etc/polarbot/discord_token.cred
```

Paste the token from step 1 at the prompt and press Enter. `sudo -v` asks for your password
first, so the password prompt does not get in the way of the pipe. `systemd-creds` prints
nothing, or on its very first use a note that it created the machine's credential key.

The unit also loads the two OAuth credentials for command visibility. Set them up now with
[Command visibility: OAuth and nginx](install-web.md) (recommended), or, to run without command
visibility for now, remove those two lines from the unit in the next step.

## 8. Install and start the service

```sh
sudo install -m 0644 deploy/polarbot-jvm.service /etc/systemd/system/polarbot.service
```

Only if you skip command visibility for now:

```sh
sudo sed -i '/^LoadCredentialEncrypted=\(discord_client_secret\|oauth_key\):/d' /etc/systemd/system/polarbot.service
```

Then:

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now polarbot
systemctl status polarbot --no-pager
```

`status` shows `Active: active (running)`. The unit runs `java -jar /opt/polarbot/polarbot.jar` as
a throw-away system user in a strict sandbox and creates the data directory `/var/lib/polarbot` on first start (see
[the security model](how-it-works/security-model.md#the-systemd-sandbox)).

## 9. Check the log

```sh
sudo journalctl -u polarbot -n 30 --no-pager
```

A good start looks like this (shortened; each line starts with a time stamp, the level and the
logger name):

```text
INFO  … - starting polarbot version="0.4.0" rev="1a2b3c4" built="2026-11-11" channel="stable" config=/etc/polarbot/config.toml
INFO  … - no cached list yet kind=threat source=destroylist
INFO  … - connected guilds=1 bot=1234…
INFO  … - registered global commands count=…
INFO  … - list updated kind=threat source=destroylist bytes=…
```

- `no cached list yet` is normal on the first start; the lists are downloaded within a minute
  (`list updated`) and cached for the next start.
- Without OAuth credentials you also see `OAuth credentials not configured; command visibility
  sync and the web server are disabled`.
- Global commands can take a few minutes to appear in Discord the first time.

If the service is not running, see [Troubleshooting](troubleshooting.md).

## 10. Set it up in Discord

In your server:

1. `/setup log_channel:#mod-log` chooses the log channel for mod cards and logs. PolarBot checks it
   can post there.
2. `/perms set role:@Moderators level:Moderator` (and `Admin` for your admins) gives your staff
   roles their levels. Members with *Administrator* and the server owner are always Owner.
3. `/perms authorize` (Owner, after [command visibility](install-web.md) is set up) so each role
   sees only its commands.
4. `/scanner status` shows the scanner settings. New servers start with the scanner on and
   actions enabled at the defaults (card from 60, delete from 90, 1 hour timeout from 97). Try
   it with `/scanner analyze text:…`.

[Configure](configure.md) explains the settings in detail.

## Shortcut: the install script

Steps 6–8 (and the credentials of the next page) are what `deploy/install.sh` does in one go.
Run it on the server from the directory that contains `polarbot.jar` and the `deploy/` folder
(`~/PolarSystems` above):

```sh
sudo ./deploy/install.sh
```

It needs `java` on the PATH, asks for every missing secret with hidden input, never overwrites an
existing config file, backs up the database and keeps the previous jar as `polarbot.jar.prev`
before it replaces anything. The maintainers run `deploy/deploy.sh <ssh-host> stable` from a
checkout of the release tag: it builds `polarbot.jar` and `polarmanager.jar` locally and copies
them, with the tree at that tag, to `~/deploy/polarbot/src` on the server; then
`cd ~/deploy/polarbot/src && sudo ./deploy/install.sh` there.
