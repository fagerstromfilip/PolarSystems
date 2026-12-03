package net.polarsystems.manager.config

import net.polarsystems.db.Setting
import net.polarsystems.db.Tunables

/** PolarManager's tunable numbers. Defaults are the recommended values; `floor` ones have a range that cannot weaken the control. */
val MANAGER_TUNING = Tunables(
    listOf(
        Setting("retention", "days", 180, 180, 3650, "days", "Moderation history and the audit log are kept this long.", true),
        Setting("backup", "keep", 5, 1, 100, "backups", "Backups kept per target (`polarmanager backup`; the daily timer deletes older ones)."),
        Setting("events", "days", 7, 1, 3650, "days", "Connections, requests and game events in the event log (`polarmanager log`) are kept this long; admin actions keep `[retention] days`; debug entries 24 hours at most."),
        Setting("backup", "reserve_gb", 0, 0, 100000, "GB", "Disk space that must stay free after a backup; 0 = the bigger of 10 % of the disk and 5 GB. A backup that would not leave it is skipped. (Also `[backup] dir`: where archives are kept, a path; chosen at install.)"),
        Setting("backup", "max_total", 25, 1, 90, "% of the disk", "All archives together may use this much of their disk; the oldest go first, the newest of each target stays."),
        Setting("events", "chat", 0, 0, 1, "0 or 1", "Also record chat messages in the event log (`polarmanager log`). Off by default: chat is personal data."),
        Setting("events", "chat_days", 30, 1, 3650, "days", "Recorded chat lines (`[events] chat`) are deleted after this long."),
        Setting("links", "code_ttl_secs", 300, 60, 300, "seconds", "A link code is valid this long.", true),
        Setting("links", "fails_per_user", 5, 1, 5, "failures", "Wrong link codes per Discord user within the window before refusal.", true),
        Setting("links", "fail_window_secs", 600, 600, 86400, "seconds", "Window for counting wrong link codes.", true),
        Setting("limits", "hello_timeout_secs", 10, 2, 60, "seconds", "A WebSocket client must authenticate within this long."),
        Setting("limits", "auth_fail_delay_ms", 250, 250, 5000, "milliseconds", "Pause before answering a failed authentication.", true),
        Setting("limits", "max_bad_frames", 20, 1, 20, "frames", "Malformed frames tolerated before a client is dropped.", true),
        Setting("limits", "session_buffer", 256, 16, 4096, "messages", "Outbound buffer per WebSocket client; a client this far behind loses messages."),
        Setting("limits", "queue_cap", 256, 16, 4096, "commands", "Queued commands per PolarScript client (oldest dropped first)."),
        Setting("limits", "queue_idle_secs", 300, 30, 86400, "seconds", "A PolarScript client that has not polled for this long is considered gone."),
        Setting("limits", "max_query_bytes", 8192, 1024, 8192, "bytes", "Longest Stormworks shim query string.", true),
        Setting("limits", "max_events", 32, 1, 32, "events", "Most events in one Stormworks shim batch.", true),
        Setting("limits", "max_reply_lines", 32, 1, 256, "lines", "Most commands in one Stormworks shim poll reply."),
        Setting("limits", "journal_concurrency", 3, 1, 16, "processes", "Most `journalctl` processes running at once for log tails."),
        Setting("scan", "max_list_bytes", 67108864, 1048576, 1073741824, "bytes", "Largest threat-list file read."),
    ),
) { throw ConfigException("invalid config: $it") }

/** Sections already read by hand in [Config]: their tunable keys join the known keys instead of a table of their own. */
internal val SHARED_SECTIONS = setOf("scan")
