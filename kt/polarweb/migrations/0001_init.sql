-- PolarWeb accounts. Times are unix milliseconds, ids are 16 random bytes, booleans are 0/1.
-- Every foreign key cascades, except audit.account_ref, which deliberately is not one.

CREATE TABLE accounts (
    id BLOB PRIMARY KEY CHECK (length(id) = 16),
    email_norm TEXT NOT NULL UNIQUE,
    email_display TEXT NOT NULL,
    display_name TEXT NOT NULL,
    password_hash TEXT,
    created_at INTEGER NOT NULL,
    verified_at INTEGER,
    is_owner INTEGER NOT NULL DEFAULT 0 CHECK (is_owner IN (0, 1)),
    deleted_at INTEGER
) STRICT;

CREATE TABLE passkeys (
    id BLOB PRIMARY KEY CHECK (length(id) = 16),
    account_id BLOB NOT NULL CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    credential_id BLOB NOT NULL UNIQUE,
    public_key BLOB NOT NULL,
    sign_count INTEGER NOT NULL,
    aaguid BLOB NOT NULL,
    name TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    last_used_at INTEGER NOT NULL
) STRICT;
CREATE INDEX passkeys_account ON passkeys (account_id);

CREATE TABLE totp (
    account_id BLOB PRIMARY KEY CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    secret_enc BLOB NOT NULL,
    last_step INTEGER NOT NULL,
    created_at INTEGER NOT NULL
) STRICT;

CREATE TABLE totp_pending (
    account_id BLOB PRIMARY KEY CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    secret_enc BLOB NOT NULL,
    created_at INTEGER NOT NULL
) STRICT;

CREATE TABLE recovery_codes (
    account_id BLOB NOT NULL CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    code_hash BLOB NOT NULL CHECK (length(code_hash) = 32),
    used_at INTEGER,
    PRIMARY KEY (account_id, code_hash)
) STRICT;

CREATE TABLE signins (
    id BLOB PRIMARY KEY CHECK (length(id) = 16),
    account_id BLOB NOT NULL CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    device_label TEXT NOT NULL,
    ip_display TEXT NOT NULL,
    step_up_at INTEGER,
    ended_at INTEGER
) STRICT;
CREATE INDEX signins_account ON signins (account_id);

CREATE TABLE sessions (
    token_hash BLOB PRIMARY KEY CHECK (length(token_hash) = 32),
    signin_id BLOB NOT NULL CHECK (length(signin_id) = 16) REFERENCES signins (id) ON DELETE CASCADE,
    site TEXT NOT NULL CHECK (site IN ('account', 'dash')),
    created_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL
) STRICT;
CREATE INDEX sessions_signin ON sessions (signin_id);

CREATE TABLE handoff_codes (
    code_hash BLOB PRIMARY KEY CHECK (length(code_hash) = 32),
    signin_id BLOB NOT NULL CHECK (length(signin_id) = 16) REFERENCES signins (id) ON DELETE CASCADE,
    expires_at INTEGER NOT NULL,
    used_at INTEGER
) STRICT;
CREATE INDEX handoff_codes_signin ON handoff_codes (signin_id);

CREATE TABLE email_codes (
    code_hash BLOB PRIMARY KEY CHECK (length(code_hash) = 32),
    account_id BLOB NOT NULL CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    purpose TEXT NOT NULL CHECK (purpose IN ('verify', 'reset', 'email-change')),
    new_email_norm TEXT,
    expires_at INTEGER NOT NULL,
    used_at INTEGER,
    created_at INTEGER NOT NULL
) STRICT;
CREATE INDEX email_codes_account ON email_codes (account_id, purpose);

CREATE TABLE devices (
    id BLOB PRIMARY KEY CHECK (length(id) = 16),
    account_id BLOB NOT NULL CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    last_used_at INTEGER NOT NULL,
    fail_count INTEGER NOT NULL DEFAULT 0,
    locked_until INTEGER NOT NULL DEFAULT 0
) STRICT;
CREATE INDEX devices_account ON devices (account_id);

CREATE TABLE account_limits (
    account_id BLOB PRIMARY KEY CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    untrusted_fails INTEGER NOT NULL DEFAULT 0,
    untrusted_locked_until INTEGER NOT NULL DEFAULT 0,
    last_lock_mail_at INTEGER NOT NULL DEFAULT 0
) STRICT;

CREATE TABLE discord_links (
    account_id BLOB PRIMARY KEY CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    discord_id INTEGER NOT NULL UNIQUE,
    linked_at INTEGER NOT NULL
) STRICT;

-- game is NULL for a grant that covers every game. STRICT tables refuse NULL in a primary key column, so the
-- (account_id, role, game) key is a unique expression index instead, which also keeps NULL games unique.
CREATE TABLE role_grants (
    account_id BLOB NOT NULL CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    role TEXT NOT NULL CHECK (role IN ('game_admin')),
    game TEXT,
    granted_at INTEGER NOT NULL
) STRICT;
CREATE UNIQUE INDEX role_grants_unique ON role_grants (account_id, role, ifnull(game, ''));

-- A hash chain. account_ref is no foreign key: a row keeps its pseudonymous reference after the account is deleted.
CREATE TABLE audit (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    at INTEGER NOT NULL,
    account_ref BLOB CHECK (account_ref IS NULL OR length(account_ref) = 16),
    action TEXT NOT NULL,
    target TEXT NOT NULL,
    result TEXT NOT NULL,
    ip_display TEXT NOT NULL,
    device_label TEXT NOT NULL,
    prev_hash BLOB NOT NULL CHECK (length(prev_hash) = 32),
    hash BLOB NOT NULL CHECK (length(hash) = 32)
) STRICT;
CREATE INDEX audit_account ON audit (account_ref, seq);

CREATE TABLE oauth_states (
    state_hash BLOB PRIMARY KEY CHECK (length(state_hash) = 32),
    signin_id BLOB NOT NULL CHECK (length(signin_id) = 16) REFERENCES signins (id) ON DELETE CASCADE,
    verifier_enc BLOB NOT NULL,
    expires_at INTEGER NOT NULL
) STRICT;
CREATE INDEX oauth_states_signin ON oauth_states (signin_id);
