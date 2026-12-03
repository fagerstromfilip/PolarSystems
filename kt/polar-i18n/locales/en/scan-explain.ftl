## scan-explain.ftl: plain-English explanations in `/scanner analyze` (0.3.1).
## One key per signal kind: scan-explain-<kind> (polar-scan/src/explain.rs). Each gets the
## arguments of the signal's reason; the lookalike also gets $official (the real address).

scan-explain-threat-list = { $domain } is on a public list of known phishing and scam sites. Real services never use it.
scan-explain-guild-blocked = { $domain } is on this server's block list.
scan-explain-lookalike = { $domain } is a lookalike of { $brand }: the real address is { $official }. Fake login pages steal accounts this way.
scan-explain-punycode = { $domain } mixes letters from different alphabets so it looks like a familiar name.
scan-explain-ip-url = The link goes to a bare IP address instead of a named site, which real services almost never do.
scan-explain-shortener = The link shortener { $domain } hides where the link really goes.
scan-explain-suspicious-tld = { $domain } pairs bait words with a cheap throwaway domain ending.
scan-explain-masked-link = The link text shows { $shown }, but clicking it opens { $domain }.
scan-explain-invite = It invites people to another Discord server, a common way to pull members into scam servers.
scan-explain-scam-phrase = "{ $phrase }" is wording scams often use. On its own it scores low, because people also talk about scams.
scan-explain-mass-mention = It pings { $count } users or roles at once, typical of spam.
scan-explain-everyone = It tries to ping everyone, typical of spam and hacked accounts.
scan-explain-new-account = The account is only { $hours } hours old; scammers use fresh accounts.
scan-explain-recently-joined = The author joined { $minutes } minutes ago; spam often comes right after joining.
scan-explain-hacked-burst = The same link went to { $channels } channels within { $seconds } seconds: the account is probably hacked.
scan-explain-flood = { $count } messages within { $seconds } seconds: a flood.
scan-explain-allowlisted = { $domain } is on this server's allow list, which lowers the score.
scan-explain-prior-punishments = The author was punished { $count } times in this server in the last 180 days.
scan-explain-executable = A .{ $extension } file runs a program when opened. Never open programs from strangers.
scan-explain-double-extension = The file looks like .{ $shown } but really is .{ $extension }, a program in disguise.
scan-explain-type-mismatch = The file is named .{ $extension } but sent as { $type }: its type is disguised.
scan-explain-critical-phrase = "{ $phrase }" is a well-known scam script; it almost never appears in anything but the scam itself.
scan-explain-social-funnel = It tries to move the conversation to another app or account. Scammers move you off Discord, where they can't be reported or banned.
scan-explain-profile-redirect = It sends you to another Discord profile to message, a common last step of that move.
scan-explain-adult-domain = { $domain } is an adult site. This is not a scam signal; the server's NSFW-link setting decides what happens (never in age-restricted channels).
# 0.5.0: the server's own phrases (/scanner phrase).
scan-explain-custom-phrase = "{ $phrase }" is one of this server's own scam phrases, added by its admins. It adds to the score but never decides it alone.

# Extra lines.
# A scam phrase without any link. Args: $score (what the same text would score with a lookalike link).
scan-explain-phrase-no-link = Without a link the risk stays low; with a suspicious link this text would score about { $score }.
scan-explain-nothing = Nothing in this message looks like a scam.
# "What to do", shown from the Elevated band.
scan-explain-what-to-do = Don't click its links or open its files, don't reply with codes or passwords, block the sender and report the message to the server's staff.
