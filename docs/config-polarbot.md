# PolarBot: tuning settings

Every key is optional; a missing key uses the default (the recommended value). Values outside the range stop startup.
Settings marked **security** have a range that is a safety bound, not just a sanity check.

## `[runtime]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `max_concurrent_interactions` | 64 | 4..512 | handlers | Most interaction handlers running at once. |
| `max_concurrent_scans` | 64 | 4..512 | scans | Most scans running at once (their own pool, so a raid cannot starve slash commands). |
| `autocomplete_timeout_ms` | 2500 | 500..2500 | milliseconds | Autocomplete answers later than this are dropped (Discord allows 3 s). |
| `raw_event_wait_ms` | 2000 | 100..5000 | milliseconds | How long a parsed message waits for its raw gateway payload before it is scanned without it. |
| `shutdown_timeout_secs` | 10 | 1..10 | seconds | Budget for the whole shutdown cleanup (systemd's TimeoutStopSec is 15 s). |

## `[gif]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `max_input_bytes` | 8388608 | 1048576..26214400 | bytes | Largest image downloaded for /gif. |
| `workers` | 2 | 1..8 | conversions | GIFs made at once; more wait, then get "busy". |
| `queue_wait_secs` | 20 | 1..120 | seconds | How long a GIF request waits for a free worker. |
| `work_timeout_secs` | 45 | 5..300 | seconds | Longest a single conversion may take. |
| `download_timeout_secs` | 15 | 2..60 | seconds | Longest an image download may take. |
| `cooldown_secs` **security** | 5 | 5..300 | seconds | Minimum time between two GIFs of one user. |
| `steal_scan` | 50 | 5..100 | messages | Recent messages /steal looks through. |

## `[check]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `per_window` **security** | 5 | 1..5 | uses | Uses of /check per user per window. |
| `window_secs` **security** | 60 | 60..3600 | seconds | Window for the /check limit. |

## `[lookup]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `high_punishments` | 3 | 1..50 | punishments | Punishments in 180 days from which /lookup rates a user High. |
| `new_account_days` | 7 | 1..90 | days | Accounts younger than this are rated Elevated. |
| `recent_join_hours` | 24 | 1..168 | hours | A join within this long counts as recent... |
| `young_account_days` | 30 | 1..365 | days | ...when the account is also younger than this. |

## `[game]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `status_refresh_secs` | 20 | 15..300 | seconds | How often a game's #status embed is refreshed while it changes (Discord rate-limits edits). |

## `[ocr]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `concurrency` | 1 | 1..4 | images | Images read at once (download, decode, tesseract). |
| `max_waiting` | 4 | 0..32 | images | Images allowed to wait for a free slot; more get "busy". |
| `queue_wait_secs` | 20 | 1..120 | seconds | How long an image waits for a free slot. |
| `timeout_secs` | 10 | 2..60 | seconds | Longest a tesseract run may take. |
| `max_images` | 3 | 1..10 | images | Most images of one message that are read. |

