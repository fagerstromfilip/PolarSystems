-- The browser a handoff code was made for: SHA-256 of the nonce in the dash host's `__Host-ps_handoff` cookie. A separate
-- table (not a column) so existing rows and inserts stay valid; a code with no row here cannot be redeemed.
CREATE TABLE handoff_nonce (
    code_hash BLOB PRIMARY KEY CHECK (length(code_hash) = 32) REFERENCES handoff_codes (code_hash) ON DELETE CASCADE,
    nonce_hash BLOB NOT NULL CHECK (length(nonce_hash) = 32)
) STRICT;

-- An email change keeps the case of the local part the person typed: the display form of the new address, per code row.
-- A separate table for the same reason as above.
CREATE TABLE email_code_display (
    code_hash BLOB PRIMARY KEY CHECK (length(code_hash) = 32) REFERENCES email_codes (code_hash) ON DELETE CASCADE,
    display TEXT NOT NULL
) STRICT;

-- The newest audit row (seq and hash), MACed, written in the same transaction as every append and every retention prune.
-- verify() compares it with the real last row, so cutting rows off the end of the log, or wiping it, is noticed.
CREATE TABLE audit_head (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    seq INTEGER NOT NULL,
    hash BLOB NOT NULL CHECK (length(hash) = 32),
    mac BLOB NOT NULL CHECK (length(mac) = 32) -- HMAC(audit key, 'head' || seq || hash)
) STRICT;
