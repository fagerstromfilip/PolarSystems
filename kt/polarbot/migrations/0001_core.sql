CREATE TABLE guild_settings (
  guild_id INTEGER PRIMARY KEY,
  locale TEXT NOT NULL DEFAULT 'en' CHECK (locale IN ('en','sv')),
  log_channel_id INTEGER,
  created_at INTEGER NOT NULL
);

CREATE TABLE role_levels (
  guild_id INTEGER NOT NULL,
  role_id INTEGER NOT NULL,
  level INTEGER NOT NULL CHECK (level BETWEEN 1 AND 4),
  PRIMARY KEY (guild_id, role_id)
);

CREATE TABLE mod_actions (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  guild_id INTEGER NOT NULL,
  moderator_id INTEGER NOT NULL,
  target_id INTEGER NOT NULL,
  action TEXT NOT NULL CHECK (action IN ('ban','unban','kick','timeout','untimeout','warn')),
  reason TEXT,
  duration_secs INTEGER,
  created_at INTEGER NOT NULL
);

CREATE INDEX mod_actions_guild_target ON mod_actions (guild_id, target_id, created_at DESC);

CREATE TABLE warnings (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  guild_id INTEGER NOT NULL,
  user_id INTEGER NOT NULL,
  moderator_id INTEGER NOT NULL,
  reason TEXT NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE INDEX warnings_guild_user ON warnings (guild_id, user_id);
