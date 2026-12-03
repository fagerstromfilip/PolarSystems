-- 0.8.0: `/server setup` creates a category per game server with console, logs, chat and status channels. One row per
-- guild and game; the ids are what the setup made (or found again), so a second run repairs instead of duplicating.
-- `public` 1: chat and status are visible to everyone, 0: to staff only. Server settings, not personal data.
CREATE TABLE game_channels (
  guild_id INTEGER NOT NULL,
  game_id TEXT NOT NULL CHECK (length(game_id) BETWEEN 1 AND 32),
  category_id INTEGER,
  console_id INTEGER,
  logs_id INTEGER,
  chat_id INTEGER,
  status_id INTEGER,
  status_message_id INTEGER,
  public INTEGER NOT NULL DEFAULT 1 CHECK (public IN (0, 1)),
  PRIMARY KEY (guild_id, game_id)
);

CREATE INDEX game_channels_game ON game_channels (game_id);
