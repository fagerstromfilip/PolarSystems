## scan-content.ftl: owned by its phase 3 task (see the phase 3 plan, "Task 0 output: ownership").

## Scanner reasons from polar-scan/src/content.rs
scan-reason-scam-phrase = Scam phrase: "{ $phrase }"
scan-reason-invite = Discord server invite (invites are not allowed here)
scan-reason-mass-mention = { $count } user or role mentions
scan-reason-everyone = Tried to mention @everyone or @here
scan-reason-new-account = New account: created { $hours } h ago
scan-reason-recently-joined = Joined the server { $minutes } min ago
scan-reason-prior-punishments = Punishment history: { $count } in this server in the last 180 days

## Attachment reasons from polar-scan/src/attachments.rs (dry-run analysis only)
scan-reason-attachment-executable = Program or installer attachment (.{ $extension })
scan-reason-attachment-script = Script attachment that runs when opened (.{ $extension })
scan-reason-attachment-double-extension = Double extension: looks like .{ $shown } but is .{ $extension }
scan-reason-attachment-type-mismatch = File type mismatch: named .{ $extension } but sent as { $type }

## Critical phrases and the "move off Discord" funnel (0.3.1)
scan-reason-critical-phrase = Critical scam phrase: "{ $phrase }"
scan-reason-funnel-off-platform = Asks to move the chat to another app (Snapchat, Telegram, WhatsApp, …)
scan-reason-funnel-alt-shy = Claims to write from an "alt account" out of shyness
scan-reason-funnel-personal-account = Asks you to message their "personal" or "main" account
scan-reason-funnel-cold-opener = Cold-contact opener ("saw you were online", "hope I'm not bothering you")
scan-reason-funnel-combo = { $count } steps of a move-off-Discord pattern together
scan-reason-profile-link = Link to a Discord user profile

## The server's own phrases (0.5.0, /scanner phrase)
scan-reason-custom-phrase = Server phrase: "{ $phrase }"
