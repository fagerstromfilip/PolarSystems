## help.ftl: /help. Every registered command needs help-<cmd>-summary, -example, -details and
## -examples, plus help-<cmd>-opt-<option> for each option of a command without subcommands, or
## help-<cmd>-sub-<sub> and help-<cmd>-sub-<sub>-opt-<option> for each subcommand and its
## options (tests in commands/help.rs check this, so no command ships without help).

## Command and option descriptions (max 100 chars)
cmd-help-desc = Show the commands you can use, or explain one command or topic
cmd-help-opt-command-desc = A command to explain in detail
cmd-help-opt-topic-desc = A topic to explain: how the scanner works, permission levels or privacy

## Overview
help-title = PolarBot help
# Args: $level (the caller's level in this server).
help-intro-guild = The commands you can use in this server (your level: **{ $level }**). For details run `/help command:` and pick a command.
help-intro-dm = The commands that work in this DM. Run `/help` in a server to see the server commands your level allows there. For details run `/help command:` and pick a command.
help-topics = More: `/help topic:` explains how the scanner works, the permission levels and privacy.
help-group-general = General
help-group-moderation = Moderation
help-group-scanner = Scanner
help-group-configuration = Configuration
help-group-privacy = Privacy
help-group-fun = Fun
help-fun-note = jokes and games; `/help command:` with a name tells what each one does.

## Command details
# Args: $level.
help-detail-level = **Required level:** { $level }
# Args: $level (the lowest level any subcommand needs).
help-detail-level-subs = **Required level:** { $level } or higher, depending on the subcommand
help-detail-dm-ok = Also works in a DM with PolarBot.
help-detail-guild-only = Only works in a server.
help-detail-examples = **Examples**
help-detail-options = Options
help-detail-no-options = This command has no options.
help-option-required = required
help-option-optional = optional
# Args: $level.
help-cannot-run = You can't run this here: it needs the { $level } level. See `/help topic:` Permission levels.
# Args: $level.
help-your-level = Your level here: { $level }
help-dm-footer = Run /help in a server to see your level there.
# Overview footer, second line. Args: $contact (support e-mail).
help-support = Support: { $contact }
# Args: $name.
help-unknown-command = There is no command called `{ $name }`. Run `/help` to see the commands.

## Topics
# A continuation line may not start with `*` (Fluent reads it as a variant), so bold line
# starts are written as { "**" }.
help-topic-scanner-title = How the scanner works
help-topic-scanner-body = PolarBot scans every new and edited message in the scanned channels and gives it a **score from 0 to 100**: how likely it is a scam or spam.
    { "**" }What it looks at**
    - Links: lookalike and homoglyph domains (`dіscord.com`, `steamcommunlty.com`), punycode, IP addresses, link shorteners, suspicious endings and masked links that hide where they go.
    - About 250 000 known phishing domains from two public threat lists, refreshed daily, plus your own block list (`/scanner block`). A listed domain alone scores at least 90.
    - Content: scam phrases (also in leetspeak), Discord invites, mass mentions and `@everyone` attempts. A new account or a member who just joined only counts together with a link or a scam phrase.
    - Behaviour: the same link in 3 or more channels within 2 minutes (a hacked account; scores at least 97) and message floods.
    - Phrases that almost only appear in scams ("I accidentally reported you", "verify your account to avoid a ban") score at least 90 even without a link, unless the message is clearly *about* a scam (a warning, a quote, "someone sent me…").
    - Your own phrases (`/scanner phrase add`, up to 50 per server): each has a weight from 1 to 5 and only ever adds to a score; all of them together in one message add at most as much as the strongest ordinary scam phrase.
    - Moving you off Discord: "add me on Snapchat, it's in my bio", "texting from my alt because I'm shy", "text me on my main account", a link to a Discord profile. One of these is harmless; several together are a known scam pattern.
    - Recent punishments of the author.
    - Separately from the score, links to adult sites (`/scanner nsfw-links`; never in age-restricted channels).
    { "**" }What it does** (defaults in brackets, change them with `/scanner thresholds`)
    - Score at or above **log** (60): a card is posted in the log channel. Nothing else happens.
    - At or above **delete** (90): the message is also deleted.
    - At or above **punish** (97): the author is also punished (`/scanner punishment`, default a 1 hour timeout).
    In **log-only mode** (`/scanner actions enabled:False`) it never deletes or punishes, it only posts cards. Servers that had PolarBot before the scanner start in log-only mode.
    { "**" }Who is skipped:** members with the Moderator level or higher, exempt roles (`/scanner exempt-role`) and exempt channels (`/scanner channel`). Links to allowed domains (`/scanner allow`) skip the link checks, unless the domain is on a threat list or your block list.
    { "**" }Cards** need a log channel and log level 1 or higher. Moderators can press **Scam** (confirms it and blocks its risky domains), **Not scam** (lifts the punishment) or **Undo**; on a log-only card, **Delete & time out** acts on it. Nothing about a flagged message is stored: the card is the record.
help-topic-levels-title = Permission levels
help-topic-levels-body = PolarBot has four permission levels. Each level can do everything the levels below it can.
    - **User**: everyone. `/help`, `/about`, `/check`, `/gif`, `/steal`, `/privacy`, the Fun commands, and closing your own ticket with `/ticket close`.
    - **Moderator**: `/ban`, `/unban`, `/kick`, `/timeout`, `/untimeout`, `/warn`, `/warnings`, `/modlog`, `/lookup`, `/note`, `/purge`, `/slowmode`, `/lock`, `/unlock`, `/raid on`, `/raid off`, `/raid status`, `/ticket add` and `/ticket close` in any ticket, `/scanner analyze` and the buttons on scanner cards. The scanner skips Moderators and above.
    - **Admin**: also `/setup`, `/config`, `/welcome`, `/rolemenu`, `/ticket panel`, the rest of `/scanner` (including your own scam phrases), `/raid settings` and `/perms list`.
    - **Owner**: also `/perms set`, `/perms remove` and `/perms authorize`.
    { "**" }How your level is decided:** members with the Administrator permission, and the server owner, are always Owner. Everyone else gets the highest level of their roles, given with `/perms set role:@Role level:Moderator`; without one they are User.
    { "**" }Moderating other members:** you can only act on members below you, both in Discord's role order and in PolarBot's levels (the server owner may act on anyone), and PolarBot's own role must be above the member's.
    { "**" }Who sees which command:** until an Owner runs `/perms authorize` once, the staff commands are hidden from everyone but administrators. After it, each role sees exactly the commands its level allows, kept up to date when levels change. The level check in PolarBot always applies, whatever Discord shows.
