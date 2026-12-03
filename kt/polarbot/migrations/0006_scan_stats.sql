-- Scanner counters for `/scanner status`: aggregates per guild per UTC day, nothing else.
-- No user ids, no message ids, no content. `day` is unix seconds at 00:00 UTC. Rows older
-- than 30 days are purged by the hourly job (`Db::purge_scan_stats`) and a guild's rows go
-- with it (`Db::delete_guild`).
CREATE TABLE scan_stats (
  guild_id INTEGER NOT NULL,
  day INTEGER NOT NULL CHECK (day % 86400 = 0),
  -- Messages at or above the log threshold.
  flagged INTEGER NOT NULL DEFAULT 0 CHECK (flagged >= 0),
  -- Of those, the ones the scanner acted on (deleted, and possibly punished the author).
  acted INTEGER NOT NULL DEFAULT 0 CHECK (acted >= 0),
  PRIMARY KEY (guild_id, day)
);
