-- 0.5.0: channel locks, raid mode, mod notes, custom scanner phrases, the weekly report and
-- the "log everything" mode. There is no Rust counterpart: Rust/0.4.0 refuses a database that
-- has this migration, so going back to 0.4.0 means restoring the pre-0.5.0 backup.

-- `/config weekly-report` (default on) and the unix-second start (Monday 00:00 UTC) of the
-- last week a report was posted for, so a restart never posts twice. NULL: never sent.
ALTER TABLE guild_settings ADD COLUMN weekly_report INTEGER NOT NULL DEFAULT 1
  CHECK (weekly_report IN (0, 1));
ALTER TABLE guild_settings ADD COLUMN weekly_report_last_sent INTEGER
  CHECK (weekly_report_last_sent IS NULL OR weekly_report_last_sent >= 0);

-- `/config log-everything`: log level 10 plus the extras level 10 does not cover.
ALTER TABLE guild_settings ADD COLUMN log_everything INTEGER NOT NULL DEFAULT 0
  CHECK (log_everything IN (0, 1));

-- Raid mode settings: at least `raid_joins` members joining within `raid_window_secs` is a
-- wave. `raid_auto_lock` (default off) locks the server on detection.
ALTER TABLE guild_settings ADD COLUMN raid_joins INTEGER NOT NULL DEFAULT 10
  CHECK (raid_joins BETWEEN 2 AND 100);
ALTER TABLE guild_settings ADD COLUMN raid_window_secs INTEGER NOT NULL DEFAULT 60
  CHECK (raid_window_secs BETWEEN 10 AND 600);
ALTER TABLE guild_settings ADD COLUMN raid_auto_lock INTEGER NOT NULL DEFAULT 0
  CHECK (raid_auto_lock IN (0, 1));

-- A guild's raid mode while it is on (one row, so it survives a restart); the row is deleted
-- when raid mode ends. Whether the server is locked is `channel_locks.server_wide`, not stored here.
CREATE TABLE raid_state (
  guild_id INTEGER PRIMARY KEY,
  started_at INTEGER NOT NULL
);

-- One row per detected join wave, for the weekly report: counts only, no user ids. Rows older
-- than 30 days are purged by the hourly job.
CREATE TABLE raid_events (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  guild_id INTEGER NOT NULL,
  detected_at INTEGER NOT NULL,
  joins INTEGER NOT NULL CHECK (joins >= 0)
);

CREATE INDEX raid_events_guild ON raid_events (guild_id, detected_at);

-- One row per locked channel; the lock's overwrites are in `channel_lock_overwrites`. `server_wide`
-- 1: locked by a server lock (raid mode or `/lock server`); this is the source of truth for
-- "is the server locked". The rows are written BEFORE Discord is changed, so an interrupted lock
-- can still be undone, and are deleted on unlock, with the channel and with the guild.
CREATE TABLE channel_locks (
  guild_id INTEGER NOT NULL,
  channel_id INTEGER NOT NULL,
  server_wide INTEGER NOT NULL DEFAULT 0 CHECK (server_wide IN (0, 1)),
  locked_at INTEGER NOT NULL,
  PRIMARY KEY (guild_id, channel_id)
);

-- Every permission overwrite a lock touched (@everyone, Mod-level roles, the bot), so `/unlock`
-- restores each exactly. `had_overwrite` 0: there was none (unlock deletes it, `prev_allow` and
-- `prev_deny` are 0); otherwise they are the permission bit sets it had. `target_id` is the role
-- or member id (@everyone is the role whose id is the guild id).
CREATE TABLE channel_lock_overwrites (
  guild_id INTEGER NOT NULL,
  channel_id INTEGER NOT NULL,
  target_id INTEGER NOT NULL,
  target_type TEXT NOT NULL CHECK (target_type IN ('role', 'member')),
  had_overwrite INTEGER NOT NULL CHECK (had_overwrite IN (0, 1)),
  prev_allow INTEGER NOT NULL DEFAULT 0 CHECK (prev_allow >= 0),
  prev_deny INTEGER NOT NULL DEFAULT 0 CHECK (prev_deny >= 0),
  PRIMARY KEY (guild_id, channel_id, target_id)
);

-- `/note`: moderator notes about a member. Personal data; purged after 180 days (the hourly
-- job) and with the guild.
CREATE TABLE mod_notes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  guild_id INTEGER NOT NULL,
  user_id INTEGER NOT NULL,
  author_id INTEGER NOT NULL,
  text TEXT NOT NULL CHECK (length(text) BETWEEN 1 AND 1000),
  created_at INTEGER NOT NULL
);

CREATE INDEX mod_notes_guild_user ON mod_notes (guild_id, user_id, created_at DESC);
CREATE INDEX mod_notes_created ON mod_notes (created_at);

-- `/scanner phrase`: a guild's own scam phrases with a weight 1-5. At most 50 per guild (the
-- repository enforces it). `text` is what the admin typed; `normalized` is the form the scanner
-- matches (the caller computes it) and is unique per guild, at least 3 characters. Guild
-- settings, not personal data.
CREATE TABLE custom_phrases (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  guild_id INTEGER NOT NULL,
  text TEXT NOT NULL CHECK (length(text) BETWEEN 3 AND 100),
  normalized TEXT NOT NULL CHECK (length(normalized) BETWEEN 3 AND 400),
  weight INTEGER NOT NULL CHECK (weight BETWEEN 1 AND 5),
  created_at INTEGER NOT NULL,
  UNIQUE (guild_id, normalized)
);
