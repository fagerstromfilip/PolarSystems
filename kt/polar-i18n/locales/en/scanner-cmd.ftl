## scanner-cmd.ftl: owned by Task G (/scanner), including its command descriptions.

## Command and option descriptions (max 100 chars)
cmd-scanner-desc = Configure the scam and spam scanner
cmd-scanner-status-desc = Show the scanner settings for this server
cmd-scanner-enable-desc = Turn the scanner on
cmd-scanner-disable-desc = Turn the scanner off
cmd-scanner-actions-desc = Let the scanner delete and punish, or only log (log-only mode)
cmd-scanner-actions-opt-enabled-desc = True to let the scanner act, false for log-only mode
cmd-scanner-thresholds-desc = Set the scores (1 to 100) at which the scanner logs, deletes and punishes
cmd-scanner-thresholds-opt-log-desc = Log flagged messages at or above this score
cmd-scanner-thresholds-opt-delete-desc = Delete flagged messages at or above this score
cmd-scanner-thresholds-opt-punish-desc = Punish the author at or above this score
cmd-scanner-punishment-desc = Choose what happens to the author at the punish threshold
cmd-scanner-punishment-opt-action-desc = The punishment
cmd-scanner-punishment-opt-duration-desc = Timeout length, e.g. 1h or 2d (1 minute to 28 days)
cmd-scanner-hacked-desc = Choose what happens when an account posts the same link in many channels
cmd-scanner-hacked-opt-action-desc = The action
cmd-scanner-mod-role-desc = Set the role pinged on punishments and hacked accounts
cmd-scanner-mod-role-opt-role-desc = The mod role (leave empty to clear it)
cmd-scanner-invites-desc = Choose whether Discord invite links are allowed
cmd-scanner-invites-opt-allow-desc = True to allow invites, false to flag them
cmd-scanner-channel-desc = Monitor or exempt a channel, or clear its rule
cmd-scanner-channel-opt-channel-desc = The channel
cmd-scanner-channel-opt-rule-desc = The rule for this channel
cmd-scanner-channel-mode-desc = Scan all channels or only the monitored ones
cmd-scanner-channel-mode-opt-mode-desc = Which channels to scan
cmd-scanner-exempt-role-desc = Exempt a role from the scanner, or stop exempting it
cmd-scanner-exempt-role-opt-role-desc = The role
cmd-scanner-exempt-role-opt-exempt-desc = True to exempt the role, false to scan it again
cmd-scanner-allow-desc = Add a domain to the allow list
cmd-scanner-allow-opt-domain-desc = The domain, e.g. example.com
cmd-scanner-block-desc = Add a domain to the block list
cmd-scanner-block-opt-domain-desc = The domain, e.g. example.com
cmd-scanner-unlist-desc = Remove a domain from the allow or block list
cmd-scanner-unlist-opt-domain-desc = The domain, e.g. example.com
cmd-scanner-analyze-desc = Dry run: rate a text, message link or attachment without acting or storing
cmd-scanner-analyze-opt-text-desc = Text to analyze
cmd-scanner-analyze-opt-message-desc = Link to a message in this server
cmd-scanner-analyze-opt-attachment-desc = A file to rate by its name and type; an image is also read for text
# Message command "Analyze with PolarBot" (no description on Discord; for /help).
cmd-analyze-menu-desc = Right-click a message, then Apps, then Analyze with PolarBot: a dry-run scanner rating

## /scanner status
scanner-status-title = Scanner settings
scanner-status-enabled = Status
scanner-status-actions = Actions
scanner-actions-status-on = On: deletes and punishes at the thresholds below
scanner-actions-status-off = Log-only mode: flagged messages are only logged. Turn actions on with /scanner actions enabled:True
scanner-status-thresholds = Thresholds
scanner-status-thresholds-value = Log { $log } · Delete { $delete } · Punish { $punish }
scanner-status-punishment = Punishment
scanner-status-hacked = Hacked accounts
scanner-status-mod-role = Mod role
scanner-status-invites = Discord invites
scanner-status-channel-mode = Channels
scanner-status-monitored = Monitored channels
scanner-status-exempt-channels = Exempt channels
scanner-status-exempt-roles = Exempt roles
scanner-status-allow = Allowed domains
scanner-status-block = Blocked domains
scanner-status-threat = Threat list entries
scanner-status-inactive = (inactive: log-only mode)
scanner-status-mod-role-hint = No ping role is chosen, so the roles given Mod or Admin with /perms are pinged (up to 3). Choose one with /scanner mod-role to override.
scanner-status-stats = Flagged messages
scanner-status-stats-value = Today (UTC): { $today_flagged } flagged · { $today_acted } acted on
    Last 7 days: { $week_flagged } flagged · { $week_acted } acted on