help-topic-privacy-title = Privacy
help-topic-privacy-body = - **Messages** are analysed in memory by the scanner and not stored. The same goes for what you give `/check`, also images: it reads the text in them in memory and stores nothing.
    - **Punishment history** (bans, kicks, timeouts and warnings), **moderator notes** (`/note`) and **tickets** (who opened one, and when) are the only personal data kept. Each entry is deleted 180 days after it was made (a ticket: after it was closed).
    - **Scanner training examples** are anonymized before they are saved: no names, IDs or links.
    - **Logs** go to the server's own log channel; PolarBot doesn't keep them. A server can turn on "log everything", which copies the full text of members' messages there.
    - **Server settings** are deleted when PolarBot leaves the server.
    `/privacy info` has the full details and the privacy policy; `/privacy my-data` shows what is stored about you.

## /about
help-about-summary = Show PolarBot's version, build, license and source code.
help-about-example = /about
help-about-details = Shows the running version of PolarBot, the commit and date it was built from, its release channel, its license (AGPL-3.0-or-later) and a link to its source code. Anyone can use it, also in a DM with PolarBot.
help-about-examples = `/about`

## /gif
help-gif-summary = Turn an image into a GIF, optionally with a caption on top.
help-gif-example = /gif image: caption: when the code compiles first try
help-gif-details = Makes a looping GIF of the image you attach (PNG, JPEG, WebP or GIF; animations keep their frames, up to 150). With a caption, the text is drawn in a white bar above the picture. The GIF is at most 512 pixels on its longest side. Anyone can use it: in a server, in a DM with PolarBot, and, after adding PolarBot to your account, in any server or DM. Right-click a message → Apps → **Make GIF** does the same for an image in that message.
help-gif-examples = `/gif image:<photo>` · `/gif image:<photo> caption:me when it's friday`
help-gif-opt-image = The image to turn into a GIF, at most 8 MiB and 4096 × 4096 pixels.
help-gif-opt-caption = Optional text (up to 200 characters) shown in a white bar above the image.

## /help
help-help-summary = List the commands you can use, or explain a command or topic.
help-help-example = /help command:scanner
help-help-details = Without options, lists the commands your permission level allows in this server (in a DM: the commands that work in DMs), each with a short description and an example. With `command`, explains one command: what it does, the level it needs, every subcommand and option, and examples. With `topic`, explains how the scanner works, the permission levels or privacy. Only you see the answer.
help-help-opt-command = The command to explain. Start typing and pick it from the list.
help-help-opt-topic = A topic: how the scanner works, permission levels or privacy. Ignored when you also give a command.
help-help-examples = `/help`
    `/help command:timeout`
    `/help topic:Permission levels`

## /setup
help-setup-summary = First step: choose the log channel for moderation and the scanner.
help-setup-example = /setup log_channel:#mod-log
help-setup-details = Sets the log channel: PolarBot posts moderation actions, scanner cards and, depending on the log level, other server events there. PolarBot checks that it can view the channel, send messages and embed links in it and refuses the channel otherwise. Change it later with `/config log-channel`.
    Next steps: give your staff roles a level with `/perms set`, run `/perms authorize` once, and check the scanner with `/scanner status`.
help-setup-opt-log_channel = A text or announcement channel in this server where PolarBot can view, send messages and embed links.
help-setup-examples = `/setup log_channel:#mod-log`

## /config
help-config-summary = Show or change the log channel, the log level (0 to 10), where update notices go, the weekly report and log everything.
help-config-example = /config log-level level:4
help-config-details = Shows and changes the settings from `/setup`. The log level decides how much PolarBot posts in the log channel, from 0 (nothing) to 10 (every event); each level adds to the ones below it. New servers start at level 2.
help-config-sub-log-channel = Changes the log channel, or turns logging off when you leave `channel` empty. PolarBot checks its permissions in the channel like `/setup` does.
help-config-sub-log-channel-opt-channel = The new log channel. Leave it empty to turn logging off.
help-config-sub-log-level = Sets how much is posted. 0: nothing. 1: scanner punishments. 2 (default): + moderation through PolarBot. 3: + every flagged message. 4: + Discord's own bans, kicks, timeouts and AutoMod. 5: + joins, leaves and invites. 6: + deleted and edited messages. 7: + role, channel, server, emoji, sticker and webhook changes. 8: + nickname, avatar, username, member role and voice changes. 9: + reactions, threads, pins and every scan score. 10: + every message, presence, typing and other event.
help-config-sub-log-level-opt-level = A number from 0 to 10; each level includes everything below it.
help-config-sub-announcements-channel = Sets the staff channel where PolarBot posts its "updated to vX.Y.Z" notices. Leave `channel` empty to clear it: PolarBot then uses a channel named like "staff-announcements", "staff-news", "mod-announcements", "staff-updates" or "bot-updates" (emoji and separators don't matter) where it can post, otherwise the log channel.
help-config-sub-announcements-channel-opt-channel = The staff announcements channel. Leave it empty to let PolarBot find one by name.
help-config-sub-weekly-report = Turns the weekly report on or off (default on). On Mondays at 09:00 UTC PolarBot posts one embed in the log channel about the week before (Monday to Sunday, UTC): flagged and acted-on scanner messages, moderation actions by kind and by moderator, notes added and raids detected, each compared with the week before. It contains counts only, never message text. A quiet week gets a short "quiet week" post. It needs a log channel and a log level of 1 or higher; a server that was missed at 09:00 gets it later that week, never twice.
help-config-sub-weekly-report-opt-enabled = True to post the report, False to stop.
help-config-sub-log-everything = Turns log everything on or off (default off). On: PolarBot logs at level 10 whatever the log level is, and adds the full text of every message and edit (split over several embeds, at most four per message), attachment names, sizes and links, embeds, stickers and polls, PolarBot's own messages and actions, and the name, channel and ids of every other Discord event (never the contents). Nothing in the log channel itself is logged. This is a lot of data and copies members' messages into the log channel, so tell your members in your privacy notice and keep the channel staff-only. Mentions never ping anyone.
help-config-sub-log-everything-opt-enabled = True to log everything, False to go back to the log level.
help-config-sub-view = Shows the log channel, the log level, where update notices go, the weekly report and which roles have which level.
help-config-examples = `/config view`
    `/config log-channel channel:#bot-log`
    `/config log-channel` turns logging off
    `/config log-level level:6`
    `/config weekly-report enabled:False`
    `/config log-everything enabled:True`

## /perms
help-perms-summary = Give roles a permission level and control who sees which command.
help-perms-example = /perms set role:@Moderators level:Moderator
help-perms-details = PolarBot has its own permission levels: User, Moderator, Admin and Owner. A member gets the highest level of their roles; members with the Administrator permission and the server owner are always Owner; everyone else is User. See `/help topic:` Permission levels for what each level can do.
help-perms-sub-set = Gives a role a level, replacing the one it had. @everyone can't get a level.
help-perms-sub-set-opt-role = The role.
help-perms-sub-set-opt-level = User, Moderator, Admin or Owner.
help-perms-sub-remove = Removes a role's level; its members keep the levels of their other roles.
help-perms-sub-remove-opt-role = The role.
help-perms-sub-list = Lists the roles that have a level.
help-perms-sub-authorize = Gives you a private link, valid for 10 minutes, to let PolarBot manage command permissions. After you approve it, each role sees only the commands its level allows, and PolarBot keeps that up to date when levels change. Until then the staff commands are hidden from everyone but administrators.
help-perms-examples = `/perms set role:@Moderators level:Moderator`
    `/perms set role:@Admins level:Admin`
    `/perms remove role:@Trial Mods`
    `/perms list`
    `/perms authorize`

## /ban
help-ban-summary = Ban a user, optionally deleting their recent messages.
help-ban-example = /ban user:@Spammer reason:Phishing links delete_messages:Previous 24 hours
help-ban-details = Bans the user from the server. Works for users who are not members too (paste their user ID). You can't ban yourself, the server owner, PolarBot, or a member whose highest role or PolarBot level is equal to or above yours, and PolarBot's role must be above theirs. The ban is posted in the log channel and kept in the punishment history for 180 days.
help-ban-opt-user = The user: pick a member or paste a user ID.
help-ban-opt-reason = Why, at most 500 characters. Shown in the audit log and the log channel.
help-ban-opt-delete_messages = How much of their message history to delete: none (the default), the previous hour, 24 hours or 7 days.
help-ban-examples = `/ban user:@Spammer reason:Phishing links delete_messages:Previous 24 hours`
    `/ban user:123456789012345678 reason:Known raider`

## /unban
help-unban-summary = Lift a user's ban.
help-unban-example = /unban user:123456789012345678 reason:Appeal accepted
help-unban-details = Lifts a ban. Banned users aren't in the server, so paste their user ID (from the server's ban list or the log channel). Tells you when the user isn't banned.
help-unban-opt-user = The banned user's ID.
help-unban-opt-reason = Why, at most 500 characters. Shown in the audit log and the log channel.
help-unban-examples = `/unban user:123456789012345678 reason:Appeal accepted`

