# en/errors.ftl

## Permission levels (raw ids "user", "mod", "admin", "owner" are passed as $required)
level-user = User
level-mod = Moderator
level-admin = Admin
level-owner = Owner

## Moderation errors
err-insufficient-level = You need the { $required ->
        [mod] { level-mod }
        [admin] { level-admin }
        [owner] { level-owner }
       *[user] { level-user }
    } level or higher to do this.
err-self-target = You can't use this on yourself.
err-target-owner = You can't use this on the server owner.
err-target-bot = You can't use this on me.
err-target-outranks-you = That member's highest role is equal to or above yours.
err-target-outranks-bot = That member's highest role is equal to or above mine, so I can't act on them.
err-bot-missing-permission = I don't have permission to do that. Check my role and its permissions.
err-target-not-member = That user isn't a member of this server.
err-unknown-user = That user doesn't exist.
err-invalid-duration = Invalid duration. Use e.g. 10m, 1h30m or 2d (units: s, m, h, d, w).
err-duration-too-long = The duration can be at most { $max_days } days.
err-purge-bot-permissions = I need to see this channel and have the Manage Messages and Read Message History permissions in it to purge. Check my role and the channel's permissions.
err-slowmode-bot-permissions = I need to see that channel and have the { $permission } permission in it. Check my role and the channel's permissions.
err-slowmode-unsupported = That kind of channel has no slowmode (announcement channels don't).
err-lock-bot-permissions = I need the View Channel, Manage Channels and Manage Roles permissions in that channel to lock or unlock it. Check my role and the channel's permissions.
err-lock-channel-unsupported = I can only lock text, announcement, forum and media channels that you and I can see.
err-lock-server-and-channel = Pick either a channel or server:True, not both.
err-slowmode-range = The slowmode can be 0 to { $max } seconds.
err-raid-settings-range = Joins can be 3 to 100 and the window 10 to 600 seconds.
err-note-empty = A note can't be empty.
err-note-too-long = A note can be at most { $max } characters.
err-note-not-found = There is no note with that id in this server.
err-role-missing = That role doesn't exist in this server.
err-role-everyone = The @everyone role can't be used for this.
err-role-managed = That role belongs to a bot or integration, so it can't be given to members.
err-role-dangerous = That role has a powerful permission (Administrator, Manage Server, Manage Roles, Manage Channels, Ban Members, Kick Members, Timeout Members, Manage Messages, Mention Everyone, Manage Threads, Manage Webhooks, View Audit Log, Manage Nicknames, Move, Mute or Deafen Members, Manage Expressions or Manage Events), so PolarBot won't hand it out automatically.
err-role-above-bot = PolarBot can't hand out that role: it is not below PolarBot's own highest role. Move PolarBot's role above it in Server Settings, Roles.
err-role-above-you = You can only hand out roles that are below your own highest role (the server owner can hand out any).
err-role-bot-cannot-manage = PolarBot needs the Manage Roles permission to hand out roles.
err-welcome-channel-no-access = PolarBot can't post in that channel. It needs View Channel, Send Messages and Embed Links there.
err-welcome-message-length = The welcome message must be 1 to 1000 characters.
err-welcome-message-missing = Set a welcome message before turning the welcome message on.
err-rolemenu-channel-no-access = PolarBot can't post in that channel. It needs View Channel, Send Messages and Embed Links there.
err-rolemenu-text = The title must be 1 to 256 characters and the description at most 2000.
err-rolemenu-bad-message = Give the menu's message as its id or its link.
err-rolemenu-not-found = There is no role menu on that message in this server. Use the id or link of a message made by `/rolemenu create`.
err-rolemenu-full = A menu holds at most 25 roles.
err-rolemenu-role-not-in-menu = That role isn't in this menu.
err-rolemenu-bad-emoji = That isn't an emoji PolarBot can use. Use a normal emoji or a custom emoji.
err-rolemenu-message-gone = The menu's message no longer exists, so the menu was deleted. Make a new one with `/rolemenu create`.
err-rolemenu-invalid = This menu isn't valid any more.
err-rolemenu-wrong-guild = This menu belongs to another server.
err-ticket-channel-no-access = PolarBot can't use that channel. It must be a text channel that PolarBot can see.
err-ticket-bot-permissions = PolarBot is missing permissions in that channel: { $missing }.
err-ticket-invalid = This ticket panel isn't valid any more.
err-ticket-wrong-guild = This panel belongs to another server.
err-ticket-already-open = You already have an open ticket: { $link }
err-ticket-not-ticket = This isn't a ticket. Run the command inside the ticket's thread.
err-ticket-already-closed = This ticket is already closed.
err-ticket-close-denied = Only the person who opened the ticket or a moderator can close it.
err-ticket-reason-length = The reason can be at most 200 characters.
err-ticket-thread-unavailable = PolarBot can't reach that ticket thread (it may be archived).
err-internal = Something went wrong. Please try again later.
