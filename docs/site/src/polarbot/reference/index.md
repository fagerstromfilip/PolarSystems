# PolarBot reference

Everything PolarBot has, with no steps: the building blocks for the *ultra-manual* level.

These pages are **generated from the source code** by a test in `kt/polarbot`
(`DocsReferenceTest`). The test renders them from the real definitions (the registered commands
and their level checks, the config structs, the systemd unit, the database after every
migration, the log-level table) and fails when a checked-in page differs, so a change to the
code cannot ship without its reference page. To regenerate after a change:

```sh
POLAR_UPDATE_DOCS=1 ./gradlew :polarbot:test --tests '*DocsReference*'
```

| Page | What is in it |
|---|---|
| [Commands](commands.md) | Every slash command and message command: subcommands, options (type, required, choices, limits), required level, DM availability |
| [Configuration file](configuration.md) | Every config key with its type, default and meaning |
| [Credentials](credentials.md) | The systemd credentials, their files and environment variables |
| [Files and directories](files.md) | Every path an installation uses |
| [Database](database.md) | Every table and column, with the personal data it holds and how long it is kept; the migrations |
| [Log levels](log-levels.md) | What each log level 0–10 posts |
| [Command line and exit codes](cli.md) | `polarbot` usage, exit statuses (including 78), gateway intents |

The units and scripts themselves are in the repository:
[`deploy/polarbot.service`](https://github.com/fagerstromfilip/PolarSystems/blob/rawhide/deploy/polarbot.service),
[`deploy/install.sh`](https://github.com/fagerstromfilip/PolarSystems/blob/rawhide/deploy/install.sh),
[`deploy/config.toml`](https://github.com/fagerstromfilip/PolarSystems/blob/rawhide/deploy/config.toml)
and [`kt/polarbot/config.example.toml`](https://github.com/fagerstromfilip/PolarSystems/blob/rawhide/kt/polarbot/config.example.toml).