## /kick
help-kick-summary = Kick a member; they can rejoin with an invite.
help-kick-example = /kick user:@Troll reason:Ignored two warnings
help-kick-details = Removes the member from the server; they can come back with a new invite. The same rank rules as `/ban` apply. The kick is posted in the log channel and kept in the punishment history for 180 days.
help-kick-opt-user = The member to kick.
help-kick-opt-reason = Why, at most 500 characters. Shown in the audit log and the log channel.
help-kick-examples = `/kick user:@Troll reason:Ignored two warnings`

## /timeout
help-timeout-summary = Time out a member so they can't chat, react or talk for a while.
help-timeout-example = /timeout user:@Spammer duration:1h reason:Spam
help-timeout-details = Puts the member in a Discord timeout: they can still read, but can't send messages, react or speak until it ends. The same rank rules as `/ban` apply. End it early with `/untimeout`.
help-timeout-opt-user = The member to time out.
help-timeout-opt-duration = How long, e.g. `10m`, `1h30m` or `7d` (units s, m, h, d, w), at most 28 days.
help-timeout-opt-reason = Why, at most 500 characters. Shown in the audit log and the log channel.
help-timeout-examples = `/timeout user:@Spammer duration:1h reason:Spam`
    `/timeout user:@Member duration:1d12h`

## /untimeout
help-untimeout-summary = Remove a member's timeout early.
help-untimeout-example = /untimeout user:@Member reason:Calmed down
help-untimeout-details = Ends the member's timeout now. The same rank rules as `/ban` apply.
help-untimeout-opt-user = The member whose timeout to remove.
help-untimeout-opt-reason = Why, at most 500 characters. Shown in the audit log and the log channel.
help-untimeout-examples = `/untimeout user:@Member reason:Calmed down`

## /warn
help-warn-summary = Warn a member; the warning is stored and logged.
help-warn-example = /warn user:@Member reason:No advertising in #general
help-warn-details = Records a warning with a reason and posts it in the log channel. PolarBot doesn't message the member, so tell them yourself if they should know. The same rank rules as `/ban` apply. Warnings are deleted after 180 days; list them with `/warnings`.
help-warn-opt-user = The member to warn.
help-warn-opt-reason = Why, required, at most 500 characters.
help-warn-examples = `/warn user:@Member reason:No advertising in #general`

## /warnings
help-warnings-summary = List a user's warnings.
help-warnings-example = /warnings user:@Member
help-warnings-details = Shows how many warnings the user has in this server and the latest 10, with reason, moderator and date.
help-warnings-opt-user = The user whose warnings to show.
help-warnings-examples = `/warnings user:@Member`

## /modlog
help-modlog-summary = Show the latest moderation actions, for everyone or one user.
help-modlog-example = /modlog user:@Member
help-modlog-details = Shows the 10 latest bans, unbans, kicks, timeouts and warnings in this server, made with PolarBot's commands or by the scanner, with moderator, reason and duration. Entries are deleted after 180 days.
help-modlog-opt-user = Only show actions against this user.
help-modlog-examples = `/modlog`
    `/modlog user:@Member`

