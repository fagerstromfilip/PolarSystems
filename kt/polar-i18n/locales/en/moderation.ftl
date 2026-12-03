# en/moderation.ftl

## Modlog embeds
modlog-title-ban = Member banned
modlog-title-unban = Member unbanned
modlog-title-kick = Member kicked
modlog-title-timeout = Member timed out
modlog-title-untimeout = Timeout removed
modlog-title-warn = Member warned
modlog-title-purge = Messages purged
modlog-title-slowmode = Slowmode changed
modlog-title-lock = Channel locked
modlog-title-lock-server = Server locked
modlog-title-unlock = Channel unlocked
modlog-title-unlock-server = Server unlocked
modlog-field-target = Member
modlog-field-moderator = Moderator
modlog-field-reason = Reason
modlog-field-duration = Duration
modlog-no-reason = No reason given
modlog-field-channel = Channel
modlog-field-deleted = Deleted
modlog-field-filters = Filters
modlog-field-skipped = Skipped
modlog-field-slowmode = Slowmode
modlog-field-channels = Channels locked
modlog-field-roles-skipped = Roles without access
modlog-purge-bots = only bots
modlog-purge-no-filter = none
modlog-purge-skipped = { $pinned } pinned, { $old ->
        [0] 0
       *[other] at least { $old }
    } older than 14 days
slowmode-off-value = Off

## Duration units (format_duration joins them with spaces, e.g. "1 h 30 min")
duration-weeks = { $n } w
duration-days = { $n } d
duration-hours = { $n } h
duration-minutes = { $n } min
duration-seconds = { $n } s

## Moderation commands: cmd-<name>-desc, cmd-<name>-opt-<option>-desc (max 100 chars)
cmd-ban-desc = Ban a user from the server
cmd-ban-opt-user-desc = User to ban
cmd-ban-opt-reason-desc = Reason, shown in the audit log and the modlog
cmd-ban-opt-delete_messages-desc = Also delete the user's recent messages
cmd-ban-choice-none = Don't delete any
cmd-ban-choice-1h = Previous hour
cmd-ban-choice-1d = Previous 24 hours
cmd-ban-choice-7d = Previous 7 days
cmd-unban-desc = Lift a user's ban
cmd-unban-opt-user-desc = User to unban (enter their user ID if they are not in the server)
cmd-unban-opt-reason-desc = Reason, shown in the audit log and the modlog
cmd-kick-desc = Kick a member from the server
cmd-kick-opt-user-desc = Member to kick
cmd-kick-opt-reason-desc = Reason, shown in the audit log and the modlog
cmd-timeout-desc = Time out a member so they cannot chat or talk
cmd-timeout-opt-user-desc = Member to time out
cmd-timeout-opt-duration-desc = Length, e.g. 10m, 1h30m or 7d (at most 28 days)
cmd-timeout-opt-reason-desc = Reason, shown in the audit log and the modlog
cmd-untimeout-desc = Remove a member's timeout
cmd-untimeout-opt-user-desc = Member whose timeout to remove
cmd-untimeout-opt-reason-desc = Reason, shown in the audit log and the modlog
cmd-warn-desc = Warn a member
cmd-warn-opt-user-desc = Member to warn
cmd-warn-opt-reason-desc = Reason for the warning (at most 500 characters)
cmd-warnings-desc = List a user's warnings
cmd-warnings-opt-user-desc = User whose warnings to show
cmd-purge-desc = Delete recent messages in this channel
cmd-purge-opt-amount-desc = How many messages to delete (1 to 100)
cmd-purge-opt-user-desc = Only delete messages from this user
cmd-purge-opt-contains-desc = Only delete messages containing this text
cmd-purge-opt-bots-desc = Only delete messages sent by bots
cmd-slowmode-desc = Set how often members can send messages in a channel
cmd-slowmode-opt-seconds-desc = Seconds between messages per member (0 turns it off, at most 21600)
cmd-slowmode-opt-channel-desc = The channel (default: this one)
cmd-lock-desc = Stop members from sending messages in a channel or in the whole server
cmd-lock-opt-channel-desc = The channel to lock (default: this one)
cmd-lock-opt-reason-desc = Why (shown in the audit log and the log channel)
cmd-lock-opt-server-desc = Lock every text channel I can manage instead of one channel
cmd-unlock-desc = Let members send messages again in a locked channel or server
cmd-unlock-opt-channel-desc = The channel to unlock (default: this one)
cmd-unlock-opt-server-desc = Unlock the channels a server lock locked (not channels locked one by one)
cmd-modlog-desc = Show the latest moderation actions
cmd-modlog-opt-user-desc = Only show actions against this user

