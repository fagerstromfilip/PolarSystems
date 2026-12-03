# Admin guide

For members whose role has the Admin level. You also have everything in the [moderator guide](moderator.md).

## Discord

- `/setup` chooses the log channel for moderation actions and scanner cards.
- `/config` shows or changes PolarBot's settings.
- `/scanner` configures the scam and spam scanner: rules per channel, allowed and blocked domains, custom phrases, exempt roles.
- `/raid settings` sets when raid mode starts. Moderators can already turn it on and off.
- `/welcome` and `/rolemenu` set up the welcome message and role menus.
- `/perms list` shows which role has which level.
- `/server setup`, `/server remove`, `/server start`, `/server stop` and `/server restart` connect a game server to Discord channels and control it.

The same settings are on the [dashboard](../dashboard/index.md).

## Levels

| Level | Who |
|---|---|
| User | Everyone |
| Moderator | Roles given Moderator with `/perms set` |
| Admin | Roles given Admin |
| Owner | The server owner, members with Discord's Administrator permission and roles given Owner |

Only an Owner can change levels with `/perms set` and `/perms remove`.

## Minecraft

The `polarcraft.admin` permission gives `/polarcraft status` (connection and game name) and `/polarcraft reload` (re-reads `config.yml` and reconnects). The `ranks:` section of `config.yml` maps Discord ranks to permission nodes.

PolarBridge servers have no operators: `/op` is blocked (also from the console and `/execute run`), existing ops are removed at start and every 5 seconds, and each removal is logged. The tools people used `/op` for are `/polartool <gamemode|tp|give|time|weather|whitelist> ...`, allowed by the node `polarcraft.tool.<name>` per rank (`polarcraft.admin` holds them all). `/ban`, `/kick` and `/mute` are the moderation commands. `allow_op: true` in `config.yml` switches this off.

## Stormworks

Admin commands: `?tpp`, `?bring`, `?freeze`, `?unfreeze`, `?hold`, `?crash`, `?revoke`, `?despawn`, `?setlimit`, `?nuke`, `?flares`, `?announce`, `?perf`, `?antilag`, `?workshop` and more. `?help` lists exactly what you can run and `?man <command>` explains each.