## /scanner
help-scanner-summary = Configure the scam and spam scanner: thresholds, actions, channels, roles, domains and your own phrases.
help-scanner-example = /scanner status
help-scanner-details = The scanner scores every message from 0 to 100 and logs, deletes or punishes from the thresholds you set. Changes apply at once. See `/help topic:` How the scanner works for what it looks at.
help-scanner-sub-status = Shows every scanner setting: on or off, actions or log-only mode, thresholds, punishment, channels, exempt roles, domain lists and the size of the threat lists.
help-scanner-sub-enable = Turns the scanner on (the default).
help-scanner-sub-disable = Turns the scanner off; no message is scanned.
help-scanner-sub-actions = Switches between acting (deleting and punishing at the thresholds) and log-only mode, which only posts cards.
help-scanner-sub-actions-opt-enabled = True to delete and punish, False for log-only mode.
help-scanner-sub-thresholds = Sets the scores (1 to 100) where the scanner logs, deletes and punishes. Give one or more; they must stay in order log ≤ delete ≤ punish. Defaults: 60, 90 and 97.
help-scanner-sub-thresholds-opt-log = Post a card for messages at or above this score.
help-scanner-sub-thresholds-opt-delete = Also delete messages at or above this score.
help-scanner-sub-thresholds-opt-punish = Also punish the author at or above this score.
help-scanner-sub-punishment = Chooses what happens to the author at the punish threshold: nothing, a timeout (default 1 hour), a kick or a ban.
help-scanner-sub-punishment-opt-action = No punishment, Timeout, Kick or Ban.
help-scanner-sub-punishment-opt-duration = Timeout length, e.g. `1h` or `2d`, from 1 minute to 28 days. Only for Timeout.
help-scanner-sub-hacked = Chooses what happens when an account posts the same link in 3 or more channels within 2 minutes: nothing, delete those messages, or delete them and time out the author (the default).
help-scanner-sub-hacked-opt-action = Do nothing, Delete the messages, or Delete the messages and time out.
help-scanner-sub-mod-role = Sets the role pinged on punishments, raids and tickets (default: /perms Mod/Admin roles).
help-scanner-sub-mod-role-opt-role = The role to ping. Leave it empty to stop pinging.
help-scanner-sub-invites = Chooses whether Discord invite links are allowed or count towards the score (flagged is the default).
help-scanner-sub-invites-opt-allow = True to allow invites, False to flag them.
help-scanner-sub-channel = Gives a channel a rule: Monitor (scanned in "only monitored channels" mode), Exempt (never scanned) or Clear the rule. Threads follow their parent channel.
help-scanner-sub-channel-opt-channel = The channel.
help-scanner-sub-channel-opt-rule = Monitor, Exempt or Clear the rule.
help-scanner-sub-channel-mode = Chooses which channels are scanned: all except exempt ones (the default), or only monitored ones.
help-scanner-sub-channel-mode-opt-mode = All channels except exempt ones, or Only monitored channels.
help-scanner-sub-exempt-role = Stops scanning members with a role, or starts again. Members with the Moderator level or higher are never scanned anyway.
help-scanner-sub-exempt-role-opt-role = The role.
help-scanner-sub-exempt-role-opt-exempt = True to exempt the role, False to scan it again.
help-scanner-sub-allow = Puts a domain on the allow list: links to it and its subdomains skip the link checks. A domain on a threat list or the block list is still flagged.
help-scanner-sub-allow-opt-domain = The domain, e.g. `example.com`.
help-scanner-sub-block = Puts a domain on the block list: links to it and its subdomains score at least 90. Official domains such as discord.com can't be blocked.
help-scanner-sub-block-opt-domain = The domain, e.g. `example.com`.
help-scanner-sub-unlist = Removes a domain from the allow or block list.
help-scanner-sub-unlist-opt-domain = The domain, e.g. `example.com`.
help-scanner-sub-nsfw-links = Chooses what happens to links to adult sites (from public adult-domain lists): Ignore, Log (a card), Delete, or Delete and time out. This is separate from the scam score and never applies in channels Discord marks age-restricted (threads follow their parent). New servers: Delete; servers that had PolarBot before 0.3.1: Log. In log-only mode they are only logged.
help-scanner-sub-nsfw-links-opt-action = Ignore, Log, Delete, or Delete and time out (the timeout length of `/scanner punishment`).
help-scanner-sub-analyze = A dry run: shows the score 0 to 100, what the scanner would do under the current settings, every reason with its weight, a plain-English "Why" for the strongest reasons, what to do when the rating is Elevated or higher, the domains and a line per attachment. Nothing is stored, deleted or posted. Also available by right-clicking a message → Apps → Analyze with PolarBot (Moderator).
help-scanner-sub-analyze-opt-text = Text to analyze, e.g. a message you were sent elsewhere.
help-scanner-sub-analyze-opt-message = A link to a message in this server (right-click → Copy Message Link). Only channels you can read.
help-scanner-sub-analyze-opt-attachment = A file to check by name and type; an image is read for text too.
help-scanner-sub-analyze-opt-attachment2 = A second file to check.
help-scanner-sub-analyze-opt-attachment3 = A third file to check.
help-scanner-sub-phrase-add = Adds one of your server's own scam phrases (up to 50). Messages containing it score higher: weight 1 adds a little, 5 about as much as the strongest built-in phrase. It only ever adds to a score. Matching ignores case, punctuation and look-alike letters and needs whole words.
help-scanner-sub-phrase-add-opt-text = The phrase, 3 to 100 characters, e.g. `free coins`.
help-scanner-sub-phrase-add-opt-weight = 1 (a little) to 5 (a lot).
help-scanner-sub-phrase-remove = Removes a custom phrase, by its number from the list or by the phrase itself.
help-scanner-sub-phrase-remove-opt-id = The number shown by `/scanner phrase list`.
help-scanner-sub-phrase-remove-opt-text = Or the phrase itself.
help-scanner-sub-phrase-list = Lists the server's custom phrases with their numbers and weights.
help-scanner-examples = `/scanner status`
    `/scanner analyze text:free nitro here https://example.gift`
    `/scanner actions enabled:True`
    `/scanner thresholds log:50 delete:85`
    `/scanner punishment action:Timeout duration:6h`
    `/scanner channel channel:#memes rule:Exempt`
    `/scanner block domain:free-nitro.example`
    `/scanner phrase add text:free coins weight:3`

## /privacy
help-privacy-summary = See what PolarBot stores about you.
help-privacy-example = /privacy my-data
help-privacy-details = Explains what PolarBot processes and stores, and shows the punishment history, the moderator notes and the tickets it has about you in every server. Anyone can use it, also in a DM with PolarBot. See also `/help topic:` Privacy.
help-privacy-sub-info = Shows what PolarBot processes and stores, how long it keeps it, the privacy policy and the source code.
help-privacy-sub-my-data = Shows the punishment history (bans, kicks, timeouts and warnings), the moderator notes and the tickets stored about you, with the server, only to you.
help-privacy-examples = `/privacy info`
    `/privacy my-data`

