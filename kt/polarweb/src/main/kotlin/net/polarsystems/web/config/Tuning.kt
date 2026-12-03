package net.polarsystems.web.config

import net.polarsystems.db.Setting
import net.polarsystems.db.Tunables

/** polarweb's tunable numbers. Defaults are the recommended values; `floor` ones have a range that cannot weaken the control. */
val WEB_TUNING = Tunables(
    listOf(
        Setting("sessions", "idle_hours", 12, 1, 12, "hours", "A sign-in with no activity this long ends.", true),
        Setting("sessions", "total_days", 30, 1, 30, "days", "A sign-in ends this long after it started, active or not.", true),
        Setting("sessions", "step_up_minutes", 10, 1, 10, "minutes", "How long a fresh second-factor check unlocks sensitive actions.", true),
        Setting("sessions", "handoff_secs", 60, 10, 60, "seconds", "Lifetime of the account-to-dashboard sign-in handoff.", true),
        Setting("signin", "email_code_minutes", 15, 5, 15, "minutes", "Lifetime of an emailed code.", true),
        Setting("signin", "untrusted_free_fails", 5, 1, 5, "failures", "Failures from an unknown device before backoff starts.", true),
        Setting("signin", "device_free_fails", 10, 3, 10, "failures", "Failures on a trusted device before it is locked.", true),
        Setting("signin", "device_lock_minutes", 15, 15, 1440, "minutes", "How long a trusted device stays locked.", true),
        Setting("signin", "max_devices", 20, 1, 20, "devices", "Trusted devices kept per account (oldest use goes first).", true),
        Setting("signin", "device_days", 400, 7, 400, "days", "A trusted device unused this long is forgotten.", true),
        Setting("signin", "lock_mail_minutes", 60, 10, 1440, "minutes", "At most one lockout email per account in this time."),
        Setting("password", "min_length", 12, 12, 128, "characters", "Shortest accepted password (Unicode code points).", true),
        Setting("password", "pwned_timeout_secs", 2, 1, 10, "seconds", "Wait for the breached-password lookup before using the local list."),
        Setting("retention", "unverified_days", 7, 1, 30, "days", "Unverified accounts are deleted after this long."),
        Setting("retention", "signin_days", 30, 7, 365, "days", "Ended sign-ins are removed after this long."),
        Setting("retention", "audit_days", 365, 365, 3650, "days", "Audit-log entries are pruned after this long.", true),
        Setting("retention", "metrics_days", 90, 1, 365, "days", "Hourly metrics are pruned after this long."),
    ),
) { throw ConfigException("invalid config: $it") }
