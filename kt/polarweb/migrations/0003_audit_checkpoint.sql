-- Retention deletes the oldest audit rows. The hash of the last deleted row is kept here (with a keyed MAC), so the chain
-- still verifies from that point on. At most one row.
CREATE TABLE audit_checkpoint (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    seq INTEGER NOT NULL,
    hash BLOB NOT NULL CHECK (length(hash) = 32),
    mac BLOB NOT NULL CHECK (length(mac) = 32) -- HMAC(audit key, 'ckpt' || seq || hash): the checkpoint cannot be forged
) STRICT;
