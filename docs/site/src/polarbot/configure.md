# Configure PolarBot

PolarBot is configured in two places:

- **on the server**, by the operator: the [config file](reference/configuration.md) and the
  [credentials](reference/credentials.md). They apply to the whole bot. Changes need a
  restart.
- **in Discord**, per server, by its staff: slash commands. Changes apply at once and are stored
  in the database.

## On the server

### The config file

```sh
sudoedit /etc/polarbot/config.toml
sudo systemctl restart polarbot
sudo journalctl -u polarbot -n 20 --no-pager
```

The file is TOML; every key is optional and documented in
[Configuration file](reference/configuration.md). Common changes:

| You want to | Set |
|---|---|
| Use your own host name for the OAuth callback | `[web] public_url = "https://bot.example.org"` |
| Serve the [status page](#status-page) without OAuth | a `[web]` section, e.g. `[web]` and `bind = "127.0.0.1:8787"`; the web server then runs even without the OAuth credentials |
| More detail in the journal while debugging | `[log] level = "polarbot=debug,info"` (and back to `"info"` afterwards) |
| Logs for a log collector | `[log] json = true` |
| Your own or extra threat lists | `[[scanner.threatlists]]` entries (they replace the defaults, so list the defaults too if you want to keep them) |
| No adult-site category | `[scanner] adultlists = []` |
| Test commands in one server instantly | `[discord] dev_guild_id = <server ID>` (development only) |

A typo or an unknown key stops the bot at startup with a message such as
`polarbot: invalid config: line 3: unknown field …`; `systemctl status polarbot` shows it.

### Credentials

To replace a credential (for example after resetting the bot token in the Developer Portal),
encrypt the new value over the old file and restart:

```sh
sudo -v
read -rsp "Bot token: " TOKEN; echo
printf '%s' "$TOKEN" | sudo systemd-creds encrypt --name=discord_token - /etc/polarbot/discord_token.cred
unset TOKEN
sudo systemctl restart polarbot
```

The same works for `discord_client_secret`. `sudo ./deploy/install.sh --token` and
`sudo ./deploy/install.sh --secrets` do the same from the repository (`--secrets` also
generates a new `oauth_key`, which makes every server run `/perms authorize` again).

## In Discord

Every command, option and required level is listed in [Commands](reference/commands.md);
`/help command:<name>` explains one inside Discord.

### First steps in a new server

| Step | Command | Who |
|---|---|---|
| Choose the log channel for cards and logs | `/setup log_channel:#mod-log` | Admin |
| Give staff roles their levels | `/perms set role:@Mods level:Moderator`, `/perms set role:@Admins level:Admin` | Owner |
| Let each role see only its commands | `/perms authorize` (needs [OAuth](install-web.md)) | Owner |
| Ping a role on scanner punishments | `/scanner mod-role role:@Mods` | Admin |
| Check everything | `/config view`, `/scanner status`, `/perms list` | Admin |

### Logging

`/config log-level level:<0–10>` chooses how much is posted in the log channel; each level adds
to the ones below it. The default is **2** (scanner punishments and moderation through
PolarBot). See [Log levels](reference/log-levels.md) for exactly what each level adds. Level 1
or higher is needed for scanner cards.

`/config announcements-channel` chooses where "PolarBot updated to vX.Y.Z" notices go. Without
one, PolarBot uses a channel named like `staff-announcements`, `staff-news`,
`mod-announcements`, `staff-updates` or `bot-updates` that it can post in, and otherwise the
log channel.

`/config log-everything enabled:True` (Admin) goes further than level 10: PolarBot then logs at level
10 whatever the log level is, and also posts the **full text of every message and edit** (long
messages are split over up to four embeds, the rest is cut), attachment names, sizes and links
(as plain code, not clickable), embeds, stickers and polls, PolarBot's own messages and actions,
and the name, channel and IDs (never the contents) of every other Discord event. Nothing in the
log channel itself, or in a thread under it, is ever logged, and mentions never ping anyone. It
produces a lot of posts (when they pile up the oldest are dropped) and **copies your members'
messages into the log channel**: keep that channel staff-only and mention it in your server's
privacy notice. At level 10 and in this mode, messages from other bots or webhooks that have no text
(embed-only posts, such as another logging bot's log) are skipped, so two logging bots cannot copy
each other's posts forever; bot messages with text are still logged. `/config view` shows whether it is on; `/config log-everything enabled:False` turns
it off.

### Weekly report

PolarBot posts one embed in the log channel every **Monday at 09:00 UTC** about the week before
(Monday to Sunday, UTC): messages the scanner flagged and acted on, punishments in total,
by kind and by moderator (the five busiest, the bot counted as "PolarBot (scanner)"), notes
added and raid waves detected, each compared with the week before. It holds **counts only**,
never message text. A quiet week gets a one-line post. It needs a log channel and log level 1 or
higher (log everything counts as level 10); each server gets it once a week (a bot that was down at 09:00 sends it later that week,
a failed post is not retried).

`/config weekly-report enabled:False` turns it off (it is on by default); `/config view` shows
the state. Purge, slowmode, lock and raid mode events are not in the "Punishments" numbers,
which count what the punishment history records (bans, unbans, kicks, timeouts and warnings).

### Raid mode

PolarBot counts new members joining. When **10 members join within 60 seconds** (accounts younger
than 7 days count double) it posts an alert in the log channel that pings the staff role set with
`/scanner mod-role`, even at log level 0. The alert comes once per wave, not once per join.

| What | Command | Default |
|---|---|---|
| How many joins within the window raise an alert (3 to 100) | `/raid settings joins:` | 10 |
| The window in seconds (10 to 600) | `/raid settings window:` | 60 |
| Lock the server automatically on an alert | `/raid settings auto-lock:True` | **off** |
| See the settings and whether raid mode is on | `/raid settings` (no options), `/raid status` | |
| Turn raid mode on or off by hand | `/raid on`, `/raid off` | |

Locking a whole server by itself is surprising, so **automatic locking is off**: the alert then
offers *Lock server* and *Dismiss* buttons, and pressing *Lock server* starts raid mode. With
auto-lock on, the alert says the server is locked and has an *End raid mode* button. A lock denies
sending messages, thread creation and reactions for `@everyone` in every text, announcement,
forum and media channel PolarBot can manage; roles with the Moderator level or higher and the bot
keep access. Ending raid mode (`/raid off` or the button) puts every channel back exactly as it
was; channels you locked one by one with `/lock` stay locked. On a large server raise `joins` so a
busy hour does not alert. Settings and raid mode survive a restart. The alert and the log
entries are posted when there is a log channel; without one the wave is still counted and the
server locked as configured.

### Channel tools and notes (Moderators)

| Command | Does |
|---|---|
| `/purge amount: [user:] [contains:] [bots:]` | Deletes up to `amount` (1 to 100) of the newest messages in the channel that match the filters (it looks through the latest 500). Pinned messages and messages older than 14 days are never deleted (Discord does not allow bulk deleting those); you are told how many were skipped. Needs Manage Messages and Read Message History. The log entry has counts, not the deleted text. |
| `/slowmode seconds: [channel:]` | Sets the slowmode (0 to 21600 seconds). Needs Manage Channel. |
| `/lock [channel:] [reason:] [server:]`, `/unlock [channel:] [server:]` | Lock a channel (or with `server:True` every channel PolarBot can manage) and put it back exactly as it was. `/unlock server:True` restores only what a server lock locked. Needs View Channel, Manage Channels and Manage Roles. |
| `/note add\|list\|remove` | Moderator notes about a member (up to 1000 characters), kept 180 days, shown in `/lookup`. Any moderator can remove any note of the server. See [Privacy and data](../privacy.md). |

All of them are Moderator-level, work only in servers, appear in the audit log and, at log level 2
or higher, in the log channel.

### Welcome messages and an automatic role (Admin)

| Command | Does |
|---|---|
| `/welcome set channel: message:` | Posts `message` (up to 1000 characters) in `channel` when a member joins. The text can use `{user}` (mentions the new member), `{server}` (the server's name) and `{count}` (the member count). |
| `/welcome test` | Shows you the message and what is set up, only to you; nothing is posted. |
| `/welcome off` | Stops the message (the text is kept, `/welcome set` turns it on again). |
| `/welcome autorole role:`, `/welcome autorole-off` | Gives every new member a role. |

The only mention that ever notifies is the new member, and only when the text uses `{user}`. Bots
are never welcomed, and nothing is posted or given while [raid mode](#raid-mode) is on. The
auto-role needs Manage Roles and must be below PolarBot's own highest role; a role with a powerful
permission (Administrator, Manage Server, Manage Roles, Manage Channels, Ban, Kick, Timeout, Manage
Messages, Mention Everyone, Manage Threads, Manage Webhooks, View Audit Log, Manage Nicknames,
Move, Mute or Deafen Members, Manage Expressions or Manage Events) is refused. The role must also be
below your own highest role (the server owner can pick any). A member who still has to pass
Membership Screening gets the message at once and the role as soon as they pass it. If posting or the role fails PolarBot logs it (at most
once an hour per server) and does not retry. Nothing about members is stored.

### Role menus (Admin)

`/rolemenu create channel: title: [description:]` posts a message; `/rolemenu add message: role:
[label:] [emoji:]` puts a **button** on it for a role (up to 25 per menu, `message` is the
message's id or link) and `/rolemenu remove message: role:` takes one off. A member presses a
button to get that role and presses it again to give it up; only that role changes, and the answer
is visible only to them. PolarBot refuses roles at or above its own highest role, roles that belong
to a bot or integration and roles with a powerful permission (the list above), and checks again when
a member presses a button that adds a role. Channel-level permission overwrites of a menu role are
not checked. Roles you add must be below your own highest role (the server owner can add any), and
pressing is limited to one press per member every 3 seconds. Every change has an audit log reason.
PolarBot needs Manage Roles. A menu whose message is deleted is forgotten the next time the menu is
changed; deleting its channel forgets it at once.

### Tickets

`/ticket panel channel:` (Admin) posts an **Open a ticket** button in a text channel. A member who
presses it gets a private thread named `ticket-<their name>` in that channel, and PolarBot adds
them and pings the moderator role once (the one set with `/scanner mod-role`; without one nobody is
pinged). Discord does not add a mentioned role's members to a private thread, so PolarBot also adds
the staff itself: every member with a Moderator or Admin role from `/perms` (or the `/scanner
mod-role`), up to 50, bots skipped. Each member can have **one open ticket per server**; a second press links to the open one.

| Command | Who | Does |
|---|---|---|
| `/ticket close [reason:]` | The member who opened the ticket, or any Moderator | Closes the ticket from inside its thread: the thread is archived and locked and the close is recorded. |
| `/ticket add user:` | Moderator | Adds a member to the ticket you run it in. |

PolarBot needs **Create Private Threads, Manage Threads and Send Messages in Threads** (and View
Channel and Send Messages) in the panel's channel; the command names what is missing. Opening and
closing are posted in the log channel at log level 2 or higher, without any message content. A
ticket stores only the member's ID, the thread and the times (and the close reason), and is deleted
180 days after it was closed; members see theirs with `/privacy my-data` (see
[Privacy and data](../privacy.md)). Deleting a ticket thread by hand closes its ticket, and deleting the panel's channel closes the
server's open tickets of that panel. A ticket thread that Discord archived because nobody wrote in
it and that was never closed stays open until someone runs `/ticket close`.

### Status page

PolarBot serves a public status page at `https://<your host>/status` and the same as JSON at
`/status.json` (version, release channel, uptime, number of servers, gateway ping and the start
time). It shows no server names and nothing about members, and answers are cacheable for 30
seconds. It uses the [web server](install-web.md) behind nginx: after updating from a release that
did not have it, copy the new site file and reload nginx once
([step 4](install-web.md#4-the-full-site)). It also works without the OAuth credentials if the
config has a `[web]` section.

### Check and images

`/check` is open to everyone and needs no setup. To let it read text in screenshots, install
`tesseract-ocr` on the server ([Install](install.md#optional-reading-text-in-images)).

### The scanner

A cautious way to start in an existing community:

1. `/scanner actions enabled:False`: **log-only mode**. The scanner posts cards but deletes
   and punishes nothing.
2. Watch the cards for a few days. Press **Scam** or **Not scam** on each: this teaches the
   block list, lifts wrong punishments and collects anonymized training examples.
3. Adjust: `/scanner thresholds log:60 delete:90 punish:97`, `/scanner punishment
   action:Timeout duration:1h`, `/scanner allow domain:example.com` for domains your community
   uses, `/scanner channel` / `/scanner exempt-role` for places and roles to skip.
4. `/scanner actions enabled:True` when you trust it.

| Setting | Command | Default |
|---|---|---|
| Scanner on/off | `/scanner enable`, `/scanner disable` | on |
| Log-only mode | `/scanner actions enabled:` | actions on (servers that had PolarBot before the scanner: off) |
| Thresholds | `/scanner thresholds log: delete: punish:` (1–100, log ≤ delete ≤ punish) | 60 / 90 / 97 |
| Punishment at the punish threshold | `/scanner punishment action: duration:` | Timeout, 1 hour (1 minute to 28 days) |
| Hacked accounts (same link in 3+ channels in 2 min) | `/scanner hacked action:` | Delete the messages and time out |
| Discord invites | `/scanner invites allow:` | flagged |
| Which channels | `/scanner channel-mode mode:` and `/scanner channel channel: rule:` | all channels |
| Skipped roles | `/scanner exempt-role role: exempt:` | none (Moderators and above are always skipped) |
| Allow and block lists | `/scanner allow`, `/scanner block`, `/scanner unlist` | empty |
| Own scam phrases | `/scanner phrase add`, `remove`, `list` (Admin; up to 50, weight 1 to 5) | none |
| Adult-site links | `/scanner nsfw-links action:` | Delete (servers that had PolarBot before 0.3.1: Log) |

`/scanner analyze` (and right-click a message → Apps → *Analyze with PolarBot*) shows what the
scanner would do with a text or message under the current settings, without doing anything.
[The scanner](how-it-works/scanner.md) explains the rules and the score.
