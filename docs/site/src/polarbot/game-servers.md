# Game servers in Discord

Link a PolarManager (the program that runs your game servers) to a Discord server. Afterwards `/server setup` creates a category per game with `#console`, `#logs`, `#chat` and `#status`, and `/server start|stop|restart|status` control the servers. With the extra grant `server_create` (`polarmanager link bot --grant chat,server_read,server_control,server_create`) an Admin can also create new Paper servers with `/server create`, and change them with `/server version|channel|icon|address` (the address players join on, shown on the `#status` card), after a confirm button that accepts the Minecraft EULA.

## Pairing

1. On the machine that runs PolarManager, with the official PolarBot: `sudo polarmanager link bot`. For a PolarBot on the same machine: `sudo polarmanager link bot --local`. It prints a one-time code such as `ABCD-EFGH-JKLM`, valid for 10 minutes.
2. In Discord an **Admin** of the server you want to link runs `/link polarmanager code:ABCD-EFGH-JKLM`.
3. PolarManager shows the Discord server's name and asks you to confirm (`y`). Nothing is linked until you do.
4. Run `/server setup` in Discord.

The **manager dials out** to the bot over TLS (`wss://bot.polarsystems.net/v1/manager`), so it works behind NAT, with no port forwarding. A code works once, is checked only by the bot, and is tied to the Discord server that redeems it. A Discord server gets five wrong tries per 10 minutes. The secret the two sides then use is made by your manager, never appears in Discord, and the bot stores only its hash.

## What the bot may do

You decide: by default chat, reading the server list and `start|stop|restart|status`. The **console** only with `--console`; `--grant chat,server_read,server_control,console` sets the list exactly. PolarManager enforces it on every message, whatever the bot asks for. `--grant ...,moderate` also lets the bot see moderation and chat-filter events in `#logs` (with players' linked Discord, Minecraft and Steam ids) **and issue bans and kicks in your games**; only give it to a bot you run yourself. Ranks are never granted.

## Several Discord servers, one manager

Run `polarmanager link bot` again for each one (up to `[pairing] max_guilds`, default 8) and confirm each. A Discord server can have one manager at a time. `polarmanager links` lists them.

## Unlinking

Either side: `sudo polarmanager unlink` on the machine, or `/server unlink` in Discord (Admin). The channels stay. Every pairing, link and unlink is written to PolarManager's audit log and the bot's log.

## Running the bot yourself

Set `[links] listen = "127.0.0.1:8790"` in the bot's config and let a TLS reverse proxy serve `wss://<your bot>/v1/manager` (see `deploy/nginx/sites/bot.example.org.conf`). The older way still works: `[manager] url` plus the `polarmanager_token` credential makes the bot dial one manager for every server.
