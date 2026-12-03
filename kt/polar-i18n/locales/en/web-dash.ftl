## web-dash.ftl: the dashboard (PolarBot settings, game servers, owner pages).

web-dash-title = Dashboard

web-dash-home-title = Your Discord servers
web-dash-home-text = These are the Discord servers where you are an admin or the owner.
web-dash-home-none = You are not an admin on any Discord server that has PolarBot. Ask a server owner to give you the Admin level with the /perms command.

web-dash-link-title = Link your Discord account
web-dash-link-text = To change settings for your Discord servers, link your Discord account first. We ask Discord only for your Discord ID.
web-dash-link-button = Link your Discord account

web-dash-strong-title = A passkey or authenticator app is needed
web-dash-strong-text = Admin pages need a passkey or authenticator app. Your account has neither yet.
web-dash-strong-link = Set up a passkey or authenticator app

web-dash-unavailable-title = PolarBot is not reachable
web-dash-unavailable-text = Can't reach PolarBot right now. Nothing was changed. Try again in a minute.

web-dash-server-title = Discord server settings
web-dash-server-intro = Your level on this Discord server is { $level }. Settings that need a higher level are shown but cannot be changed.
web-dash-back-to-servers = Back to your Discord servers
web-dash-back-to-settings = Back to the settings
web-dash-save = Save changes
web-dash-nothing = Nothing to save. No setting was changed.
web-dash-saved = Saved.
web-dash-saved-logged = Saved. The change is posted in your log channel.
web-dash-not-saved = Nothing was saved. Fix the marked settings and try again.

web-dash-err-number = Enter a whole number in the allowed range.
web-dash-err-choice = Choose one of the listed values.
web-dash-err-id = Enter the numeric ID, or leave it empty to turn the setting off.

web-dash-needs-level = You need the { $level } level on this Discord server to change this.
web-dash-read-only = This setting can only be changed with PolarBot's commands.
web-dash-col-role = Role ID
web-dash-col-level = Level

web-dash-level-1 = User
web-dash-level-2 = Moderator
web-dash-level-3 = Admin
web-dash-level-4 = Owner

## Groups
web-dash-group-config = Logging
web-dash-group-perms = Permissions
web-dash-group-scanner = Scanner
web-dash-group-welcome = Welcome message
web-dash-group-raid = Raid protection
web-dash-group-rolemenus = Role menus