scanner-status-rules = Exemptions and domain rules
scanner-status-no-rules = No exemptions or domain rules

## /scanner analyze and the "Analyze with PolarBot" message command (dry run)
scanner-analyze-title = Scanner analysis (dry run)
scanner-analyze-dry-run = Nothing was stored, deleted or posted, and nobody was punished.
scanner-analyze-footer = Flood and hacked-account checks need live messages and are not part of a dry run.
scanner-analyze-source-text = Source: pasted text (scored as an established member with no history)
scanner-analyze-source-message = Source: { $link }
scanner-analyze-source-attachments = { $count ->
    [one] Source: 1 uploaded attachment
   *[other] Source: { $count } uploaded attachments
}
scanner-analyze-field-rating = Rating
scanner-analyze-rating-value = **{ $rating }/100** · { $band }
scanner-analyze-scanner-score = Scanner score { $score }/100 (attachment checks are not part of the live scanner yet)
scanner-analyze-band-low = Low
scanner-analyze-band-elevated = Elevated
scanner-analyze-band-high = High
scanner-analyze-band-severe = Severe
scanner-analyze-field-would = The scanner would
scanner-analyze-would-disabled = Do nothing: the scanner is off in this server
scanner-analyze-would-nothing = Do nothing: below the log threshold ({ $threshold })
scanner-analyze-would-log = Log it and post a card for the mods
scanner-analyze-would-del = Delete the message
scanner-analyze-would-to = Delete the message and time out the author
scanner-analyze-would-kick = Delete the message and kick the author
scanner-analyze-would-ban = Delete the message and ban the author
scanner-analyze-would-hack = Delete the matching messages (hacked account)
scanner-analyze-would-log-only = Only log it: log-only mode is on (with actions on: { $otherwise })
scanner-analyze-field-reasons = Reasons (weight)
scanner-analyze-no-reasons = No signals: nothing in the text looks like spam or a scam
scanner-analyze-more = …and { $count } more
scanner-analyze-field-domains = Domains (⚠ = risky)
scanner-analyze-field-attachment = Attachment { $n }
scanner-analyze-attachment-clean = No warning signs in the name or type
scanner-analyze-image-later = Image content checks (known-bad hashes, NSFW) arrive in a later release.
scanner-analyze-class-image = image
scanner-analyze-class-video = video
scanner-analyze-class-audio = audio
scanner-analyze-class-executable = program
scanner-analyze-class-script = script
scanner-analyze-class-archive = archive
scanner-analyze-class-document = document
scanner-analyze-class-other = file
scanner-none = None
scanner-on = On
scanner-off = Off
scanner-punish-none = No punishment
scanner-punish-timeout = Timeout for { $duration }
scanner-punish-kick = Kick
scanner-punish-ban = Ban
scanner-hacked-none = Do nothing
scanner-hacked-delete = Delete the messages
scanner-hacked-delete_timeout = Delete the messages and time out the author
scanner-invites-allowed = Allowed
scanner-invites-flagged = Flagged
scanner-mode-all = All channels except exempt ones
scanner-mode-selected = Only monitored channels

