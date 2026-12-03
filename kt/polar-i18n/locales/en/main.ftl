# en/main.ftl
test-hello = Hello { $name }

err-guild-only = This command can only be used in a server.

# /about. Args: $version, $rev (git commit), $date (build date), $channel (release channel),
# $url (source code, AGPL §13), $contact (support e-mail).
about-body = **PolarBot** { $version } ({ $channel })
    Commit `{ $rev }`, built { $date }.
    Free software licensed under AGPL-3.0-or-later.
    Source code: { $url }
    Support: { $contact }

# Kotlin-only rich /about (the Rust bot keeps about-body). Taglines are picked at random: about-tagline-1 .. 12.
# Args: $version.
about-title = PolarBot { $version } 🐻‍❄️
about-tagline-1 = Keeps your server tidy, and also makes GIFs. Priorities are a mystery.
about-tagline-2 = A moderation bot with a side hustle in 8-ball prophecy.
about-tagline-3 = Quietly judging spam since forever. Loudly judging /ping.
about-tagline-4 = Please be nice to /ping. It has feelings now, and they are mostly anger.
about-tagline-5 = Cold on the outside, warm on the inside, mildly sarcastic throughout.
about-tagline-6 = I read the rules so you do not have to. I also read the memes.
about-tagline-7 = Banning bad links, one suspicious URL at a time.
about-tagline-8 = Powered by snacks, spite and a suspiciously large amount of fish.
about-tagline-9 = Always on duty, mostly on the ice.
about-tagline-10 = Moderation is serious business. The GIFs are for morale.
about-tagline-11 = Born to moderate, forced to flip coins.
about-tagline-12 = Small bear, big list of commands. Try one.
about-field-build = Build
about-field-status = Status
about-field-try = Try these
about-field-links = Links
# Args: $version, $channel, $commit (a link or the plain revision), $date.
about-build-body = Version **{ $version }** ({ $channel })
    Commit { $commit }
    Built { $date }
# Args: $uptime, $ping, $guilds, $used, $max, $runtime.
about-status-body = Uptime: **{ $uptime }**
    Ping: **{ $ping }**
    Servers: **{ $guilds }**
    Memory: **{ $used } / { $max } MB**
    Runtime: { $runtime }
# Args: $d (days), $h (hours), $m (minutes), $s (seconds).
about-uptime-days = { $d } d { $h } h
about-uptime-hours = { $h } h { $m } min
about-uptime-minutes = { $m } min
about-uptime-seconds = { $s } s
# Args: $ms.
about-ping = { $ms } ms
about-ping-unknown = not yet known
# Args: $java (Java version).
about-runtime = Java { $java } · Kotlin
# Args: $commands (slash commands, space separated).
about-try-commands = { $commands }
about-try-makegif = **Make GIF**: right-click a message, then Apps, then Make GIF
# Args: $docs, $privacy, $source, $contact.
about-links-body = Docs: { $docs }
    Privacy: { $privacy }
    Source: { $source }
    Support: { $contact }
about-footer = AGPL-3.0-or-later · free software
about-button-docs = Docs
about-button-source = Source
about-button-add = Add to my apps
about-button-invite = Invite to a server

# Update notice, posted once per version in each server's staff announcements channel
# (or the log channel).
# Args: $version.
update-notice-title = PolarBot updated to v{ $version }
# Used when CHANGELOG.md has no section for the running version.
update-notice-no-notes = No release notes for this version.
# Args: $url (full changelog).
update-notice-full = Full changelog: { $url }
# Args: $rev, $date.
update-notice-footer = Commit { $rev } · built { $date } · /help lists the commands

# Owner alerts from the local DNS resolver check ([dns_health]).
# Args: $problems (bulleted list), $checks (failed checks in a row), $resolver.
dns-alert-down = **DNS problem on the server**
    Resolver { $resolver } failed { $checks } checks in a row:
    { $problems }
    If systemd-resolved switched to the Quad9 fallback it stays there. Once unbound works again, restore with: `sudo systemctl restart systemd-resolved`. PolarBot will tell you when everything is back.
# Args: $minutes (how long the problem lasted), $resolver.
dns-alert-recovered = **DNS is working again**
    Resolver { $resolver } answers correctly again after about { $minutes } min.
