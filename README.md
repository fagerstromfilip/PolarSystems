# PolarSystems: self-hosted Minecraft & Stormworks server manager with a Discord bot

Run your game community from your own machine: a Discord moderation bot with an anti-scam scanner,
a server manager that starts, stops and connects Minecraft and Stormworks servers (chat relay,
account linking, shared bans), and the plugin and addon that run in the games.
**AGPL-3.0-or-later**, self-hosted.

**Website:** [www.polarsystems.net](https://www.polarsystems.net) ·
**Docs:** [docs.polarsystems.net](https://docs.polarsystems.net) ·
**Community:** [Discord](https://discord.gg/JUjhp4tD4j)

## Status

This is a pre-1.0 project by one developer. The current version is in [VERSION](VERSION) (a beta),
and there is no tagged GitHub release yet.

| Component | What it does | Language | Status |
|---|---|---|---|
| [**PolarBot**](kt/polarbot) | Discord moderation bot with a local scam/spam scanner | Kotlin | In use ([CHANGELOG](CHANGELOG.md)) |
| [**polar-scan**](kt/polar-scan) | The scanner engine, no Discord dependency (also scans relayed game chat) | Kotlin | In use |
| [**PolarManager**](kt/polarmanager) | Runs the game servers (Linux, systemd) and connects bot, Minecraft and Stormworks | Kotlin | In use; user docs not written yet |
| [**PolarBridge**](polarbridge) | Minecraft plugin/mod: Bukkit family, Velocity, Fabric, NeoForge ([platforms](polarbridge/PLATFORMS.md)) | Java | Testing (headless smoke tests) |
| [**PolarScript**](polarscript) | Stormworks dedicated server addon: vehicle limits, anti-lag, economy, moderation | Lua | Testing; PolarManager link off by default |
| [**polarweb**](kt/polarweb) | Web dashboard for server admins ([run it](docs/site/src/operations/polarweb.md)) | Kotlin | Testing; no public instance of the dashboard |
| **Accounts** | Sign-in service at [accounts.polarsystems.net](https://accounts.polarsystems.net), source in [PolarSystems-Backend](https://github.com/fagerstromfilip/PolarSystems-Backend) | Kotlin | Live |

## Quickstart: PolarBot from source

You need a JDK 21 or newer and a Discord application with a bot token. Under **Bot** in the Discord
Developer Portal, enable the Presence, Server Members and Message Content intents, then invite the
bot (replace `<APPLICATION_ID>`):

```text
https://discord.com/oauth2/authorize?client_id=<APPLICATION_ID>&scope=bot%20applications.commands&permissions=1099511721094
```

```sh
git clone https://github.com/fagerstromfilip/PolarSystems.git
cd PolarSystems
./gradlew :polarbot:shadowJar
printf '[database]\npath = "polarbot.db"\n' > polarbot.toml
read -rs POLARBOT_DISCORD_TOKEN && export POLARBOT_DISCORD_TOKEN   # paste the token, press Enter
java -jar kt/polarbot/build/libs/polarbot.jar --config polarbot.toml
```

Then run `/setup log_channel:#mod-log` in your server. All settings are in
[config.example.toml](kt/polarbot/config.example.toml).

For a permanent installation, use the installer (PolarBot on Windows, macOS and Linux;
PolarManager on Linux) from the [download page](https://www.polarsystems.net/download), or follow
the [docs](https://docs.polarsystems.net/quick-start.html). The bot uses about 200 to 400 MB of RAM.
There is no public invite link for a hosted PolarBot yet.

## PolarBot

### What it does

- **Scam and spam scanner.** Every message in monitored channels gets a score from 0 to 100,
  computed locally in about a millisecond. It looks at:
  - links: public lists of known phishing domains, lookalike domains (`dіscord.com` with a Cyrillic
    `і`, `steamcommunlty.com`), punycode, shorteners and deceptive masked links;
  - text: scam phrases (also in leetspeak), critical phrases such as "I accidentally reported
    you", and "move to Snapchat"-style romance funnels;
  - behaviour: hacked accounts posting the same link in many channels, floods;
  - adult-site links, as a separate rule that never applies in age-restricted channels.
- **Mod cards** in the log channel with *Scam* / *Not scam* / *Undo* buttons. Mods decide; the
  bot learns domains from their decisions.
- **Moderation:** `/ban`, `/kick`, `/timeout`, `/warn`, `/modlog`, `/lookup`, with role-based
  permission levels (`/perms`). After `/perms authorize`, every role sees only the commands it may use.
- **Logging** from level 0 (nothing) to 10 (every event), batched so busy servers don't hit
  Discord's rate limits.
- **`/help`**, **`/about`** and **`/privacy`** also work in DMs.

Servers that already had PolarBot before the scanner arrived start in **log-only mode**: the
scanner posts cards but deletes or punishes nothing until an admin runs
`/scanner actions enabled:True`. New servers get the normal actions (delete at 90, 1 h timeout at
97); turn them off with `/scanner actions enabled:False`. Try anything safely with `/scanner analyze`.

### Privacy

- Messages are scanned on your own machine. Flagged messages are **not** stored; the mod card in
  Discord is the record.
- Punishment history (bans, kicks, timeouts, warnings) is deleted automatically after **180 days**;
  users can see theirs with `/privacy my-data`. What each table holds is in the
  [database reference](https://docs.polarsystems.net/polarbot/reference/database.html).
- Training examples for a future classifier are anonymized (no user or server IDs, no names).
- Links that users post are never fetched.

Contact for support and data protection: **contact@polarsystems.net**.

## Development

```sh
./gradlew build                                  # compiles and tests every Kotlin module
(cd crates/polarscript-tests && cargo test)      # PolarScript's Lua suite (the only Rust left)
```

Every release gets a [CHANGELOG](CHANGELOG.md) entry before it is deployed and announces itself in
each server's staff channel. See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).

Development happens on `rawhide` (the default branch). The workflows promote it to `nightly`,
`staging` and `stable` (tagged releases); those are not published in this repository yet.

## How this is built

PolarSystems is built by one person with heavy AI assistance (Claude). Most of the code and documentation is written by
AI agents. The owner decides what gets built, runs the servers and publishes the releases.

- **Checks:** automated tests in the repository, plus review passes done by another AI model. That is not an independent
  human security audit, and nobody should read it as one.
- **Not everything has been tried for real:** the status column above says what is in testing.
- **CI:** results are public under the Actions tab, including when they fail.
- **Verify it yourself:** it is all AGPL-3.0-or-later. Read the code before you trust it with your server.
- **Security reports:** see [SECURITY.md](SECURITY.md).

## License

Everything in this repository is **AGPL-3.0-or-later** ([LICENSE](LICENSE)). If you run a modified
version as a service, you must offer its source code to its users (`/about` links to it).
Older code that is not in this repository is not covered by this license.
