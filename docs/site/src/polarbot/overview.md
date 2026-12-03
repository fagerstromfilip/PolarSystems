# PolarBot

PolarBot is a Discord moderation bot with a live scam and spam scanner. One process serves
any number of Discord servers; each server configures it with slash commands.

## What it does

- **Scam and spam scanner.** Every new and edited message in the scanned channels gets a
  score from 0 to 100, computed locally in about a millisecond, from its links (about 250 000
  known phishing domains, lookalike and Unicode-homoglyph domains, punycode, shorteners,
  masked links), its text (scam phrases, also in leetspeak; "move to Snapchat"-style funnels)
  and the author's behaviour (the same link in many channels, floods). Links to adult sites are
  a separate rule that never applies in age-restricted channels.
- **Mod cards** in the log channel with *Scam*, *Not scam* and *Undo* buttons. Moderators
  decide; confirmed scam domains go on the server's block list.
- **Moderation commands:** `/ban`, `/unban`, `/kick`, `/timeout`, `/untimeout`, `/warn`,
  `/warnings`, `/modlog`, `/lookup`, with PolarBot's own permission levels (`/perms`) and
  hierarchy checks. Channel tools: `/purge`, `/slowmode`, `/lock` and `/unlock` (also for the
  whole server); `/note` keeps moderator notes about a member.
- **Raid mode:** detects a wave of new members, alerts your mods and can lock the server
  (`/raid`).
- **Your own scam phrases** per server (`/scanner phrase`), and a **weekly report** in the log
  channel.
- **`/check`** lets anyone ask "is this a scam?" about text or a screenshot, privately, also in a
  DM with the bot.
- **Logging** from level 0 (nothing) to 10 (every event), batched so busy servers stay
  within Discord's rate limits.
- **Command visibility:** after `/perms authorize`, each role sees only the commands its level
  allows.
- `/help`, `/about`, `/privacy` and `/check` also work in a DM with the bot.

New servers start with the scanner on and actions enabled at the default thresholds (log 60,
delete 90, punish 97 with a 1 hour timeout). Servers that had PolarBot before the scanner
existed start in **log-only mode**. Try the scanner safely with `/scanner analyze`.

## What you need

| | |
|---|---|
| **Operating system** | Linux with systemd 250 or newer (for encrypted credentials): Debian 12+, Ubuntu 24.04+, Fedora 38+. Windows is not supported yet. |
| **Hardware** | 1 CPU core and 1 GB of free RAM are plenty for a few large servers: PolarBot runs on Java and uses about 200 to 400 MB (the unit caps memory at 1 GB). It needs a Java 21+ runtime on the server; the jar is built on your own computer, which needs a JDK 21+. |
| **Network** | Outbound HTTPS to Discord and to the domain lists. Inbound only if you use command visibility: HTTPS (443) and, for the certificate, HTTP (80). |
| **Discord** | An application with a bot user, the three privileged intents enabled, and the bot invited with the right permissions ([Install](install.md#1-create-the-discord-application)). |
| **Optional** | A domain name and nginx for the OAuth callback (command visibility). The `tesseract-ocr` package, so `/check` can read text in screenshots ([Install](install.md#optional-reading-text-in-images)). |

## Where to go next

- Want the building blocks? [How it works](how-it-works.md) and the [Reference](reference/index.md).
- Want step-by-step commands? [Install (manual)](install.md).
- Already running? [Configure](configure.md), [Update](update.md),
  [Back up and restore](backup.md), [Troubleshooting](troubleshooting.md).