## /lookup
help-lookup-summary = See a member's punishment history, account age and a risk band.
help-lookup-example = /lookup user:@Member
help-lookup-details = Shows the member's bans, kicks, timeouts and warnings in this server from the last 180 days (counts and the 5 latest), the moderator notes about them (count and the 3 latest), account age, join date, roles, the scanner's live view of their recent activity, and a risk band (Low, Elevated or High) with the reasons behind it. It is computed on the spot from data PolarBot already keeps; nothing new is stored. Only you see the answer.
help-lookup-opt-user = The member (or a user who left; then only the history is shown).
help-lookup-examples = `/lookup user:@Member`

## /check
help-check-summary = Is it a scam? Check text or image.
help-check-example = /check text:free nitro
help-check-details = Rates a text or a screenshot with PolarBot's scam scanner and tells you, only you, how likely it is a scam, why, and what to do. For a screenshot PolarBot reads the text in the picture (when image reading is available) and checks that text too. It uses no server's settings or lists. Nothing you send is stored, and you can use it five times a minute. Anyone can use it: in a server, in a DM with PolarBot, and, after adding PolarBot to your account, in any server or DM. Right-click a message → Apps → **Check with PolarBot** checks that message, and the images attached to it.
help-check-examples = `/check text:Your account is locked, verify at discord-support.example` · `/check image:<screenshot>`
help-check-opt-text = The text to check, up to 2000 characters.
help-check-opt-image = A screenshot or image (PNG, JPEG, WebP or GIF, at most 8 MiB and 3000 × 3000 pixels); PolarBot reads the text in it.

## /note
help-note-summary = Keep moderator notes about a member.
help-note-example = /note add user:@Member text:Asked about the rules twice
help-note-details = Notes are written by moderators about a user and stay in this server: only moderators see them (`/note list` and `/lookup`). Each note has an id, its author and a date. Notes are deleted automatically after 180 days; the user can see the notes about them with `/privacy my-data`, and they are not deleted on request before then, because they are moderator records like warnings. Any moderator of this server can remove any note of this server, and every add and remove is logged in the log channel (log level 2 or higher) with the note's id but not its text.
help-note-sub-add = Adds a note (1 to 1000 characters) about a user.
help-note-sub-add-opt-user = The user the note is about (also a user who left).
help-note-sub-add-opt-text = The note.
help-note-sub-list = Shows the newest notes about a user (up to 25, long notes shortened), only to you.
help-note-sub-list-opt-user = The user whose notes to show.
help-note-sub-remove = Removes a note of this server by its id.
help-note-sub-remove-opt-id = The note's id, shown by `/note list`.
help-note-examples = `/note add user:@Member text:Warned in voice, second time`
    `/note list user:@Member`
    `/note remove id:12`

## /welcome
help-welcome-summary = Welcome new members and give them a role.
help-welcome-example = /welcome set channel:#welcome message:Welcome to the server!
help-welcome-details = When a member joins, PolarBot posts your welcome message in the channel you chose. The text can use { "{user}" } (mentions the new member, the only mention that ever pings), { "{server}" } (the server's name) and { "{count}" } (the member count). Optionally new members also get a role (`/welcome autorole`): PolarBot must have Manage Roles, the role must be below PolarBot's own highest role, and a role with a powerful permission (Administrator, Manage Server, Manage Roles, Manage Channels, Ban, Kick, Timeout, Manage Messages or Mention Everyone) is refused. Bots are never welcomed, and nothing is posted or given while raid mode is on. If posting or the role fails, PolarBot logs it (at most once an hour per server) and does not retry. Settings are server settings; nothing about members is stored. Admin only.
help-welcome-sub-set = Turns the welcome message on with this text and channel.
help-welcome-sub-set-opt-channel = The channel PolarBot posts the welcome message in.
help-welcome-sub-set-opt-message = Up to 1000 characters, with { "{user}" }, { "{server}" } and { "{count}" } if you like.
help-welcome-sub-off = Stops posting the welcome message (the text is kept). The auto-role is separate.
help-welcome-sub-test = Shows how the message looks for you and what is set up. Nothing is posted and nobody is mentioned.
help-welcome-sub-autorole = Gives every new member this role when they join.
help-welcome-sub-autorole-opt-role = The role to give. It must be below PolarBot's highest role and have no powerful permission.
help-welcome-sub-autorole-off = Stops giving a role to new members.
help-welcome-examples = `/welcome set channel:#welcome message:Welcome { "{user}" } to { "{server}" }, you are member { "{count}" }!`
    `/welcome test`
    `/welcome autorole role:@Member`
    `/welcome off`

## /rolemenu
help-rolemenu-summary = Let members pick their own roles.
help-rolemenu-example = /rolemenu create channel:#roles title:Pick your roles
help-rolemenu-details = Makes a message with one button per role, from which members pick roles for themselves. `create` posts the menu, `add` and `remove` change its roles (up to 25 buttons). A member presses a button to get that role and presses it again to give it up; only that role changes, and no other role is ever touched. Only the member sees the answer. PolarBot refuses roles that are at or above its own highest role, that belong to a bot or integration, or that have a powerful permission (Administrator, Manage Server, Manage Roles, Manage Channels, Ban, Kick, Timeout, Manage Messages or Mention Everyone), and checks again when a member chooses. Role changes carry an audit log reason. PolarBot needs Manage Roles. Admin only.
help-rolemenu-sub-create = Posts a new, empty menu in a channel. Its reply tells you the message id to use with `add`.
help-rolemenu-sub-create-opt-channel = The channel to post the menu in.
help-rolemenu-sub-create-opt-title = The title of the menu.
help-rolemenu-sub-create-opt-description = Optional text under the title.
help-rolemenu-sub-add = Adds a role button to a menu (or changes its label and emoji if it is already there).
help-rolemenu-sub-add-opt-message = The menu's message, by its id or its link.
help-rolemenu-sub-add-opt-role = The role members can pick.
help-rolemenu-sub-add-opt-label = What the button says. Default: the role's name.
help-rolemenu-sub-add-opt-emoji = An emoji shown on the button.
help-rolemenu-sub-remove = Takes a role out of a menu. Members keep the role they already have.
help-rolemenu-sub-remove-opt-message = The menu's message, by its id or its link.
help-rolemenu-sub-remove-opt-role = The role to take out.
help-rolemenu-examples = `/rolemenu create channel:#roles title:Pick your roles description:Choose what you want to be pinged for`
    `/rolemenu add message:123456789012345678 role:@Events emoji:🎉`
    `/rolemenu remove message:123456789012345678 role:@Events`

## /ticket
help-ticket-summary = Open a private ticket with the moderators.
help-ticket-example = /ticket close reason:solved
help-ticket-details = A panel with an "Open a ticket" button (`/ticket panel`, Admin) lets a member start a private thread with the moderators. PolarBot names it `ticket-` plus the member's name, adds the member and pings the moderator role once (the role set with `/scanner mod-role`, else the roles given Mod or Admin with `/perms`; Discord adds the role's members to the private thread only if the role is mentionable or has Manage Threads). Each member can have one open ticket per server. The member who opened a ticket or any Moderator closes it with `/ticket close` inside the thread: the thread is archived and locked. Moderators add people with `/ticket add`. Opening and closing are posted in the log channel without any message content. A ticket stores only the member's ID, the thread and the times, and is deleted 180 days after it was closed. PolarBot needs Create Private Threads, Manage Threads and Send Messages in Threads in the panel's channel.
help-ticket-sub-panel = Posts the panel with the "Open a ticket" button. Admin only.
help-ticket-sub-panel-opt-channel = The text channel for the panel; tickets are private threads in it.
help-ticket-sub-close = Closes the ticket you run it in (archives and locks the thread). The member who opened it or a Moderator.
help-ticket-sub-close-opt-reason = Optional, up to 200 characters; it is kept with the ticket and shown in the log.
help-ticket-sub-add = Adds a member to the ticket you run it in. Moderator only.
help-ticket-sub-add-opt-user = The member to add.
help-ticket-examples = `/ticket panel channel:#support`
    `/ticket add user:@helper`
    `/ticket close reason:solved`