## Confirmations (ephemeral)
mod-done-ban = { $user } has been banned.
mod-done-unban = { $user } has been unbanned.
mod-done-kick = { $user } has been kicked.
mod-done-timeout = { $user } has been timed out for { $duration }.
mod-done-untimeout = The timeout for { $user } has been removed.
mod-done-warn = { $user } has been warned.
mod-done-not-logged = Note: the action could not be saved to the moderation log.
err-not-banned = That user is not banned.

## /warnings and /modlog
warnings-title = Warnings for { $user } ({ $count })
warnings-empty = { $user } has no warnings.
warnings-more = Showing the latest { $shown } of { $count }.
modlog-list-title = Moderation log
modlog-list-title-user = Moderation log for { $user }
modlog-empty = No moderation actions have been logged yet.
modlog-empty-user = No moderation actions have been logged for { $user }.

## /purge and /slowmode
purge-done = { $deleted ->
        [one] Deleted 1 message.
       *[other] Deleted { $deleted } messages.
    }
purge-none = No messages matched, so nothing was deleted.
purge-skipped-pinned = { $pinned ->
        [one] Skipped 1 pinned message.
       *[other] Skipped { $pinned } pinned messages.
    }
purge-skipped-old = { $old ->
        [one] Skipped at least 1 message older than 14 days (Discord can't bulk delete those).
       *[other] Skipped at least { $old } messages older than 14 days (Discord can't bulk delete those).
    }
slowmode-set = Slowmode in { $channel } is now { $duration }.
slowmode-off = Slowmode in { $channel } is off.

## /lock and /unlock
lock-done = Locked { $channel }. Members can't send messages, add reactions or start threads there until you run `/unlock`. Moderators and PolarBot still can.
lock-already = { $channel } is already locked. Run `/unlock` to open it again.
lock-server-done = { $locked ->
        [one] Locked 1 channel.
       *[other] Locked { $locked } channels.
    }
lock-server-already = Already locked: { $n }.
lock-server-no-permission = Skipped { $n } where I lack the View Channel, Manage Channels or Manage Roles permission.
lock-server-failed = Failed: { $n }. Check my permissions and run it again.
lock-skipped-roles = I couldn't update the permissions of these moderator roles (Discord refused, usually because they're above my highest role), so they may be blocked there: { $roles }
unlock-done = Unlocked { $channel }. Its permissions are back to what they were before the lock.
unlock-not-locked = { $channel } isn't locked by PolarBot.
unlock-channel-gone = { $channel } no longer exists, so its lock was dropped.
unlock-partial = I couldn't restore all permissions in { $channel }. Check my permissions and run `/unlock` again.
unlock-server-none = There is no server lock to undo.
unlock-server-done = { $unlocked ->
        [one] Unlocked 1 channel.
       *[other] Unlocked { $unlocked } channels.
    }
unlock-server-gone = Channels that no longer exist: { $n }.
unlock-server-partial = Channels I couldn't fully restore: { $n }. Check my permissions and run `/unlock server:True` again.

## Raid mode (/raid and the alert card)
cmd-raid-desc = Raid mode: lock the server when many members join at once
cmd-raid-on-desc = Turn raid mode on and lock the server
cmd-raid-off-desc = Turn raid mode off and unlock the server
cmd-raid-status-desc = Show whether raid mode is on and the alert settings
cmd-raid-settings-desc = Change when PolarBot raises a raid alert
cmd-raid-settings-opt-joins-desc = Members joining within the window that raise an alert (3 to 100)
cmd-raid-settings-opt-window-desc = The window in seconds (10 to 600)
cmd-raid-settings-opt-auto-lock-desc = Lock the server automatically when a raid is detected
raid-on-word = on
raid-off-word = off
raid-on-done = Raid mode is on.
raid-on-already = Raid mode is already on (since { $since }).
raid-on-end-hint = End it with `/raid off` or the button on the alert in the log channel.
raid-on-no-card = The server has no log channel, so no alert was posted. Set one with `/config log-channel`.
raid-off-not-on = Raid mode isn't on.
raid-status-off = Raid mode is off.
raid-status-on = Raid mode has been on since { $since }. The server is not locked.
raid-status-on-locked = Raid mode has been on since { $since }. The server is locked.
raid-status-detections = Raids detected: { $day } in the last 24 hours, { $week } in the last 7 days.
raid-settings-line = Alert when { $joins } members join within { $window } seconds (accounts younger than 7 days count double). Auto-lock: { $auto }.
raid-settings-saved = Saved.
raid-outcome-ended = Raid mode is off.
raid-outcome-ended-unlocked = Raid mode is off and the server is unlocked ({ $n } channels restored).
raid-outcome-ended-partial = Raid mode is off, but { $n } channels couldn't be fully restored. Check my permissions and run `/unlock server:True` again.
raid-outcome-dismissed = Dismissed. Nothing was locked.
raid-modlog-automatic = PolarBot (automatic)
modlog-title-raid-on = Raid mode turned on
modlog-title-raid-off = Raid mode turned off
modlog-field-channels-restored = Channels restored
raid-outcome-stale = Raid mode had already ended.
raid-outcome-locked = { $summary }
raid-card-title-detected = Possible raid: many members joined at once
raid-card-title-manual = Raid mode is on
raid-card-field-joins = What happened
raid-card-field-lock = Server lock
raid-card-field-since = Since
raid-card-field-handled = Handled
raid-card-handled = Handled by { $moderator }: { $outcome }
raid-card-joins = { $joins } members joined within { $window } seconds (accounts younger than 7 days count double).
raid-card-manual = Turned on by { $moderator }.
raid-card-lock-off = Not locked. Press Lock server to stop members from sending messages, or Dismiss if this is fine.
raid-card-lock-failed = I couldn't lock the server. Check my permissions, then press Lock server again.
raid-card-lock-retry = Press Lock server to try again, or Dismiss to end raid mode.
raid-card-btn-end = End raid mode
raid-card-btn-lock = Lock server
raid-card-btn-dismiss = Dismiss

## Moderator notes (/note)
cmd-note-desc = Moderator notes about a member
cmd-note-add-desc = Add a note about a user
cmd-note-list-desc = Show the notes about a user
cmd-note-remove-desc = Remove a note by its id
cmd-note-opt-user-desc = The user
cmd-note-add-opt-text-desc = The note (1 to 1000 characters)
cmd-note-remove-opt-id-desc = The note's id (shown by /note list)
note-added = Note `#{ $id }` added for { $user }. The user can see this note with /privacy my-data.
note-removed = Note `#{ $id }` removed.
note-list-empty = There are no notes about { $user }.
note-list-title = Notes about { $user } ({ $count })
note-list-more = Showing the latest { $shown } of { $count }.
modlog-title-note-add = Note added
modlog-title-note-remove = Note removed
modlog-field-note-id = Note
modlog-field-note-author = Written by

## Weekly report (0.5.0)
weekly-report-title = Weekly report
weekly-report-range = { $from } to { $to } (UTC)
weekly-report-quiet = A quiet week: no flagged messages, moderation actions, notes or raids.
weekly-report-field-scanner = Scanner
weekly-report-scanner-flagged = Flagged messages: { $n }
weekly-report-scanner-acted = Acted on: { $n }
weekly-report-field-actions = Punishments
weekly-report-actions-total = Total: { $n }
weekly-report-kind-ban = Bans
weekly-report-kind-unban = Unbans
weekly-report-kind-kick = Kicks
weekly-report-kind-timeout = Timeouts
weekly-report-kind-untimeout = Timeouts lifted
weekly-report-kind-warn = Warnings
weekly-report-field-moderators = By moderator
weekly-report-moderator-bot = PolarBot (scanner)
weekly-report-moderators-more = And { $moderators } more moderators: { $n }
weekly-report-field-notes = Notes added
weekly-report-field-raids = Raids detected
weekly-report-delta-more = { $n } more than the week before
weekly-report-delta-less = { $n } fewer than the week before
weekly-report-delta-same = same as the week before

## Welcome messages and role menus (0.6.0)
cmd-welcome-desc = Welcome new members and give them a role
cmd-welcome-set-desc = Set the welcome message and where it is posted
cmd-welcome-set-opt-channel-desc = The channel for the welcome message
cmd-welcome-set-opt-message-desc = Up to 1000 characters. Placeholders: { "{user}" } { "{server}" } { "{count}" }
cmd-welcome-off-desc = Stop welcoming new members with a message
cmd-welcome-test-desc = Show how the welcome message looks, only to you
cmd-welcome-autorole-desc = Give every new member a role
cmd-welcome-autorole-opt-role-desc = The role new members get
cmd-welcome-autorole-off-desc = Stop giving new members a role
welcome-set-done = Welcome message saved. New members will be welcomed in { $channel }.
welcome-set-ping = It mentions the new member, and only them.
welcome-off-done = The welcome message is off. The text is kept; `/welcome set` turns it on again.
welcome-off-already = The welcome message was already off.
welcome-test-header = Preview (nothing was posted):
welcome-test-target = It is posted in { $channel } when someone joins.
welcome-test-off = The welcome message is off (`/welcome set` turns it on). It would be posted in { $channel }.
welcome-test-no-access = PolarBot can't post in { $channel } right now. It needs View Channel, Send Messages and Embed Links there.
welcome-test-none = No welcome message is set. `/welcome set` sets one.
welcome-test-autorole = Auto-role: { $role }
welcome-test-no-autorole = No auto-role is set.
welcome-autorole-done = New members will get { $role }.
welcome-autorole-off-done = New members no longer get a role automatically.
welcome-autorole-off-already = No auto-role was set.
cmd-rolemenu-desc = Let members pick their own roles from a menu
cmd-rolemenu-create-desc = Post a new role menu
cmd-rolemenu-create-opt-channel-desc = The channel to post the menu in
cmd-rolemenu-create-opt-title-desc = The menu's title
cmd-rolemenu-create-opt-description-desc = Text shown under the title
cmd-rolemenu-add-desc = Add a role to a menu
cmd-rolemenu-add-opt-message-desc = The menu's message: its id or link
cmd-rolemenu-add-opt-role-desc = The role members can pick
cmd-rolemenu-add-opt-label-desc = What the choice says (default: the role's name)
cmd-rolemenu-add-opt-emoji-desc = An emoji shown next to the choice
cmd-rolemenu-remove-desc = Remove a role from a menu
cmd-rolemenu-remove-opt-message-desc = The menu's message: its id or link
cmd-rolemenu-remove-opt-role-desc = The role to take out of the menu
rolemenu-created = Role menu posted: { $link }. Add roles with `/rolemenu add message:{ $id } role:@Role`.
rolemenu-added = { $role } added to the menu ({ $n } of { $max }).
rolemenu-updated = { $role } was already in the menu; its label and emoji were updated.
rolemenu-removed = { $role } removed from the menu.
rolemenu-footer = Press a button to get that role. Press it again to remove it.
rolemenu-empty = No roles yet. An admin adds them with /rolemenu add.
rolemenu-result-added = Added: { $roles }
rolemenu-result-removed = Removed: { $roles }
rolemenu-result-failed = Couldn't change: { $roles }. PolarBot isn't allowed to manage these roles (or Discord refused).
rolemenu-result-nothing = Nothing changed.
rolemenu-slow-down = Slow down: wait a few seconds before pressing again.
cmd-ticket-desc = Private tickets with the moderators
cmd-ticket-panel-desc = Post a panel with an "Open a ticket" button
cmd-ticket-panel-opt-channel-desc = The channel for the panel and the ticket threads
cmd-ticket-close-desc = Close this ticket
cmd-ticket-close-opt-reason-desc = Why it is closed (up to 200 characters)
cmd-ticket-add-desc = Add a member to this ticket
cmd-ticket-add-opt-user-desc = The member to add
ticket-panel-text = **Need help?** Press the button to open a private ticket. Only you and the moderators can see it.
ticket-panel-button = Open a ticket
ticket-panel-done = The ticket panel is posted: { $link }. Members who press its button get a private thread in that channel.
ticket-panel-no-mod-role = No moderator role is set: give a role Mod with /perms set, or choose a ping role with /scanner mod-role
ticket-opened = Your ticket is open: { $link }
ticket-open-message = { $user } opened this ticket. { $mods }, someone will be with you as soon as possible.
ticket-open-message-no-mods = { $user } opened this ticket. No moderator role is set, so nobody was pinged.
ticket-open-hint = Moderators can add people with `/ticket add`. When it is solved, use `/ticket close`.
ticket-close-done = The ticket is closed.
ticket-closing-message = This ticket was closed by { $closer }.
ticket-closing-reason = Reason: { $reason }
ticket-add-done = { $user } was added to this ticket.
modlog-title-ticket-open = Ticket opened
modlog-title-ticket-close = Ticket closed
modlog-field-ticket = Ticket
modlog-field-ticket-closed-by = Closed by
modlog-ticket-deleted = The thread was deleted
