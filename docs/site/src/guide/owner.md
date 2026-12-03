# Server owner guide

For the person who runs the machine. You also have everything in the [admin guide](admin.md).

## What runs where

- **PolarBot** is the Discord bot. One jar, one systemd service.
- **PolarManager** runs on the game server machine. It starts and stops the game servers, relays chat and enforces moderation everywhere a person is linked.
- **PolarBridge** is the plugin or mod inside Minecraft. **PolarScript** is the Stormworks addon. Both talk to PolarManager on the same machine.

## Install

The quickest way is one line, see [Install with PolarInstall](../polarinstall/install.md). To do it by hand follow [Install (manual)](../polarbot/install.md). PolarBridge goes into the plugins or mods folder of each Minecraft server or proxy; [PLATFORMS](https://github.com/fagerstromfilip/PolarSystems/blob/rawhide/polarbridge/PLATFORMS.md) lists which jar fits which platform.

## Update and roll back

Read the [Changelog](../changelog.md), then follow [Update](../polarbot/update.md). It backs up the database and keeps the old jar. [Roll back](../polarbot/rollback.md) uses both. A new version may migrate the database, and an older one refuses to start on it.

## Release channels

| Channel | What it is |
|---|---|
| stable | Released versions only. Use this on a real server. |
| staging | The next release (`rc` builds). |
| nightly | Beta builds of the version after that. |
| rawhide | Every commit. May break. |

## Link PolarManager and Discord

Linking pairs the PolarManager only: its Minecraft and Stormworks bridges come with it, so you do not link each game server. Pairing with a one-time code, dialed out from your machine so no port needs opening, is planned for 0.8 and is not in the tools yet. Until then the manager is connected as set up by the install.

After that, `/server setup` in Discord creates the channels for a game server (chat, console, logs, status).

## Troubleshooting

- PolarBot will not start: `journalctl -u polarbot -e`. Exit status 78 means a configuration problem; see [Troubleshooting](../polarbot/troubleshooting.md).
- PolarBridge says it is not connected: run `/polarcraft status` in the game. The token file must be a regular file with mode 0600 or 0400.
- A link code does not work: codes expire and work once. Run the game's link command again for a new one.
- `polarmanager --version` shows which version is installed.

## Security

- Tokens and keys live in credentials files readable only by the service. Never paste them into Discord or a ticket.
- PolarBridge and PolarScript only talk to PolarManager on loopback. Do not expose that port.
- Give Admin and Owner only to people you trust with the machine's game servers.
- Read [Security](../security.md) and [Verify a release](../security/verify-release.md) before you install a download.
