# polarmanager: tuning settings

Every key is optional; a missing key uses the default (the recommended value). Values outside the range stop startup.
Settings marked **security** have a range that is a safety bound, not just a sanity check.

## `[retention]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `days` **security** | 180 | 180..3650 | days | Moderation history and the audit log are kept this long. |

## `[backup]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `keep` | 5 | 1..100 | backups | Backups kept per target (`polarmanager backup`; the daily timer deletes older ones). |
| `reserve_gb` | 0 | 0..100000 | GB | Disk space that must stay free after a backup; 0 = the bigger of 10 % of the disk and 5 GB. A backup that would not leave it is skipped. (Also `[backup] dir`: where archives are kept, a path; chosen at install.) |
| `max_total` | 25 | 1..90 | % of the disk | All archives together may use this much of their disk; the oldest go first, the newest of each target stays. |

## `[events]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `days` | 7 | 1..3650 | days | Connections, requests and game events in the event log (`polarmanager log`) are kept this long; admin actions keep `[retention] days`; debug entries 24 hours at most. |
| `chat` | 0 | 0..1 | 0 or 1 | Also record chat messages in the event log (`polarmanager log`). Off by default: chat is personal data. |
| `chat_days` | 30 | 1..3650 | days | Recorded chat lines (`[events] chat`) are deleted after this long. |

## `[links]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `code_ttl_secs` **security** | 300 | 60..300 | seconds | A link code is valid this long. |
| `fails_per_user` **security** | 5 | 1..5 | failures | Wrong link codes per Discord user within the window before refusal. |
| `fail_window_secs` **security** | 600 | 600..86400 | seconds | Window for counting wrong link codes. |

## `[limits]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `hello_timeout_secs` | 10 | 2..60 | seconds | A WebSocket client must authenticate within this long. |
| `auth_fail_delay_ms` **security** | 250 | 250..5000 | milliseconds | Pause before answering a failed authentication. |
| `max_bad_frames` **security** | 20 | 1..20 | frames | Malformed frames tolerated before a client is dropped. |
| `session_buffer` | 256 | 16..4096 | messages | Outbound buffer per WebSocket client; a client this far behind loses messages. |
| `queue_cap` | 256 | 16..4096 | commands | Queued commands per PolarScript client (oldest dropped first). |
| `queue_idle_secs` | 300 | 30..86400 | seconds | A PolarScript client that has not polled for this long is considered gone. |
| `max_query_bytes` **security** | 8192 | 1024..8192 | bytes | Longest Stormworks shim query string. |
| `max_events` **security** | 32 | 1..32 | events | Most events in one Stormworks shim batch. |
| `max_reply_lines` | 32 | 1..256 | lines | Most commands in one Stormworks shim poll reply. |
| `journal_concurrency` | 3 | 1..16 | processes | Most `journalctl` processes running at once for log tails. |

## `[scan]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `max_list_bytes` | 67108864 | 1048576..1073741824 | bytes | Largest threat-list file read. |

