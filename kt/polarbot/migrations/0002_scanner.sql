-- Scanner configuration (guild data, kept until the bot leaves the guild), anonymized
-- training examples (no guild or user columns) and retention indexes for punishment history.

CREATE TABLE scan_settings (
  guild_id INTEGER PRIMARY KEY,
  enabled INTEGER NOT NULL DEFAULT 1 CHECK (enabled IN (0, 1)),
  log_threshold INTEGER NOT NULL DEFAULT 60,
  delete_threshold INTEGER NOT NULL DEFAULT 90,
  punish_threshold INTEGER NOT NULL DEFAULT 97,
  punish_action TEXT NOT NULL DEFAULT 'timeout'
    CHECK (punish_action IN ('none', 'timeout', 'kick', 'ban')),
  timeout_secs INTEGER NOT NULL DEFAULT 3600 CHECK (timeout_secs BETWEEN 60 AND 2419200),
  hacked_action TEXT NOT NULL DEFAULT 'delete_timeout'
    CHECK (hacked_action IN ('none', 'delete', 'delete_timeout')),
  mod_role_id INTEGER,
  allow_invites INTEGER NOT NULL DEFAULT 0 CHECK (allow_invites IN (0, 1)),
  channel_mode TEXT NOT NULL DEFAULT 'all' CHECK (channel_mode IN ('all', 'selected')),
  -- 0: log-only mode, the scanner logs and posts cards but never deletes, times out, kicks
  -- or bans (until an admin runs `/scanner actions enabled:true`).
  actions_enabled INTEGER NOT NULL DEFAULT 1 CHECK (actions_enabled IN (0, 1)),
  updated_at INTEGER NOT NULL,
  CHECK (1 <= log_threshold
         AND log_threshold <= delete_threshold
         AND delete_threshold <= punish_threshold
         AND punish_threshold <= 100)
);

CREATE TABLE scan_channels (
  guild_id INTEGER NOT NULL,
  channel_id INTEGER NOT NULL,
  rule TEXT NOT NULL CHECK (rule IN ('monitor', 'exempt')),
  PRIMARY KEY (guild_id, channel_id)
);

CREATE TABLE scan_exempt_roles (
  guild_id INTEGER NOT NULL,
  role_id INTEGER NOT NULL,
  PRIMARY KEY (guild_id, role_id)
);

CREATE TABLE scan_domains (
  guild_id INTEGER NOT NULL,
  domain TEXT NOT NULL CHECK (length(domain) BETWEEN 1 AND 253),
  list TEXT NOT NULL CHECK (list IN ('allow', 'block')),
  PRIMARY KEY (guild_id, domain)
);

-- Deliberately no guild or user columns: the text is anonymized before it is stored and the
-- rows are deleted when they are exported (`polarbot export-training`).
CREATE TABLE training_examples (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  text TEXT NOT NULL CHECK (length(text) <= 2000),
  category TEXT NOT NULL CHECK (length(category) BETWEEN 1 AND 32),
  verdict TEXT NOT NULL CHECK (verdict IN ('violation', 'ok')),
  -- The day only (unix seconds at 00:00 UTC), so a row cannot be matched to a message time.
  created_at INTEGER NOT NULL CHECK (created_at % 86400 = 0)
);

-- Punishment history is purged after 180 days (`Db::purge_punishment_history`).
CREATE INDEX mod_actions_created_at ON mod_actions (created_at);
CREATE INDEX warnings_created_at ON warnings (created_at);

-- Guilds that already use the bot when the scanner ships start in log-only mode: the scanner
-- logs and posts cards from score 60 but takes no action until an admin enables actions.
-- Guilds that join later get the normal defaults (no row => `ScanSettings::defaults`).
INSERT INTO scan_settings (guild_id, actions_enabled, updated_at)
SELECT guild_id, 0, CAST(strftime('%s', 'now') AS INTEGER) FROM guild_settings;
