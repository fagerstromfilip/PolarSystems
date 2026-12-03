## visibility.ftl: owned by its phase 3 task (see the phase 3 plan, "Task 0 output: ownership").
# Track V: command visibility, `/perms authorize` and the OAuth callback pages.

cmd-perms-authorize-desc = Let PolarBot show each role only the commands it can use

visibility-authorize = Open this link within 10 minutes and approve it, so PolarBot can show each role only the commands its level allows: { $url }
    Only you can see this link. Don't share it.
visibility-not-configured = Command visibility isn't set up on this bot, so commands stay hidden from everyone but administrators.
visibility-hint-authorize = Tip: run `/perms authorize` once, so each role sees the commands it can use.
visibility-reauthorize = PolarBot's permission to update command visibility was revoked or has expired. Run `/perms authorize` again to keep role visibility up to date.

visibility-web-success-title = PolarBot is authorized
visibility-web-success-body = Command visibility will be updated in a few seconds. You can close this page.
visibility-web-bad-link-title = This link is invalid or has expired
visibility-web-bad-link-body = Run /perms authorize in your server again to get a new link.
visibility-web-cancelled-title = Authorization cancelled
visibility-web-cancelled-body = Nothing was changed. Run /perms authorize again if you change your mind.
visibility-web-missing-scope-title = Permission missing
visibility-web-missing-scope-body = PolarBot needs permission to update command permissions. Run /perms authorize again and approve it.
visibility-web-failed-title = Something went wrong
visibility-web-failed-body = Please run /perms authorize again in a few minutes.
visibility-web-unavailable-title = Not available
visibility-web-unavailable-body = Command visibility isn't set up on this bot.
