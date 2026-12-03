# Privacy and data

PolarSystems is self-hosted. Whoever runs a component (the *operator*) is responsible for the
data it handles; nothing is sent to the PolarSystems project. This page says exactly what
PolarBot processes, what it stores, where, and for how long, so operators can write their own
privacy notice and answer their members' questions. Today it covers PolarBot; the other
components will be added as they ship: so far PolarBot and the PolarSystems account site
(`polarweb`).

## PolarBot in short

- **Messages are analysed in memory and not stored.** A flagged message is shown on a mod
  card in the server's log channel; that card, in Discord, is the only record.
- **The only personal data kept in the database is punishment history, moderator notes and
  tickets**: bans, unbans, kicks, timeouts and warnings, the notes moderators write with
  `/note`, with the user's and the moderator's Discord IDs, the reason or note text and the
  time, and for each ticket (`/ticket`) the opener's ID, the thread and the times. Each entry
  is deleted after **180 days** (a ticket: after it was closed).
- **`/check` stores nothing.** The text and images a member gives `/check` (or `/scanner analyze`)
  are analysed in memory, the text in an image is read by the Tesseract program on your server,
  and the image, the text and the result are never stored or logged; only the member sees the
  answer.
- **No user URL is ever fetched.** Links are judged by their text. PolarBot talks only to
  Discord (including its CDN, for the images someone gives `/gif`, `/check` or `/scanner
  analyze`) and downloads the public domain lists you configure.
- Members can see everything stored about them with **`/privacy my-data`** (also in a DM with
  the bot); `/privacy info` summarises this page.

## PolarSystems accounts (`polarweb`)

The account site (`account.` host), the dashboard (`dash.`) and the documentation search are one program, `polarweb`.
It keeps one SQLite database (`polarweb.db`) on the operator's machine. Nothing is copied from PolarBot or the game-server
manager: what they know about a person is fetched live when the person asks for it (the data download) or when a page
needs it.

| Data | Personal? | Kept |
|---|---|---|
| Account (`accounts`): email address, display name, password as an Argon2id hash with a server-side pepper, when it was made and verified | Yes | Until the person deletes it; an account whose address is never confirmed is deleted after **7 days** |
| Passkeys (public key, name, dates), authenticator app secret (encrypted), recovery codes (hashes only) | Yes | Until removed or the account is deleted |
| Sign-ins and sessions (`signins`, `sessions`): device label (browser and system), shortened IP address, times; session tokens only as hashes | Yes | Ended sign-ins are deleted after **30 days** |
| Devices (`devices`) and failure counters: a random device ID, failed attempts | Pseudonymous | A device unused for 400 days |
| Emailed codes and links (`email_codes`), sign-in handoffs, Discord link states | Only as hashes | Until used or expired, then deleted by the hourly clean-up |
| The Discord link (`discord_links`): the Discord user ID of the linked account | Yes | Until unlinked or the account is deleted |
| Role grants (`role_grants`) | Yes | Until revoked or the account is deleted |
| Audit log (`audit`): what happened, when, the result, shortened IP address, device label, the account (see below) | Yes | **1 year** |

- **Audit log.** Every entry is chained to the one before it with a keyed hash, so an owner can check that nothing was
  changed (`polarweb audit verify`, or "Verify chain" in the dashboard). When an account is deleted, its entries stay
  but the account is replaced by a pseudonymous ID that nobody can trace back without the server's secret key. When
  the 1-year limit deletes old entries, the hash of the last one deleted is kept, so the rest still verifies.
- **Data download and deletion.** "Download my data" on the account site gives one JSON file with everything above
  that belongs to the account, plus what PolarBot and the manager store about the linked Discord account. It never
  contains a password, hash, code or secret. "Delete my account" removes the account, its passkeys, authenticator app,
  recovery codes, sign-ins and Discord link at once, rewrites its audit entries to the pseudonymous ID, and sends a
  confirmation mail to the old address. By default it first asks the manager to unlink the person's game accounts;
  if a ban or mute is in force the manager refuses, nothing is deleted, and the person can untick the box to delete
  the account and keep the game links. Both need a fresh step-up (password, passkey, authenticator app or recovery
  code). An owner account cannot be deleted on the web; the operator first runs `polarweb account demote-owner`.