## Fun commands (and /steal)
help-steal-summary = Make a GIF of the newest image someone else posted here.
help-steal-example = /steal from: @someone
help-steal-details = Looks through the last 50 messages in this channel for the newest image posted by someone other than you (and not PolarBot), and posts it as a GIF, like `/gif`. With `from:` it only takes that person's images; with `caption:` it adds a caption. It works in servers PolarBot is in, because PolarBot has to read the channel.
help-steal-examples = `/steal` · `/steal from:@friend caption:mine now`
help-steal-opt-from = Only take an image this person posted.
help-steal-opt-caption = Optional text (up to 200 characters) shown in a white bar above the image.
help-ping-summary = Pong. Don't overdo it.
help-ping-example = /ping
help-ping-details = Answers "Pong!". PolarBot keeps count of your pings over the last 10 minutes and its mood gets worse the more you ping: annoyed, angry, sad, and finally it gives up. Some say something happens if you keep going.
help-ping-examples = `/ping`
help-8ball-summary = Ask the magic 8-ball a yes/no question.
help-8ball-example = /8ball question: will it rain tomorrow
help-8ball-details = Shakes the magic 8-ball and gives one of its very reliable answers.
help-8ball-examples = `/8ball question:should I go to bed`
help-8ball-opt-question = Your yes/no question.
help-coinflip-summary = Flip a coin.
help-coinflip-example = /coinflip
help-coinflip-details = Heads or tails. Very rarely, neither.
help-coinflip-examples = `/coinflip`
help-roll-summary = Roll dice.
help-roll-example = /roll dice: 2d20
help-roll-details = Rolls dice written like `2d20` (two 20-sided dice), `d6` or `100`: 1 to 100 dice with 2 to 1000 sides. Without `dice:` it rolls one six-sided die.
help-roll-examples = `/roll` · `/roll dice:3d6`
help-roll-opt-dice = The dice, like `2d20`, `d6` or `100` (default 1d6).
help-choose-summary = Let PolarBot decide for you.
help-choose-example = /choose options: pizza, tacos, sushi
help-choose-details = Picks one of the options you give, separated by commas (or `|`).
help-choose-examples = `/choose options:sleep, one more episode`
help-choose-opt-options = The options, separated by commas.
help-rate-summary = Rate anything out of 10.
help-rate-example = /rate thing: pineapple on pizza
help-rate-details = Gives a score out of 10, scientifically. The same thing always gets the same score.
help-rate-examples = `/rate thing:my code`
help-rate-opt-thing = What to rate.
help-ship-summary = How compatible are two people?
help-ship-example = /ship first: @someone second: @someone
help-ship-details = Calculates the love percentage of two people (you and someone, if you give one). The same pair always gets the same result. Nobody is pinged.
help-ship-examples = `/ship first:@friend` · `/ship first:@a second:@b`
help-ship-opt-first = The first person.
help-ship-opt-second = The second person; you if left out.
help-mock-summary = mAkE tExT lOoK lIkE tHiS.
help-mock-example = /mock text: I know what I'm doing
help-mock-details = Repeats the text in alternating case.
help-mock-examples = `/mock text:this bot is great`
help-mock-opt-text = The text.
help-clap-summary = Add 👏 claps 👏 between 👏 words.
help-clap-example = /clap text: read the rules
help-clap-details = Puts a clap emoji between every word.
help-clap-examples = `/clap text:this is important`
help-clap-opt-text = The text.
help-uwu-summary = Uwuify text.
help-uwu-example = /uwu text: hello there
help-uwu-details = Turns r and l into w, adds a y after n before a vowel, and ends with a face. You were warned.
help-uwu-examples = `/uwu text:good morning`
help-uwu-opt-text = The text.
help-yell-summary = SAY IT LOUDER.
help-yell-example = /yell text: it's friday
help-yell-details = Repeats the text in capitals with plenty of exclamation marks.
help-yell-examples = `/yell text:I love this server`
help-yell-opt-text = The text.
help-reverse-summary = Write text backwards.
help-reverse-example = /reverse text: hello world
help-reverse-details = Repeats the text backwards.
help-reverse-examples = `/reverse text:racecar`
help-reverse-opt-text = The text.
help-sus-summary = How sus is someone?
help-sus-example = /sus user: @someone
help-sus-details = Measures how sus someone (or you) is. The same person always gets the same result.
help-sus-examples = `/sus` · `/sus user:@friend`
help-sus-opt-user = Who to check; you if left out.
help-iq-summary = Measure someone's IQ.
help-iq-example = /iq user: @someone
help-iq-details = A very accurate IQ test that takes no time at all. The same person always gets the same result.
help-iq-examples = `/iq` · `/iq user:@friend`
help-iq-opt-user = Whose IQ; yours if left out.
help-slap-summary = Slap someone.
help-slap-example = /slap user: @someone
help-slap-details = Slaps someone, with whatever is at hand. Nobody is pinged.
help-slap-examples = `/slap user:@friend`
help-slap-opt-user = Who to slap.
help-bonk-summary = Bonk someone.
help-bonk-example = /bonk user: @someone
help-bonk-details = Bonks someone. Go to horny jail. Nobody is pinged.
help-bonk-examples = `/bonk user:@friend`
help-bonk-opt-user = Who to bonk.
help-hug-summary = Hug someone.
help-hug-example = /hug user: @someone
help-hug-details = Gives someone a hug. Nobody is pinged.
help-hug-examples = `/hug user:@friend`
help-hug-opt-user = Who to hug.
help-fight-summary = Challenge someone to a fight.
help-fight-example = /fight user: @someone
help-fight-details = Three rounds of completely fair combat between you and someone else, with a random winner. Nobody is pinged.
help-fight-examples = `/fight user:@friend`
help-fight-opt-user = Who to fight.
help-advice-summary = Get terrible life advice.
help-advice-example = /advice
help-advice-details = Gives one piece of life advice. Do not follow it.
help-advice-examples = `/advice`
help-nothing-summary = Does nothing.
help-nothing-example = /nothing
help-nothing-details = Does absolutely nothing, very reliably.
help-nothing-examples = `/nothing`
help-explode-summary = Do not press this.
help-explode-example = /explode
help-explode-details = You were told not to.
help-explode-examples = `/explode`

