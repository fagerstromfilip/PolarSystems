-- 0.6.0: welcome messages with an optional auto-role, role menus and tickets. There is no Rust
-- counterpart: Rust/0.4.0 refuses a database that has this migration, so going back to 0.4.0
-- means restoring the pre-0.5.0 backup.

-- `/welcome`: one row per guild that ever configured it. `enabled` 1: post `message` in `channel_id`
-- when a member joins; `/welcome off` sets it to 0 and keeps the text. `autorole_id` is independent of
-- `enabled` (`/welcome autorole`). Server settings, not personal data.
CREATE TABLE welcome_settings (
  guild_id INTEGER PRIMARY KEY,
  channel_id INTEGER,
  message TEXT CHECK (message IS NULL OR length(message) BETWEEN 1 AND 1000),
  autorole_id INTEGER,
  enabled INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1))
);

-- `/rolemenu`: one row per menu message (the message id is the menu's id; `guild_id` scopes it and
-- lets the guild's data be deleted). Server settings, not personal data.
CREATE TABLE role_menus (
  message_id INTEGER PRIMARY KEY,
  guild_id INTEGER NOT NULL,
  channel_id INTEGER NOT NULL,
  title TEXT NOT NULL CHECK (length(title) BETWEEN 1 AND 256),
  description TEXT CHECK (description IS NULL OR length(description) BETWEEN 1 AND 2000),
  created_at INTEGER NOT NULL
);

CREATE INDEX role_menus_guild ON role_menus (guild_id, channel_id);

-- The roles of a menu, in `position` order. At most 25 per menu (the repository enforces it: one
-- select menu holds 25 options). `emoji` is a Unicode emoji or a custom emoji's `<:name:id>`.
CREATE TABLE role_menu_roles (
  message_id INTEGER NOT NULL,
  guild_id INTEGER NOT NULL,
  role_id INTEGER NOT NULL,
  label TEXT NOT NULL CHECK (length(label) BETWEEN 1 AND 100),
  emoji TEXT CHECK (emoji IS NULL OR length(emoji) BETWEEN 1 AND 64),
  position INTEGER NOT NULL CHECK (position >= 0),
  PRIMARY KEY (message_id, role_id)
);

CREATE INDEX role_menu_roles_guild ON role_menu_roles (guild_id, role_id);

-- Tickets (private threads): who opened one, where and when, and how it ended. No message content
-- is stored. `opener_id` is personal data; a closed ticket is purged 180 days after `closed_at` (the
-- hourly job), an open one stays until it is closed; all of it is deleted with the guild. At most one
-- open ticket per member per guild.
CREATE TABLE tickets (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  guild_id INTEGER NOT NULL,
  panel_channel_id INTEGER NOT NULL,
  thread_id INTEGER NOT NULL,
  opener_id INTEGER NOT NULL,
  status TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'closed')),
  opened_at INTEGER NOT NULL,
  closed_at INTEGER,
  close_reason TEXT CHECK (close_reason IS NULL OR length(close_reason) <= 200)
);

CREATE UNIQUE INDEX tickets_open_per_member ON tickets (guild_id, opener_id) WHERE status = 'open';
CREATE UNIQUE INDEX tickets_thread ON tickets (thread_id);
CREATE INDEX tickets_closed_at ON tickets (closed_at);
CREATE INDEX tickets_opener ON tickets (opener_id);