## Settings: one label and one help line per key of PolarBot's registry. The key's dot becomes a dash.
web-dash-setting-config-log-channel = Log channel
web-dash-setting-config-log-channel-help = The channel ID where PolarBot posts its log. Empty turns the log off.
web-dash-setting-config-log-level = Log level
web-dash-setting-config-log-level-help = How much PolarBot logs. Higher numbers log more.
web-dash-setting-config-announcements-channel = Announcements channel
web-dash-setting-config-announcements-channel-help = The channel ID for PolarBot announcements. Empty turns them off.
web-dash-setting-config-weekly-report = Weekly report
web-dash-setting-config-weekly-report-help = Post a weekly summary in the log channel.
web-dash-setting-config-log-everything = Log everything
web-dash-setting-config-log-everything-help = Log every event, not only the important ones.
web-dash-setting-perms-role-levels = Role levels
web-dash-setting-perms-role-levels-help = Which role has which PolarBot level.
web-dash-setting-scanner-enabled = Scanner on
web-dash-setting-scanner-enabled-help = Scan messages for scams, threats and unsafe links.
web-dash-setting-scanner-actions-enabled = Scanner actions on
web-dash-setting-scanner-actions-enabled-help = Let the scanner delete messages and punish, not only log.
web-dash-setting-scanner-threshold-log = Log threshold
web-dash-setting-scanner-threshold-log-help = The score at which a message is logged.
web-dash-setting-scanner-threshold-delete = Delete threshold
web-dash-setting-scanner-threshold-delete-help = The score at which a message is deleted. It must not be below the log threshold.
web-dash-setting-scanner-threshold-punish = Punish threshold
web-dash-setting-scanner-threshold-punish-help = The score at which the sender is punished. It must not be below the delete threshold.
web-dash-setting-scanner-punish-action = Punishment
web-dash-setting-scanner-punish-action-help = What happens to a sender over the punish threshold.
web-dash-setting-scanner-punish-timeout-secs = Timeout length in seconds
web-dash-setting-scanner-punish-timeout-secs-help = How long a timeout lasts, when the punishment is a timeout.
web-dash-setting-scanner-hacked-action = Hacked account action
web-dash-setting-scanner-hacked-action-help = What happens to an account that looks hacked.
web-dash-setting-scanner-mod-role = Moderator role
web-dash-setting-scanner-mod-role-help = The role ID that gets scanner alerts. Empty turns it off.
web-dash-setting-scanner-allow-invites = Allow invites
web-dash-setting-scanner-allow-invites-help = Do not flag Discord invite links.
web-dash-setting-scanner-channel-mode = Channel mode
web-dash-setting-scanner-channel-mode-help = Which channels the scanner covers.
web-dash-setting-scanner-nsfw-links = Adult links
web-dash-setting-scanner-nsfw-links-help = What happens to messages with adult links.
web-dash-setting-scanner-channel-rules = Channel rules
web-dash-setting-scanner-exempt-roles = Exempt roles
web-dash-setting-scanner-allow-domains = Allowed domains
web-dash-setting-scanner-block-domains = Blocked domains
web-dash-setting-scanner-phrases = Custom phrases
web-dash-setting-welcome-channel = Welcome channel
web-dash-setting-welcome-channel-help = The channel ID where the welcome message is posted.
web-dash-setting-welcome-message = Welcome message
web-dash-setting-welcome-message-help = The text posted for each new member, 1 to 1000 characters.
web-dash-setting-welcome-enabled = Welcome message on
web-dash-setting-welcome-enabled-help = Needs a welcome channel and a message.
web-dash-setting-welcome-autorole = Role for new members
web-dash-setting-raid-joins = Joins that count as a raid
web-dash-setting-raid-joins-help = How many joins inside the time window start raid protection.
web-dash-setting-raid-window-secs = Time window in seconds
web-dash-setting-raid-window-secs-help = The time in which those joins are counted.
web-dash-setting-raid-auto-lock = Lock automatically
web-dash-setting-raid-auto-lock-help = Lock the Discord server when a raid is detected.
web-dash-setting-rolemenus = Role menus

web-dash-none = None

## Choices of the settings that offer a list. The raw value is shown for any not listed.
web-dash-setting-scanner-punish-action-opt-none = Nothing
web-dash-setting-scanner-punish-action-opt-timeout = Time out the sender
web-dash-setting-scanner-punish-action-opt-kick = Kick the sender
web-dash-setting-scanner-punish-action-opt-ban = Ban the sender
web-dash-setting-scanner-hacked-action-opt-none = Nothing
web-dash-setting-scanner-hacked-action-opt-delete = Delete the message
web-dash-setting-scanner-hacked-action-opt-delete_timeout = Delete the message and time out the sender
web-dash-setting-scanner-channel-mode-opt-all = All channels
web-dash-setting-scanner-channel-mode-opt-selected = Selected channels only
web-dash-setting-scanner-nsfw-links-opt-ignore = Ignore them
web-dash-setting-scanner-nsfw-links-opt-log = Log them
web-dash-setting-scanner-nsfw-links-opt-delete = Delete the message
web-dash-setting-scanner-nsfw-links-opt-delete_timeout = Delete the message and time out the sender

## Game servers
web-dash-games-title = Game servers
web-dash-games-text = These are the game servers you can manage.
web-dash-games-none = There are no game servers to show.
web-dash-games-open = Open
web-dash-games-unavailable-title = The game-server manager is not reachable
web-dash-games-unavailable-text = Can't reach the game-server manager right now. Nothing was changed.
web-dash-games-detail-title = Game server { $id }
web-dash-games-state = State: { $state }
web-dash-games-players = Players: { $count }
web-dash-games-players-max = Players: { $count } of { $max }
web-dash-games-state-running = running
web-dash-games-state-starting = starting
web-dash-games-state-stopping = stopping
web-dash-games-state-stopped = stopped
web-dash-games-state-failed = failed
web-dash-games-state-unknown = unknown
web-dash-games-start = Start
web-dash-games-stop = Stop
web-dash-games-restart = Restart
web-dash-games-control-off = Starting and stopping is turned off on the testing site.
web-dash-games-control-help = Starting, stopping and restarting ask for your passkey or authenticator app again.
web-dash-games-refresh = Refresh
web-dash-games-log-title = Latest log lines
web-dash-games-log-empty = The log has no lines yet.
web-dash-games-done-start = Start requested. Refresh to see the new state.
web-dash-games-done-stop = Stop requested. Refresh to see the new state.
web-dash-games-done-restart = Restart requested. Refresh to see the new state.
web-dash-games-done-failed = The game server did not do that. Check the log below.
web-dash-games-back = Back to the game servers
web-dash-games-done-timeout = No answer in time. The action may still complete — check the status.

