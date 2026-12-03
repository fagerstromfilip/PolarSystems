## privacy.ftl: owned by Task P (/privacy), including its command descriptions.

cmd-privacy-desc = What PolarBot processes and stores about you
cmd-privacy-info-desc = Show what data PolarBot processes and stores
cmd-privacy-my-data-desc = Show the punishment history stored about you

# /privacy info. Args: $days (retention in days), $policy (privacy policy URL), $source (source code URL),
# $contact (data-protection contact e-mail).
privacy-info-body = **What PolarBot processes and stores**
    - **Messages** are analysed in memory to detect scams and spam, as is what you give `/check` (also images). It is not stored.
    - **Images for `/gif`** are turned into a GIF in memory and sent back; neither the image nor the caption is stored. `/steal` reads the channel's last 50 messages in memory to find the image.
    - **`/ping`** counts your pings of the last 10 minutes in memory and forgets them after that or on restart.
    - **Punishment history:** bans, kicks, timeouts and warnings in each server, tied to your Discord user ID. Each entry is deleted automatically after { $days } days.
    - **Moderator notes:** what moderators write about you with `/note`, tied to your Discord user ID and the moderator's, deleted automatically after { $days } days. Like the punishment history they are moderator records: ask the staff of that server to remove one sooner.
    - **Tickets:** your Discord user ID, the thread, when a ticket you opened was opened and closed, and the close reason. The conversation stays in Discord and is not stored. Deleted automatically { $days } days after closing.
    - **Command-visibility authorization:** `/perms authorize` stores your Discord user ID as the admin who authorized it, until it is revoked or PolarBot leaves the server.
    - **Training examples** for the scam filter are anonymized before they are saved (no names, IDs, invite codes or link paths) and deleted when they are exported.
    - **Logs** go to the server's own log channel; PolarBot does not store them. "Log everything" copies messages there.
    - **Server settings** (log channel, roles, scanner rules) are not personal data and are deleted when PolarBot leaves the server.
    Use `/privacy my-data` to see the punishment history, the moderator notes and the tickets stored about you.
    Privacy policy: { $policy }
    Data-protection contact: { $contact }
    Source code: { $source }

# /privacy my-data
privacy-my-data-empty = PolarBot has no punishment history, moderator notes or tickets stored about you.
# Args: $count (total rows stored about the caller).
privacy-my-data-title = Punishment history stored about you ({ $count })
# Args: $shown, $count.
privacy-my-data-more = Showing the latest { $shown } of { $count }.
# Args: $days.
privacy-my-data-footer = Each entry is deleted automatically after { $days } days. To have an entry removed sooner, contact the staff of that server.
privacy-my-data-no-reason = No reason given
# Args: $id (server ID, used when the server's name is not known).
privacy-my-data-unknown-guild = Server { $id }
# Notes moderators wrote about the caller. Args: $count (total notes stored about the caller).
privacy-my-notes-title = Moderator notes stored about you ({ $count })
# Args: $days.
privacy-my-notes-footer = Each note is deleted automatically after { $days } days. To have a note removed sooner, contact the staff of that server.
# Args: $count (notes the caller wrote as a moderator; only counted, never listed).
privacy-my-notes-authored = You wrote { $count } moderator notes yourself. They are kept until they expire.
# Tickets the caller opened. Args: $count (total).
privacy-my-tickets-title = Tickets stored about you ({ $count })
# Args: $days.
privacy-my-tickets-footer = A ticket is deleted automatically after { $days } days, counted from when it was closed. The conversation is not stored by PolarBot.
# Args: $opened (date), $guild.
privacy-my-tickets-open = { $opened } · { $guild } · open
# Args: $opened (date), $guild, $closed (date).
privacy-my-tickets-closed = { $opened } · { $guild } · closed { $closed }
# Args: $reason.
privacy-my-tickets-reason = Reason: { $reason }
privacy-kind-ban = Ban
privacy-kind-unban = Unban
privacy-kind-kick = Kick
privacy-kind-timeout = Timeout
privacy-kind-untimeout = Timeout removed
privacy-kind-warn = Warning