## Replies
scanner-enabled = The scanner is now on.
scanner-disabled = The scanner is now off.
scanner-actions-on = Scanner actions are on: flagged messages are deleted and authors punished at the thresholds.
scanner-actions-off = Log-only mode: the scanner only logs flagged messages and never deletes or punishes.
scanner-thresholds-set = Thresholds set: log { $log }, delete { $delete }, punish { $punish }.
scanner-punishment-set = Punishment at the punish threshold: { $action }.
scanner-hacked-set = Hacked accounts: { $action }.
scanner-mod-role-set = { $role } is now the mod role. It is pinged on punishments and hacked accounts.
scanner-mod-role-cleared = The mod role is cleared.
scanner-invites-on = Discord invite links are now allowed.
scanner-invites-off = Discord invite links are now flagged.
scanner-channel-monitor = { $channel } is now monitored.
scanner-channel-exempt = { $channel } is now exempt from the scanner.
scanner-channel-cleared = { $channel } no longer has a scanner rule.
scanner-channel-mode-set = The scanner now scans: { $mode }.
scanner-channel-mode-selected-hint = Use /scanner channel to choose the monitored channels.
scanner-exempt-role-added = Members with { $role } are now exempt from the scanner.
scanner-exempt-role-removed = Members with { $role } are scanned again.
scanner-domain-allowed = { $domain } is now on the allow list.
scanner-domain-blocked = { $domain } is now on the block list.
scanner-domain-unlisted = { $domain } is no longer on the allow or block list.

## Errors
err-analyze-nothing = Give a text, a message link or an attachment to analyze.
err-analyze-bad-link = That isn't a message link. Right-click a message, choose Copy Message Link and paste it.
err-analyze-other-guild = That message is in another server. Only messages in this server can be analyzed.
err-analyze-no-access = You can't read messages in that channel, so it can't be analyzed for you.
err-analyze-message-unavailable = That message can't be read: it may be deleted, or I can't see that channel.
err-scanner-thresholds-none = Give at least one threshold.
err-scanner-threshold-range = Each threshold must be from 1 to 100.
err-scanner-thresholds-order = The thresholds must be in order: log ≤ delete ≤ punish.
err-scanner-timeout-too-short = The timeout must be at least 1 minute.
err-scanner-bad-domain = That isn't a valid domain. Use a name like example.com.
err-scanner-public-suffix = That is a public suffix shared by many sites. Use a full domain like example.co.uk.
err-scanner-official-domain = You can't block an official domain such as discord.com.
err-scanner-domain-not-listed = That domain isn't on the allow or block list.
err-scanner-unknown-channel = That channel doesn't belong to this server.
err-scanner-unknown-role = That role doesn't belong to this server.
err-scanner-everyone-role = You can't use @everyone here.

## /scanner nsfw-links (0.3.1)
cmd-scanner-nsfw-links-desc = Choose what happens to links to adult sites (never in age-restricted channels)
cmd-scanner-nsfw-links-opt-action-desc = Ignore, Log, Delete, or Delete and time out
scanner-nsfw-ignore = Ignored
scanner-nsfw-log = Logged
scanner-nsfw-delete = Deleted
scanner-nsfw-delete-timeout = Deleted and the author timed out
# Args: $action.
scanner-nsfw-set = Adult-site links: { $action }. Channels Discord marks age-restricted are never affected.
scanner-nsfw-log-only-hint = The scanner is in log-only mode, so these links are only logged until you run `/scanner actions enabled:True`.
scanner-status-nsfw = Adult-site links
# Args: $count.
scanner-status-nsfw-lists = { $count } domains on the adult-site lists

## /scanner analyze explanations (0.3.1)
scanner-analyze-field-why = Why
scanner-analyze-field-what-to-do = What to do
# 0.5.0: the text PolarBot read in an attached image (OCR), shortened.
scanner-analyze-field-image-text = Text in image
# Args: $action (the NSFW-link setting, e.g. "Deleted").
scanner-analyze-would-nsfw = Adult-site link: { $action } (never in age-restricted channels)

