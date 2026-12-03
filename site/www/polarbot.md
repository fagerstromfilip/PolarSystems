# PolarBot

PolarBot is a Discord moderation bot with a live scam and spam scanner. One process serves any number of Discord
servers, and each Discord server is set up with slash commands.

## In the current release (0.4.0)

- **Scam and spam scanner.** Every new and edited message in the scanned channels gets a score from 0 to 100,
  worked out on your own machine in about a millisecond. The score comes from the message's links, its text and the
  author's behaviour. Links to adult sites are a separate rule that never applies in age-restricted channels.
- **Mod cards** in the log channel with *Scam*, *Not scam* and *Undo* buttons. Moderators decide. Confirmed scam
  domains go on the Discord server's block list.
- **Moderation commands:** `/ban`, `/unban`, `/kick`, `/timeout`, `/warn`, `/modlog` and `/lookup`, with PolarBot's
  own permission levels (`/perms`).
- **Logging** from level 0 (nothing) to 10 (every event), batched so busy Discord servers stay within Discord's rate
  limits.
- `/help`, `/about` and `/privacy` also work in a DM with the bot, and some fun commands and `/gif` are included.

## Coming in 0.5.0 and 0.6.0 (being tested)

These are built and running on the testing bot. They are not in a release yet.

- **0.5.0:** `/check`, so anyone can ask whether a text or a screenshot looks like a scam; raid mode; `/purge`,
  `/lock` and `/slowmode`; moderator notes; your own scam phrases; a weekly report; and a log-everything mode.
- **0.6.0:** welcome messages, role menus, tickets and a public status page.

The [changelog](https://docs.polarsystems.net/changelog.html) lists what is in each release.

## Privacy in short

- Flagged messages are not stored. The mod card in Discord is the only record.
- The bot keeps punishment history for 180 days (moderator notes too, from 0.5.0), and shows each member their own data with
  `/privacy my-data`.
- No link from a message is ever fetched. The bot only talks to Discord and to public domain lists.

See [Privacy](privacy.html) for more.

## Run it yourself

PolarBot needs Java 21 or newer and uses about 200 to 400 MB of RAM. Install it with [PolarInstall](polarinstall.html)
or follow the [manual guide](https://docs.polarsystems.net/polarbot/install.html). The
[changelog](https://docs.polarsystems.net/changelog.html) lists every release.
