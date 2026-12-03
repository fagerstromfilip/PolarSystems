-- Process-wide key/value state (no guild or user data). `announced_version` is the highest
-- version whose update notice was posted to the log channels, so each version is announced
-- once.
CREATE TABLE bot_meta (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);