- **Passwords and the breach list.** A new password is checked against the Have I Been Pwned range API
  (`api.pwnedpasswords.com`): only the **first 5 characters of the password's SHA-1 hash** leave the server, never the
  password or its full hash. If that service does not answer, a built-in list of common passwords is used instead.
- **Cookies.** Only what a sign-in needs: a session cookie per site, a device cookie (a random ID) and short-lived
  cookies for steps in progress, plus a theme cookie if you pick one. No analytics, no advertising, nothing from other
  hosts, so no cookie banner. Every cookie is listed at <https://polarsystems.net/cookies>.
- **Terms and policy.** An account stores which version of the [privacy policy](https://polarsystems.net/privacy) and
  terms its owner accepted, and when (`terms_acceptance`), and is deleted with the account. The sites also keep
  anonymous totals (route, status, error counts, latency; no IP address, account or cookie) for 90 days.
- **Logs.** The service logs route templates, status codes and a short keyed reference to an account, never an email
  address, password, token or code. The audit log above is the record of what people did.
- **Mail.** Sign-up, reset and security notices go through the operator's mail server (`smtp_host`).

## What is processed in memory

| What | Why | How long |
|---|---|---|
| Message text, attachment names, mentions, the author's account age and join date | Scanning | While the message is scanned (milliseconds) |
| Per-member fingerprints of recent messages (a 64-bit hash, channel and message ID, time; at most 32 per member and server) | Hacked-account and flood detection | Each entry 2 minutes (swept every minute) |
| The last 200 messages per channel (Discord's own data, in the bot's cache) | "Before/after" text of edits and deletes in the log channel | Until pushed out or the bot restarts |
| Members, roles and channels of the servers the bot is in | Permission and hierarchy checks | Until the bot restarts |
| The image and caption given to `/gif` or Make GIF | Making the GIF | While the GIF is made (seconds); the GIF is sent and not kept |
| The channel's last 50 messages, for `/steal` | Finding the newest image someone else posted | While the command runs (seconds) |
| The times of your `/ping`s in the last 10 minutes | `/ping`'s mood and its easter egg | 10 minutes, or until the bot restarts |
| The text and images given to `/check`, "Check with PolarBot" or `/scanner analyze`; an image is re-encoded into a temporary file (deleted right after) and read by `tesseract` | Rating the text, and the text in the image | While the command runs (seconds, at most 10 for reading an image); nothing is stored or logged, only the user ID and the rating are logged. `/check` is limited to 5 uses a minute per person, counted in memory |
| Join times and account ages of new members (at most 100 per server) | Raid detection | Until pushed out by newer joins or the bot restarts |

## What is stored, and for how long

All of it is in one SQLite database on the operator's machine. The complete list of tables and
columns is generated from the code in [Database](polarbot/reference/database.md).

| Data | Personal? | Kept |
|---|---|---|
| Punishment history (`mod_actions`, `warnings`) | Yes: user and moderator IDs, reason, time | 180 days, purged every hour |
| Moderator notes (`mod_notes`) | Yes: the user's and the author's IDs, the note text, time | 180 days, purged every hour |
| Tickets (`tickets`) | Yes: the opener's ID, the thread and channel IDs, open and close time, the close reason (up to 200 characters); never the conversation | 180 days after the ticket was closed, purged every hour; open tickets stay until closed |
| Training examples (`training_examples`) | No: anonymized (mentions, IDs, names, invite codes, e-mail addresses and link paths replaced); no server or user ID; the day only | Until the operator exports them (`polarbot export-training`), which deletes them |
| `/perms authorize` grant (`guild_oauth`) | The ID of the admin who authorized; the OAuth refresh token, encrypted | Until replaced, revoked, or the bot leaves the server |
| Scanner counters (`scan_stats`) | No: two numbers per server and day | 30 days |
| Raid mode and detected waves (`raid_state`, `raid_events`), channel locks (`channel_locks`, `channel_lock_overwrites`) | No: times, a count of joins, channel, role and member IDs of the permissions a lock changed | While raid mode or a lock lasts (waves: 30 days); until the bot leaves the server |
| Custom scam phrases (`custom_phrases`) | No: the server's own words | Until the bot leaves the server |
| Welcome message and auto-role (`welcome_settings`), role menus (`role_menus`, `role_menu_roles`) | No: the server's own text, channel and role IDs | Until the bot leaves the server |
| Server settings, `/perms` roles, scanner rules, allow/block lists | No | Until the bot leaves the server |

Notes about a member are **moderator records**, treated like the punishment history: the member
can see them with `/privacy my-data` (the text, the server and the date, not which moderator
wrote it), and they are not deleted on request before the 180 days are up. A server's moderators
can remove a note earlier with `/note remove`. Moderators also see the notes about a member in
`/lookup`. The note text is not copied to the log channel; when a note is added or removed the log
shows who it concerns, which moderator did it and the note's id, and nothing else.

The **weekly report** is computed from counters and counts already kept (scanner counters, the
punishment history, notes and raid waves) and posted in the log channel as counts only: no message
text, and no user names beyond the moderators' action counts. It stores one thing, the week it was
last sent.

When the bot is removed from a server, **every row of that server is deleted at once**,
including its punishment history and notes.

## What goes to Discord

- **Log channel posts.** Depending on the server's [log level](polarbot/reference/log-levels.md),
  PolarBot posts events (from scanner punishments at level 1 up to every message at level 10)
  in the server's own log channel. They are stored by Discord like any message, under the
  server's control. PolarBot does not keep them.
- **Log everything** (off by default; an admin turns it on with `/config log-everything`). Then
  PolarBot **copies the full text of every message and edit** in the server, with attachment
  names, sizes and links, embeds, stickers and polls, PolarBot's own messages and actions, and the
  name, channel and IDs of every other Discord event, into the log channel. Members' messages are
  therefore stored a second time, by Discord, in that channel. A server that turns this on should
  say so in its own privacy notice and keep the log channel staff-only. PolarBot itself still
  keeps nothing.
- **Moderation tool entries.** `/purge`, `/slowmode`, `/lock`, `/unlock`, raid mode and `/note`
  post a short entry in the log channel (log level 2 or higher): who did it, where and how many,
  never the deleted text or the note's text. `/purge` stores nothing at all.
- **Mod cards** contain the flagged message's text and its domains, so moderators can decide.
- **Audit log reasons** for actions the scanner takes (`PolarBot scanner: score 97`).

## What the operator's system logs

The service logs to the system journal (`journalctl -u polarbot`). Log lines contain **server,
channel and user IDs** (for example "scanner flagged a message" with the author's ID and the
score) but never message text, tokens or secrets. How long the journal keeps them is the
operator's choice (`/etc/systemd/journald.conf`, `MaxRetentionSec=`). nginx keeps no access log
for the OAuth callback.

## Outbound connections

| To | Why |
|---|---|
| `discord.com`, `gateway.discord.gg` | The Discord API and gateway |
| The configured threat lists and adult-site lists (by default `raw.githubusercontent.com`) | Downloading the domain lists, every 24 hours |
| `discord.com/api/oauth2/token` | Only when a server uses `/perms authorize` |
| `api.pwnedpasswords.com` | `polarweb` only: the first 5 characters of a new password's SHA-1 hash, to refuse leaked passwords |
| `discord.com/api` | `polarweb` only: when a person links their Discord account (OAuth) |

## For operators

- Point your members to `/privacy info` and `/privacy my-data`, and name a contact for data
  questions. Requests to delete an entry before 180 days go to the server's staff, who can
  remove a note with `/note remove` and anything else by hand (see [Database](polarbot/reference/database.md)); a bot that leaves a
  server deletes everything of that server.
- If you change retention or add logging, update your own privacy notice.
