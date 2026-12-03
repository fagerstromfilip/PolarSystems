-- Track L: per-guild log level 0..=10. Nothing that is logged is stored; events are posted to
-- the guild's log channel only.
ALTER TABLE guild_settings
  ADD COLUMN log_level INTEGER NOT NULL DEFAULT 2 CHECK (log_level BETWEEN 0 AND 10);
