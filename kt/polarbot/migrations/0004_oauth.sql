-- Per-guild OAuth authorization for command visibility sync (Track V).
-- The refresh token is stored encrypted (AES-256-GCM, key derived from the `oauth_key`
-- credential, guild id as associated data); `nonce` is the random 96-bit GCM nonce.
CREATE TABLE guild_oauth (
  guild_id INTEGER PRIMARY KEY,
  encrypted_refresh_token BLOB NOT NULL,
  nonce BLOB NOT NULL CHECK (length(nonce) = 12),
  authorized_by INTEGER NOT NULL,
  scope TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
