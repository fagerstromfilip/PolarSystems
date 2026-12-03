-- PolarManager M1: identities, links, moderation history, link codes, ranks, audit log.
-- All times are unix seconds.

-- One person.
CREATE TABLE identities (
    id         INTEGER PRIMARY KEY,
    created_at INTEGER NOT NULL
);

-- A platform account and the person it belongs to. Unlinking deletes the row.
CREATE TABLE links (
    platform    TEXT    NOT NULL CHECK (platform IN ('discord', 'minecraft', 'steam')),
    account     TEXT    NOT NULL,
    identity_id INTEGER NOT NULL REFERENCES identities (id) ON DELETE CASCADE,
    name        TEXT,
    linked_at   INTEGER NOT NULL,
    PRIMARY KEY (platform, account)
);
CREATE INDEX links_identity ON links (identity_id);

-- Moderation history: one row per action, whatever side issued it (the case id is `id`).
-- `target_*` is the account the action named, so it keeps applying to that account even
-- after an unlink. Purged after 180 days unless still in force.
CREATE TABLE moderation (
    id               INTEGER PRIMARY KEY,
    identity_id      INTEGER REFERENCES identities (id) ON DELETE SET NULL,
    target_platform  TEXT    NOT NULL,
    target_account   TEXT    NOT NULL,
    action           TEXT    NOT NULL CHECK (action IN ('ban', 'tempban', 'kick', 'warn', 'mute')),
    reason           TEXT    NOT NULL,
    duration_secs    INTEGER,
    expires_at       INTEGER,
    issuer_name      TEXT    NOT NULL,
    issuer_platform  TEXT,
    issuer_account   TEXT,
    origin           TEXT    NOT NULL,
    client           TEXT    NOT NULL,
    game             TEXT,
    created_at       INTEGER NOT NULL,
    revoked_at       INTEGER
);
CREATE INDEX moderation_identity ON moderation (identity_id);
CREATE INDEX moderation_target ON moderation (target_platform, target_account);
CREATE INDEX moderation_created ON moderation (created_at);

-- Pending link codes: 6 digits, single use, 5 minutes. One per game account.
CREATE TABLE link_codes (
    code       TEXT    PRIMARY KEY,
    platform   TEXT    NOT NULL CHECK (platform IN ('minecraft', 'steam')),
    account    TEXT    NOT NULL,
    name       TEXT,
    game       TEXT    NOT NULL,
    client     TEXT    NOT NULL,
    expires_at INTEGER NOT NULL,
    UNIQUE (platform, account)
);

-- Discord ranks (mapped role names) of a person, from the bot's ranks_update.
CREATE TABLE ranks (
    identity_id INTEGER NOT NULL REFERENCES identities (id) ON DELETE CASCADE,
    rank        TEXT    NOT NULL,
    PRIMARY KEY (identity_id, rank)
);

-- Console and server-control actions with their origin. Purged after 180 days.
CREATE TABLE audit_log (
    id     INTEGER PRIMARY KEY,
    at     INTEGER NOT NULL,
    client TEXT    NOT NULL,
    origin TEXT    NOT NULL,
    action TEXT    NOT NULL,
    game   TEXT,
    detail TEXT    NOT NULL
);
CREATE INDEX audit_log_at ON audit_log (at);
