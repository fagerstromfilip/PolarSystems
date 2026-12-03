# Moderator guide

For members whose role has the Moderator level. You also have everything in the [player guide](player.md).

## Discord

Moderators use these commands. Each needs the Moderator level, and you can only act on members below you in both Discord's role order and PolarBot's levels.

| Do this | With |
|---|---|
| Warn, list warnings | `/warn`, `/warnings` |
| Time out, remove a time out | `/timeout`, `/untimeout` |
| Kick, ban, lift a ban | `/kick`, `/ban`, `/unban` |
| See the latest actions | `/modlog` |
| Look a member up | `/lookup` (history, account age, scanner activity) |
| Keep notes | `/note` |
| Clean up a channel | `/purge`, `/slowmode`, `/lock`, `/unlock` |
| Raid mode | `/raid on`, `/raid off`, `/raid status` |
| Analyze a message | `/scanner analyze` |
| Answer tickets | `/ticket` |
| Check a message | *Analyze with PolarBot* (right-click a message, Apps) |
| Look at a game server | `/server status` |

The scanner posts a card in the log channel with *Scam*, *Not scam* and *Undo* buttons. Moderators and above are never scanned.

## Minecraft

You need the `polarcraft.moderate` permission, which PolarBridge grants from your Discord role once you are linked.

- `/warn <player> [reason]`, `/kick <player> [reason]`
- `/mute <player> [duration] [reason]`, `/unmute <player>`
- `/ban <player> [reason]`, `/tempban <player> <duration> [reason]`, `/unban <player>`
- A duration is a number and a unit: `30m`, `2h`, `7d`.

Each action takes effect on the server at once and is sent to PolarManager, which enforces it wherever the player is linked. If PolarManager is unreachable the action is kept and sent later.

## Stormworks

`?warn`, `?kill`, `?ban`, `?unban` and `?msg`. `?man <command>` gives the details.

## Good practice

Always give a reason: the player sees it. Use warnings first, a timed mute or ban next, a permanent ban last.
