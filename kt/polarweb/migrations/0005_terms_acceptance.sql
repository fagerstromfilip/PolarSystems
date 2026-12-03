-- Which version of the privacy policy and terms an account accepted, and when. A separate table (not columns) so existing
-- rows and inserts stay valid; an account with no row (made before this) or an older version is asked again.
CREATE TABLE terms_acceptance (
    account_id BLOB PRIMARY KEY CHECK (length(account_id) = 16) REFERENCES accounts (id) ON DELETE CASCADE,
    version TEXT NOT NULL,
    accepted_at INTEGER NOT NULL
) STRICT;
