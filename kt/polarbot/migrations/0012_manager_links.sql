-- 0.8.0: a PolarManager linked to a Discord server by pairing (`/link polarmanager`). One row per link; `token_sha256` is the hash of the
-- 256-bit token the manager presents when it dials in (the token itself is never stored here). `caps` is what the manager owner
-- granted the bot, comma separated. At most one link per guild. Server settings, not personal data (`created_by` is the Admin who paired).
CREATE TABLE manager_links (
  link_id TEXT PRIMARY KEY CHECK (length(link_id) = 16),
  guild_id INTEGER NOT NULL UNIQUE,
  manager_name TEXT NOT NULL,
  token_sha256 TEXT NOT NULL CHECK (length(token_sha256) = 64),
  caps TEXT NOT NULL,
  created_by INTEGER NOT NULL,
  created_at INTEGER NOT NULL,
  last_seen INTEGER
);
