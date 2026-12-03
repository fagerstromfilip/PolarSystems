# PolarSystems

Open-source tools for running game communities: a Discord bot that catches scams, a manager that
runs and connects your game servers, and the in-game parts for Minecraft and Stormworks.
Everything here is **AGPL-3.0-or-later** and self-hosted: no message, player or server data
leaves your own machine.

| Component | What it does | Language | Status |
|---|---|---|---|
| [**PolarBot**](kt/polarbot) | Discord moderation bot with a live scam/spam scanner | Kotlin | ✅ In production (see [CHANGELOG](CHANGELOG.md)) |
| [**polar-scan**](kt/polar-scan) | The scanner engine, no Discord dependency (reused for game chat and email) | Kotlin | ✅ |
| [**PolarScript**](polarscript) | Stormworks server addon: vehicle limits, anti-lag, economy, moderation | Lua | ✅ Imported, being connected |
| [**PolarManager**](kt/polarmanager) | Runs the game servers and connects everything: bot ↔ Minecraft ↔ Stormworks | Kotlin | ✅ In production |
| [**polarweb**](kt/polarweb) | Accounts (`account.polarsystems.net`), the dashboard (`dash.polarsystems.net`) and the docs search | Kotlin | 🚧 Testing; see [Run polarweb](docs/site/src/operations/polarweb.md) |
| **PolarCraft** | Minecraft Java (Paper) plugin: account linking, chat relay, moderation, ranks | Java | 🚧 Designing |

## PolarBot

### What it does

- **Scam and spam scanner.** Every message in monitored channels gets a score from 0 to 100,
  computed locally in about a millisecond. It looks at:
  - links: about 250 000 known phishing domains, lookalike domains (`dіscord.com` with a Cyrillic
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

- Flagged messages are **not** stored. The mod card in Discord is the only record.
- Personal data kept: punishment history (bans, kicks, timeouts, warnings), deleted automatically
  after **180 days** and shown to each user by `/privacy my-data`; and, for admins who run
  `/perms authorize`, their user ID as the authorizing admin until the authorization is revoked.
  The full list per table is on docs.polarsystems.net (PolarBot → Reference → Database).
- Training examples for the future classifier are anonymized (no user or server IDs, no names).
- No user URL is ever fetched. The bot only talks to Discord and the public threat/adult-domain lists.

Contact for support and data protection: **contact@polarsystems.net**.

### Run it yourself

Needs Java 21 or newer. The bot uses about 200 to 400 MB of RAM (the production unit caps it at 1 GB).

```sh
./gradlew :polarbot:shadowJar
POLARBOT_DISCORD_TOKEN=... java -jar kt/polarbot/build/libs/polarbot.jar --config kt/polarbot/config.example.toml
```

Secrets never go in the config file: in production they are systemd credentials. The full server
setup (systemd, nginx, OAuth, updates, rollback) is in the [PolarBot docs](docs/site/src/polarbot/overview.md).

## Development

```sh
./gradlew build                                  # compiles and tests every Kotlin module
(cd crates/polarscript-tests && cargo test)      # PolarScript's Lua suite (the only Rust left)
```

Every release gets a [CHANGELOG](CHANGELOG.md) entry before it is deployed and announces itself in
each server's staff channel. See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).

| Branch | Meaning |
|---|---|
| `rawhide` | Every merged change (default branch) |
| `nightly` | Fast-forwarded nightly from `rawhide` when CI is green |
| `staging` | Release candidate |
| `stable` | Tagged releases |

## License

Everything in this repository is **AGPL-3.0-or-later** ([LICENSE](LICENSE)). If you run a modified
version as a service, you must offer its source code to its users (`/about` links to it).
Old pre-Rust code is not part of this repository and is not covered by this license.