## /purge
help-purge-summary = Delete recent messages in this channel, optionally only some.
help-purge-example = /purge amount:20 user:@Spammer
help-purge-details = Deletes up to the number of messages you ask for from the newest ones in this channel (it looks through the latest 500). With `user`, `contains` or `bots` only matching messages are deleted. Pinned messages are never deleted, and messages older than 14 days are skipped because Discord can't bulk delete them; you are told how many were skipped. PolarBot needs the Manage Messages and Read Message History permissions in the channel. The deletion shows in the audit log and is posted in the log channel (log level 2 or higher) without the deleted text. Nothing is stored.
help-purge-opt-amount = How many messages to delete, 1 to 100.
help-purge-opt-user = Only delete messages from this user.
help-purge-opt-contains = Only delete messages that contain this text (case doesn't matter).
help-purge-opt-bots = Only delete messages sent by bots.
help-purge-examples = `/purge amount:50`
    `/purge amount:20 user:@Spammer`
    `/purge amount:100 contains:discord.gift`
    `/purge amount:30 bots:True`

## /slowmode
help-slowmode-summary = Set how often members can send messages in a channel.
help-slowmode-example = /slowmode seconds:10
help-slowmode-details = Sets the channel's slowmode: each member must wait this many seconds between messages. 0 turns it off; the most Discord allows is 21600 (6 hours). Without `channel` it changes the channel you are in. PolarBot needs the Manage Channel permission there (Manage Threads in a thread). The change shows in the audit log and is posted in the log channel (log level 2 or higher).
help-slowmode-opt-seconds = Seconds between messages, 0 to 21600. 0 turns slowmode off.
help-slowmode-opt-channel = The channel. Default: the one you are in.
help-slowmode-examples = `/slowmode seconds:10`
    `/slowmode seconds:0 channel:#general`

## /lock
help-lock-summary = Stop members from sending messages in a channel, or in the whole server.
help-lock-example = /lock reason:Raid
help-lock-details = Denies Send Messages, Send Messages in Threads, Create Public Threads and Add Reactions for @everyone in the channel. Roles you gave the Moderator level or higher and PolarBot itself get an explicit allow, so the team can keep talking. What the channel's permissions were is stored, and `/unlock` puts exactly that back (an overwrite that didn't exist is removed again), even after a restart. Locking an already locked channel changes nothing. With `server:True` every text, announcement, forum and media channel PolarBot can manage is locked; channels it can't manage are skipped and counted. If Discord refuses the exception for a moderator role (usually because it is above PolarBot's highest role), you are told which. PolarBot needs View Channel, Manage Channels and Manage Roles in the channel. The change shows in the audit log and is posted in the log channel (log level 2 or higher).
help-lock-opt-channel = The channel to lock. Default: the one you are in.
help-lock-opt-reason = Why. Shown in the audit log and the log channel.
help-lock-opt-server = Lock every text channel PolarBot can manage instead of one channel.
help-lock-examples = `/lock`
    `/lock channel:#general reason:Spam wave`
    `/lock server:True reason:Raid`

## /unlock
help-unlock-summary = Let members send messages again in a channel PolarBot locked.
help-unlock-example = /unlock
help-unlock-details = Puts back the permissions the channel had before `/lock`. With `server:True` only the channels a server lock locked (`/lock server:True`, or raid mode) are restored; channels you locked one by one with `/lock channel:` stay locked until you unlock them with `/unlock channel:`. Channels that were deleted in the meantime are dropped from the list. If some permissions can't be restored, you are told, and running the command again retries only those. PolarBot needs View Channel, Manage Channels and Manage Roles in the channel.
help-unlock-opt-channel = The channel to unlock. Default: the one you are in.
help-unlock-opt-server = Unlock only the channels a server lock locked. Channels locked one by one stay locked.
help-unlock-examples = `/unlock`
    `/unlock channel:#general`
    `/unlock server:True`

## /raid
help-raid-summary = Lock the server when a wave of new members joins, and unlock it again.
help-raid-example = /raid status
help-raid-details = PolarBot watches member joins. When at least the configured number of members join within the configured time (default 10 within 60 seconds; accounts younger than 7 days count double), it posts an alert in the log channel (even at log level 0) that pings your moderator role (`/scanner mod-role`, else the roles given Mod or Admin with `/perms`). The alert has an End raid mode button, or, if the server was not locked, Lock server and Dismiss buttons. It alerts once per wave, not once per join. Without auto-lock the alert only offers Lock server (which starts raid mode and locks) and Dismiss (which closes the alert; a later wave alerts again, at most once every 10 minutes). Automatic locking is off by default (`/raid settings auto-lock:True` turns it on). On a large or busy server raise `joins` (and think about the window) so normal busy hours do not alert. Raid mode stays on until you end it with `/raid off` or the button; ending it posts a moderation log entry and restores every channel a server lock changed (channels you locked one by one stay locked) and survives a restart. `/raid on` turns raid mode on by hand and always locks the server. Without a log channel there is no alert, but the wave is still counted and the server locked as configured.
help-raid-sub-on = Turns raid mode on and locks every channel PolarBot can manage (like `/lock server:True`).
help-raid-sub-off = Turns raid mode off and unlocks the channels the server lock changed.
help-raid-sub-status = Shows whether raid mode is on, whether the server is locked, the alert settings and how many raids were detected recently.
help-raid-sub-settings = Changes when PolarBot raises a raid alert. Run without options to see the current values.
help-raid-sub-settings-opt-joins = Members joining within the window that raise an alert, 3 to 100. Default 10.
help-raid-sub-settings-opt-window = The window in seconds, 10 to 600. Default 60.
help-raid-sub-settings-opt-auto-lock = Lock the server automatically when a raid is detected. Default off.
help-raid-examples = `/raid status`
    `/raid on`
    `/raid off`
    `/raid settings joins:15 window:30 auto-lock:True`