## /scanner phrase (0.5.0): the server's own scam phrases
cmd-scanner-phrase-desc = The server's own scam phrases
cmd-scanner-phrase-add-desc = Add a phrase that counts towards the scam score
cmd-scanner-phrase-add-opt-text-desc = The phrase, 3 to 100 characters
cmd-scanner-phrase-add-opt-weight-desc = How strongly it counts, 1 (a little) to 5 (a lot)
cmd-scanner-phrase-remove-desc = Remove one of the server's phrases
cmd-scanner-phrase-remove-opt-id-desc = The number shown by /scanner phrase list
cmd-scanner-phrase-remove-opt-text-desc = Or the phrase itself
cmd-scanner-phrase-list-desc = List the server's phrases
scanner-phrase-added = Added phrase `#{ $id }`: { $phrase } with weight { $weight } of 5. Matching ignores case, punctuation and spacing. { $count } of { $max } phrases used.
scanner-phrase-removed = Removed phrase `#{ $id }`: { $phrase }.
scanner-phrase-list-title = Custom phrases ({ $count } of { $max })
scanner-phrase-list-line = `#{ $id }` · weight { $weight } · { $phrase }
scanner-phrase-list-empty = This server has no custom phrases. Add one with `/scanner phrase add`.
err-scanner-phrase-length = A phrase is 3 to 100 characters.
err-scanner-phrase-control = A phrase can't contain line breaks or other control characters.
err-scanner-phrase-short = After removing punctuation, links and symbols, that phrase has fewer than 3 letters or digits left. Use real words.
err-scanner-phrase-single = A single short word would match ordinary chat. Use a word of at least 4 letters, or two or more words.
err-scanner-phrase-builtin = PolarBot already knows that phrase. Add your own wording instead.
err-scanner-phrase-weight = The weight is a number from 1 to 5.
err-scanner-phrase-duplicate = That phrase already exists (matching ignores case, punctuation, spacing and look-alike letters).
err-scanner-phrase-cap = A server can have at most { $max } custom phrases. Remove one first.
err-scanner-phrase-none = Give the number of the phrase (`id`) or the phrase itself (`text`).
err-scanner-phrase-not-found = There is no such phrase. `/scanner phrase list` shows them.
err-scanner-phrase-invalid = That phrase can't be saved.

## /check and "Check with PolarBot" (0.5.0): anyone can ask whether a text, screenshot or message looks like a scam.
cmd-check-desc = Is this a scam? Check a text or a screenshot (only you see the answer)
cmd-check-opt-text-desc = The text to check
cmd-check-opt-image-desc = A screenshot or image; PolarBot reads the text in it
# Message command "Check with PolarBot" (no description on Discord; for /help).
cmd-check-menu-desc = Right-click a message, then Apps, then Check with PolarBot: is it a scam?
check-title = Scam check
check-field-likelihood = How likely is it a scam?
check-field-why = Why
check-field-what-to-do = What to do
check-band-low = Unlikely. Nothing here looks like a scam.
check-band-elevated = Possible. Some things look suspicious.
check-band-high = Likely a scam.
check-band-severe = Very likely a scam.
check-what-to-do-low = Nothing special. Even so, never share passwords or login codes, and be careful with links and files you didn't expect.
check-what-to-do-risky = Don't click its links or open its files, and don't reply with codes or passwords. Block the sender, and report the message to the server's staff (or to Discord) if it came from a server.
check-footer = An automatic guess that can be wrong. Nothing you sent was stored.
check-note-image-text = Text from image: PolarBot read the text in the image and included it in this check.
check-image-problem-not-an-image = One file is not a PNG, JPEG, WebP or GIF image, so its text was not read.
check-image-problem-file-too-large = One image is too large to read (at most 8 MiB), so its text was not read.
check-image-problem-dimensions-too-large = One image is too large to read (at most 3000 × 3000 pixels), so its text was not read.
check-image-problem-unreadable = One image could not be opened, so its text was not read.
check-image-problem-timed-out = Reading the text in one image took too long, so it was skipped.
check-image-problem-busy = Too many images are being read right now, so the text of one image was skipped. Try again shortly.
check-image-problem-download = One image could not be downloaded, so its text was not read.
check-image-problem-unavailable = Reading the text in images is not available right now.
check-image-problem-failed = Reading the text in one image failed.
check-err-rate-limit = Slow down: you can check again in { $secs } s.
check-err-nothing = Give me something to check: a text, or an image (or use Apps on a message).
check-err-image-no-text = I could not find any text in that image.
check-err-image-not-an-image = That is not a PNG, JPEG, WebP or GIF image.
check-err-image-file-too-large = That image is too large to read (at most 8 MiB).
check-err-image-dimensions-too-large = That image is too large to read (at most 3000 × 3000 pixels).
check-err-image-unreadable = I could not open that image.
check-err-image-timed-out = Reading the text in that image took too long. Try a smaller or clearer picture.
check-err-image-busy = Too many images are being read right now. Try again shortly.
check-err-image-download = I could not download that image. Try again in a moment.
check-err-image-unavailable = Reading the text in images is not available right now. You can paste the text with `/check text:`.
check-err-image-failed = Reading the text in that image failed. You can paste the text with `/check text:`.
