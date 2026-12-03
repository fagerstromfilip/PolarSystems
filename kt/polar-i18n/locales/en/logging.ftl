## logging.ftl: owned by its phase 3 task (see the phase 3 plan, "Task 0 output: ownership").
## Track L: /config log-level and the log-channel embeds.

## Command and option descriptions (max 100 chars)
cmd-config-log-level-desc = Choose how much is posted in the log channel (0 to 10)
cmd-config-log-level-opt-level-desc = 0 posts nothing, 10 posts everything; each level adds to the one below

## /config log-level and /config view
log-level-set = The log level is now { $level }. { $description }
log-level-set-no-channel = No log channel is set, so nothing is posted yet. Set one with /config log-channel.
config-view-log-level = Log level
config-view-log-level-value = { $level }: { $description }

## What each level adds (one line each)
log-level-0 = Nothing is logged.
log-level-1 = Adds scanner punishments: deletes, timeouts, kicks, bans and hacked accounts.
log-level-2 = Adds moderation done through PolarBot.
log-level-3 = Adds every message the scanner flags.
log-level-4 = Adds Discord's own moderation: bans, unbans, timeouts, kicks and AutoMod actions.
log-level-5 = Adds members joining and leaving, and invites being created, deleted and used.
log-level-6 = Adds deleted and edited messages, with the text before and after when known.
log-level-7 = Adds changes to roles, channels, the server, emojis, stickers and webhooks.
log-level-8 = Adds nickname, avatar, username and role changes, and voice activity.
log-level-9 = Adds reactions, threads, pins and every scan score with its reasons.
log-level-10 = Adds every message, presence, typing, command and other Discord event.

## Log batches
log-events-dropped = { $count ->
    [one] 1 event was dropped because too many happened at once.
   *[other] { $count } events were dropped because too many happened at once.
}
log-footer = Log level { $level }

## Shared values
log-empty = (empty)
log-none = None
log-unknown = Unknown
log-unlimited = Unlimited
log-never = Never
log-no-reason = No reason given
log-not-cached = Not available (the message was not cached)

## Field names
log-field-user = User
log-field-author = Author
log-field-moderator = Moderator
log-field-channel = Channel
log-field-message = Message
log-field-score = Score
log-field-reasons = Reasons
log-field-reason = Reason
log-field-error = Error
log-field-duration = Duration
log-field-until = Until
log-field-rule = Rule
log-field-action = Action
log-field-matched = Matched content
log-field-account-created = Account created
log-field-code = Invite code
log-field-inviter = Created by
log-field-max-uses = Max uses
log-field-expires = Expires after
log-field-count = Messages
log-field-before = Before
log-field-after = After
log-field-name = Name
log-field-id = ID
log-field-changes = Changes
log-field-added = Added
log-field-removed = Removed
log-field-from = From
log-field-emoji = Emoji
log-field-thread = Thread
log-field-parent = Parent channel
log-field-attachments = Attachments
log-field-status = Status
log-field-activity = Activity
log-field-command = Command
log-field-event = Event

## Titles
log-title-scanner = Scanner: { $action }
log-scanner-delete = message deleted
log-scanner-timeout = member timed out
log-scanner-kick = member kicked
log-scanner-ban = member banned
log-scanner-hacked = hacked account handled
log-title-bot-moderation = Moderation through PolarBot: { $action }
log-title-flagged = Message flagged
log-title-ban-add = Member banned
log-title-ban-remove = Member unbanned
log-title-timeout-set = Member timed out
log-title-timeout-removed = Timeout removed
log-title-kick = Member kicked
log-title-automod = AutoMod action
log-title-member-join = Member joined
log-title-member-leave = Member left
log-title-invite-create = Invite created
log-title-invite-delete = Invite deleted
log-title-invite-use = Invite used
log-title-message-delete = Message deleted
log-title-bulk-delete = Messages bulk deleted
log-title-message-edit = Message edited
log-title-object = { $object } { $change }
log-object-role = Role
log-object-channel = Channel
log-object-guild = Server
log-object-emoji = Emoji
log-object-sticker = Sticker
log-object-webhook = Webhook
log-change-create = created
log-change-update = updated
log-change-delete = deleted
log-title-nickname = Nickname changed
log-title-avatar = Avatar changed
log-title-member-roles = Member roles changed
log-title-username = Username changed
log-title-voice-join = Joined voice
log-title-voice-leave = Left voice
log-title-voice-move = Moved voice channel
log-title-voice-mute = Muted in voice
log-title-voice-unmute = Unmuted in voice
log-title-voice-deafen = Deafened in voice
log-title-voice-undeafen = Undeafened in voice
log-title-reaction-add = Reaction added
log-title-reaction-remove = Reaction removed
log-title-thread = Thread { $change }
log-title-pins = Pins changed
log-title-scan-score = Scan score
log-title-message = Message sent
log-title-presence = Presence changed
log-title-typing = Typing
log-title-interaction = Command or interaction used
log-title-gateway = Discord event

## Log everything (0.5.0)
log-title-message-part = Message (part { $part })
log-title-message-details = Message details
log-field-embeds = Embeds
log-field-stickers = Stickers
log-field-poll = Poll
log-field-ids = Ids
log-field-actor = By
log-actor-own = PolarBot itself
log-truncated = *…truncated: the message is longer than PolarBot logs.*
log-and-more = …and { $n } more
log-embeds-count = { $n } embed(s)

## Changes made from the dashboard (0.7.0)
log-title-dashboard = Setting changed via the dashboard
log-field-setting = Setting
