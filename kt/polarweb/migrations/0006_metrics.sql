-- Anonymous usage aggregates: one row per hour, host, route TEMPLATE and status. Counters only; there is no column for an
-- IP, account, cookie, query, raw path or user agent, so there is nothing to look up about a person. Pruned after 90 days.
CREATE TABLE metrics_hourly (
    hour INTEGER NOT NULL, -- hours since the Unix epoch
    host_kind TEXT NOT NULL CHECK (host_kind IN ('account', 'dash', 'docs')),
    route TEXT NOT NULL, -- the matched route template such as `/security/totp/confirm`, or `-`
    status INTEGER NOT NULL,
    count INTEGER NOT NULL,
    total_ms INTEGER NOT NULL,
    max_ms INTEGER NOT NULL,
    PRIMARY KEY (hour, host_kind, route, status)
) STRICT;

-- 500s by exception class name (never the message).
CREATE TABLE metrics_errors_hourly (
    hour INTEGER NOT NULL,
    host_kind TEXT NOT NULL CHECK (host_kind IN ('account', 'dash', 'docs')),
    error_class TEXT NOT NULL,
    count INTEGER NOT NULL,
    PRIMARY KEY (hour, host_kind, error_class)
) STRICT;