# Owner pages.
web-dash-owner-accounts-title = Accounts
web-dash-owner-accounts-label = Accounts
web-dash-owner-col-email = Email
web-dash-owner-col-created = Created
web-dash-owner-col-verified = Verified
web-dash-owner-col-factors = Sign-in methods
web-dash-owner-col-roles = Roles
web-dash-owner-yes = yes
web-dash-owner-no = no
web-dash-owner-none = none
web-dash-owner-factor-passkey = passkey
web-dash-owner-factor-totp = authenticator app
web-dash-owner-factor-recovery = recovery codes
web-dash-owner-role-owner = owner
# Args: $game.
web-dash-owner-role-game = game admin ({ $game })
web-dash-owner-role-all = game admin (all games)
web-dash-owner-older = Older accounts
web-dash-owner-audit-link = Audit log
web-dash-owner-accounts-link = Accounts
web-dash-owner-roles-title = Game-admin role
web-dash-owner-roles-text = Give or take away the game-admin role. Giving it needs an account with a passkey or authenticator app. Leave the game empty for all games.
web-dash-owner-field-email = Account email
web-dash-owner-field-game = Game (optional)
web-dash-owner-grant = Give the role
web-dash-owner-revoke = Take the role away
web-dash-owner-done-grant = The role was given.
web-dash-owner-done-revoke = The role was taken away.
web-dash-owner-err-account = There is no such account.
web-dash-owner-err-game = That is not a valid game ID.
web-dash-owner-err-factor = That account needs a passkey or authenticator app first.
web-dash-owner-err-already = That account already has this role.
web-dash-owner-err-not-granted = That account does not have this role.
web-dash-owner-audit-title = Audit log
web-dash-owner-audit-label = Audit log
web-dash-owner-audit-verify = Verify chain
web-dash-owner-audit-ok = The audit chain is intact.
# Args: $seq.
web-dash-owner-audit-bad = The audit chain is broken at entry { $seq }.
web-dash-owner-audit-col-seq = No.
web-dash-owner-audit-col-when = When
web-dash-owner-audit-col-what = What
web-dash-owner-audit-col-result = Result
web-dash-owner-audit-col-who = Account
web-dash-owner-audit-col-target = Detail
web-dash-owner-audit-col-ip = IP
web-dash-owner-audit-col-device = Device
web-dash-owner-audit-empty = The audit log is empty.

# Documentation search.
web-dash-search-title = Search the documentation
web-dash-search-label = Search
web-dash-search-submit = Search
web-dash-search-empty = Type a word to search for.
# Args: $query.
web-dash-search-none = Nothing found for "{ $query }".
# Args: $count, $query.
web-dash-search-count = { $count } results for "{ $query }"

# home
web-dash-home-advanced = Advanced

# metrics
web-dash-owner-metrics-link = Usage
web-dash-owner-metrics-title = Usage
web-dash-owner-metrics-text = Anonymous counts per route: no one is identified and nothing about what a person did is kept. Numbers are rounded down to the millisecond, and rows are deleted after 90 days.
web-dash-owner-metrics-window-24 = Last 24 hours
web-dash-owner-metrics-window-168 = Last 7 days
web-dash-owner-metrics-errors-24 = Server errors, last 24 hours
web-dash-owner-metrics-errors-168 = Server errors, last 7 days
web-dash-owner-metrics-empty = Nothing counted yet.
web-dash-owner-metrics-none = No server errors.
web-dash-owner-metrics-col-host = Site
web-dash-owner-metrics-col-route = Route
web-dash-owner-metrics-col-count = Requests
web-dash-owner-metrics-col-client = Refused (4xx)
web-dash-owner-metrics-col-server = Failed (5xx)
web-dash-owner-metrics-col-avg = Average time
web-dash-owner-metrics-col-max = Slowest
web-dash-owner-metrics-col-class = Error class
