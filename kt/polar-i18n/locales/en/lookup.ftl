## lookup.ftl: /lookup (polarbot/src/commands/lookup.rs), release 0.3.0.

## Command and option descriptions (max 100 chars)
cmd-lookup-desc = Show a user's punishment history, account age and current scanner activity
cmd-lookup-opt-user-desc = The user to look up (also works for users who left)

## Reply
lookup-title = Lookup: { $user }
lookup-footer = Computed now from existing data; nothing was stored. History covers the last 180 days.
lookup-field-risk = Risk
lookup-field-account = Account
lookup-field-member = Member
lookup-field-behavior = Live scanner activity
lookup-field-history = Punishment history (180 days)
lookup-account-value = Created { $created }
lookup-member-value = Joined { $joined }
    Roles: { $roles } · highest { $highest }
lookup-member-left = Not a member of this server (history only)
lookup-behavior-value = Messages tracked (last { $window } s): { $messages } · last { $flood_window } s: { $recent }
    Flood: { $flood } · same link in { $channels } channels · hacked-account burst: { $burst }
lookup-behavior-none = No recent messages tracked
lookup-behavior-left = Not tracked (not a member)
lookup-history-none = No punishments in the last 180 days
lookup-yes = yes
lookup-no = no
lookup-none = none
lookup-unknown = unknown

## Risk band (computed on the fly, see `lookup::assess`)
lookup-band-low = Low
lookup-band-elevated = Elevated
lookup-band-high = High
lookup-reason-none = No warning signs in the data PolarBot has
lookup-reason-burst = Posting the same link in several channels right now (possible hacked account)
lookup-reason-banned = { $count ->
    [one] Banned once in the last 180 days
   *[other] Banned { $count } times in the last 180 days
}
lookup-reason-punishments = { $count ->
    [one] 1 punishment (ban, kick, timeout or warning) in the last 180 days
   *[other] { $count } punishments (bans, kicks, timeouts, warnings) in the last 180 days
}
lookup-reason-flood = Flooding right now
lookup-reason-new-account = New account: { $days } days old
lookup-reason-recent-join = Joined { $hours } h ago with an account younger than { $days } days

## Action kinds in the history list
lookup-field-notes = Moderator notes
lookup-notes-none = No notes
lookup-notes-count = { $count ->
    [one] 1 note, the latest:
   *[other] { $count } notes, the latest:
}
lookup-kind-ban = Ban
lookup-kind-unban = Unban
lookup-kind-kick = Kick
lookup-kind-timeout = Timeout
lookup-kind-untimeout = Timeout lifted
lookup-kind-warn = Warning