## /server
help-server-summary = Control the game servers and set up their Discord channels.
help-server-example = /server status game:mc1
help-server-details = Shows and controls the game servers PolarManager knows (`status` Moderator, the rest Admin). `/server setup` creates one category per kind of game (Minecraft, Stormworks) with one shared `#status` (an embed per server, edited in place: players, TPS, uptime, version and a chart of the last hour) and, for each server, `#console-<id>` (Admins only: every message you write there is run as a console command and the output comes back), `#logs-<id>` (embeds for joins and leaves with the player's head, server start/stop/crash with uptime, moderation and chat-filter hits; `/server logs` picks the event types), `#chat-<id>` (live chat both ways, plus joins and leaves). Run it again to repair missing channels or to move channels of the old layout; it never creates duplicates or deletes anything. Roles come from `/perms`; run it again after changing them. Game chat is posted with the player's name and head through a webhook PolarBot makes in `#chat`. PolarBot needs Manage Channels, Manage Roles and Manage Webhooks. Needs a linked PolarManager (`/link polarmanager`) or `[manager]` in the bot's config.
help-server-sub-status = Shows the state of one game server, or of all of them. Moderator.
help-server-sub-status-opt-game = The game server's id; leave empty for all.
help-server-sub-start = Starts a game server. Admin only.
help-server-sub-start-opt-game = The game server's id.
help-server-sub-stop = Stops a game server. Admin only.
help-server-sub-stop-opt-game = The game server's id.
help-server-sub-restart = Restarts a game server. Admin only.
help-server-sub-restart-opt-game = The game server's id.
help-server-sub-setup = Creates the category and channels of the game servers (or of one) and posts the status message. Admin only.
help-server-sub-setup-opt-game = One game server's id; leave empty for all.
help-server-sub-setup-opt-public = True (default): chat and status are visible to everyone. False: Moderators and above only.
help-server-sub-logs = Shows which events the game `#logs` channels show, or switches one on or off (join, leave, state, moderation, scan, chat-joins: joins and leaves shown in the chat channels). Admin only.
help-server-sub-logs-opt-event = The event type to switch; leave empty to see the settings.
help-server-sub-logs-opt-enabled = True or false for that event type.
help-server-sub-unlink = Ends the pairing with the PolarManager of this server. The channels stay. Admin only.
help-server-sub-remove = Unlinks the game servers from their channels. The channels stay unless you ask. Admin only.
help-server-sub-remove-opt-game = One game server's id; leave empty for all.
help-server-sub-remove-opt-delete-channels = True: also delete the channels PolarBot made for it. Default: keep them.
help-server-sub-create = Creates and starts a new Paper Minecraft server on the PolarManager machine, after you confirm with a button that accepts the Minecraft EULA. Admin only; the machine's owner must allow it.
help-server-sub-create-opt-name = The new server's id: a-z, 0-9 and -.
help-server-sub-create-opt-type = The kind of server (Paper Minecraft for now).
help-server-sub-create-opt-version = latest (default) or a version like 1.21.4.
help-server-sub-create-opt-memory = Java memory in GB (default 4).
help-server-sub-create-opt-channel = The release channel of the server software: stable, staging, nightly or rawhide.
help-server-sub-create-opt-image = An icon (PNG or JPEG, at most 2 MB); it is cropped square and scaled to 64x64.
help-server-sub-version = Changes a game server's version (latest or like 1.21.4) after you confirm with a button. Admin only.
help-server-sub-version-opt-game = The game server's id.
help-server-sub-version-opt-version = latest or a version like 1.21.4.
help-server-sub-channel = Switches a game server to another release channel (stable, staging, nightly, rawhide) after you confirm with a button. Admin only.
help-server-sub-channel-opt-game = The game server's id.
help-server-sub-channel-opt-channel = stable, staging, nightly or rawhide.
help-server-sub-address = Sets the address players join a game server on (`host[:port]`, or `none` to remove it); it shows on the `#status` card. Admin only; PolarManager needs the `server_create` grant.
help-server-sub-address-opt-game = The game server's id.
help-server-sub-address-opt-address = A hostname or IP address with an optional port, at most 64 characters, or `none`.
help-server-sub-icon = Sets a game server's icon from an image you upload. Admin only.
help-server-sub-icon-opt-game = The game server's id.
help-server-sub-icon-opt-image = PNG or JPEG, at most 2 MB; it is cropped square and scaled to 64x64.
help-server-examples = `/server status`
    `/server restart game:mc1`
    `/server setup public:False`
    `/server logs event:join enabled:False`
    `/server unlink`

## /verify
help-verify-summary = Link your Discord account to your game account.
help-verify-example = /verify code:0123456789
help-verify-details = Start the link inside the game with `/verify` (it shows a 10-digit code, valid for 5 minutes), then run `/verify` here with that code. Afterwards your game chat shows your Discord name and bans and mutes follow you between Discord and the game. `/unverify` removes the link again.
help-verify-opt-code = The 10-digit code the game showed you.
help-verify-examples = `/verify code:0123456789`

## /unverify
help-unverify-summary = Unlink your Discord account from your game account.
help-unverify-example = /unverify
help-unverify-details = Removes the link made with `/verify`: your game chat no longer shows your Discord name and your staff ranks disappear in the game. A game account with an active moderation action cannot be unlinked. Run `/verify` in the game and here to link again.
help-unverify-examples = `/unverify`

## /link
help-link-summary = Pair a PolarManager with this server.
help-link-example = /link polarmanager code:ABCD-EFGH-JKLM
help-link-details = `/link polarmanager` (Admin): on the machine that runs PolarManager run `polarmanager link bot`; it prints a one-time code (valid 10 minutes). Run `/link polarmanager` with it, then confirm this server's name on the manager's side. From then on that manager and this server talk directly (the manager dials out, no open port needed) and `/server setup` creates the channels. `/server unlink` ends it, and so does `polarmanager unlink`. The manager owner decides what the bot may do (the console only if they allow it).
help-link-sub-polarmanager = Pairs a PolarManager with this server. Admin only.
help-link-sub-polarmanager-opt-code = The code `polarmanager link bot` printed (dashes and case don't matter).
help-link-examples = `/link polarmanager code:ABCD-EFGH-JKLM`
