# en/setup.ftl
# /setup, /config and /perms: command descriptions (max 100 chars), replies and errors.

## Command and option descriptions
cmd-setup-desc = Set up PolarBot: choose the modlog channel
cmd-setup-opt-log-channel-desc = Channel where moderation actions are logged
cmd-config-desc = View or change PolarBot's settings
cmd-config-log-channel-desc = Change or turn off the modlog channel
cmd-config-log-channel-opt-channel-desc = New modlog channel (leave empty to turn off logging)
cmd-config-view-desc = Show the current settings
cmd-perms-desc = Manage which roles have which permission level
cmd-perms-set-desc = Give a role a permission level
cmd-perms-set-opt-role-desc = The role
cmd-perms-set-opt-level-desc = The permission level
cmd-perms-remove-desc = Remove a role's permission level
cmd-perms-remove-opt-role-desc = The role
cmd-perms-list-desc = List the roles that have a permission level

## Replies
setup-done = PolarBot is set up. Moderation actions will be logged in { $channel }.
config-log-channel-set = Moderation actions will now be logged in { $channel }.
config-log-channel-cleared = Moderation logging is now turned off.
config-view-title = PolarBot settings
config-view-log-channel = Modlog channel
config-view-log-channel-none = None (logging is off)
config-view-roles = Role levels
config-view-roles-empty = No roles have a level. Members with Administrator count as Owner.
perms-set = { $role } now has the { $level } level.
perms-removed = { $role } no longer has a permission level.
perms-list = Roles with a permission level:
perms-list-empty = No roles have a permission level. Members with Administrator count as Owner, everyone else as User.

## Errors
err-log-channel-no-access = I can't post in that channel. I need View Channel, Send Messages and Embed Links there.
err-perms-everyone = You can't give @everyone a permission level.
err-perms-unknown-role = That role doesn't belong to this server.

## /config announcements-channel (0.3.1)
cmd-config-announcements-channel-desc = Choose the staff channel for PolarBot's update notices
cmd-config-announcements-channel-opt-channel-desc = Staff announcements channel (leave empty to detect it by name)
config-announcements-set = PolarBot's update notices will now be posted in { $channel }.
config-announcements-cleared = The announcements channel is cleared. Update notices go to a channel named like "staff-announcements" if PolarBot finds one, otherwise to the modlog channel.
config-view-announcements = Update notices
config-view-announcements-configured = { $channel }
config-view-announcements-detected = { $channel } (found by its name; set one with `/config announcements-channel`)
config-view-announcements-log = { $channel } (the modlog channel; set one with `/config announcements-channel`)
config-view-announcements-none = Not posted: no announcements or modlog channel

## /config weekly-report (0.5.0)
cmd-config-weekly-report-desc = Turn the Monday report in the log channel on or off
cmd-config-weekly-report-opt-enabled-desc = True: post the weekly report. False: don't.
config-weekly-report-on = The weekly report is on. It is posted in the log channel on Mondays at 09:00 UTC.
config-weekly-report-off = The weekly report is off.
config-weekly-report-needs-log = Nothing is posted until the server has a log channel (`/config log-channel`) and a log level of 1 or higher (`/config log-level`).
config-view-weekly-report = Weekly report
config-view-weekly-report-on = On: posted in the log channel on Mondays at 09:00 UTC
config-view-weekly-report-off = Off
config-view-weekly-report-needs-log = On, but not posted: it needs a log channel and a log level of 1 or higher

## /config log-everything (0.5.0)
cmd-config-log-everything-desc = Log every message and event in the log channel (a lot of data)
cmd-config-log-everything-opt-enabled-desc = True: log everything. False: back to the log level.
config-log-everything-on = Log everything is on: PolarBot now posts every event, as at log level 10, whatever the log level is, and more (see below).
config-log-everything-off = Log everything is off. The log level decides again what is posted.
config-log-everything-warning = **Warning.** This posts a very large number of messages in the log channel, and **copies every member's messages** (full text, attachment names, sizes and links, embeds, stickers and polls), edits, PolarBot's own messages and actions, and the name and ids of every other Discord event, into that channel. Make sure only staff can read it, and say so in your server's privacy notice. Mentions never ping anyone. If posts pile up, the oldest are dropped.
config-log-everything-needs-log = Nothing is posted until the server has a log channel (`/config log-channel`).
config-view-log-everything = Log everything
config-view-log-everything-on = On: log level 10 plus full messages, PolarBot's own actions and every other event
config-view-log-everything-off = Off
config-view-log-everything-needs-log = On, but not posted: it needs a log channel
