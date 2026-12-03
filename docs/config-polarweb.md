# polarweb: tuning settings

Every key is optional; a missing key uses the default (the recommended value). Values outside the range stop startup.
Settings marked **security** have a range that is a safety bound, not just a sanity check.

## `[sessions]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `idle_hours` **security** | 12 | 1..12 | hours | A sign-in with no activity this long ends. |
| `total_days` **security** | 30 | 1..30 | days | A sign-in ends this long after it started, active or not. |
| `step_up_minutes` **security** | 10 | 1..10 | minutes | How long a fresh second-factor check unlocks sensitive actions. |
| `handoff_secs` **security** | 60 | 10..60 | seconds | Lifetime of the account-to-dashboard sign-in handoff. |

## `[signin]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `email_code_minutes` **security** | 15 | 5..15 | minutes | Lifetime of an emailed code. |
| `untrusted_free_fails` **security** | 5 | 1..5 | failures | Failures from an unknown device before backoff starts. |
| `device_free_fails` **security** | 10 | 3..10 | failures | Failures on a trusted device before it is locked. |
| `device_lock_minutes` **security** | 15 | 15..1440 | minutes | How long a trusted device stays locked. |
| `max_devices` **security** | 20 | 1..20 | devices | Trusted devices kept per account (oldest use goes first). |
| `device_days` **security** | 400 | 7..400 | days | A trusted device unused this long is forgotten. |
| `lock_mail_minutes` | 60 | 10..1440 | minutes | At most one lockout email per account in this time. |

## `[password]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `min_length` **security** | 12 | 12..128 | characters | Shortest accepted password (Unicode code points). |
| `pwned_timeout_secs` | 2 | 1..10 | seconds | Wait for the breached-password lookup before using the local list. |

## `[retention]`

| Key | Default | Range | Unit | Meaning |
|---|---|---|---|---|
| `unverified_days` | 7 | 1..30 | days | Unverified accounts are deleted after this long. |
| `signin_days` | 30 | 7..365 | days | Ended sign-ins are removed after this long. |
| `audit_days` **security** | 365 | 365..3650 | days | Audit-log entries are pruned after this long. |
| `metrics_days` | 90 | 1..365 | days | Hourly metrics are pruned after this long. |

