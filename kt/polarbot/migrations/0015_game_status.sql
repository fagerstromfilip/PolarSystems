-- 0.8.0: the game servers of one kind share a category and one `#status`; each server's status embed shows its icon (64x64 PNG, at most
-- 40 KB, re-encoded by the bot from what an Admin uploaded with `/server icon`). Server settings, not personal data.
CREATE TABLE game_icons (
  guild_id INTEGER NOT NULL,
  game_id TEXT NOT NULL CHECK (length(game_id) BETWEEN 1 AND 32),
  png BLOB NOT NULL CHECK (length(png) <= 40000),
  PRIMARY KEY (guild_id, game_id)
);
-- `/server logs` gets a sixth type (32: joins and leaves in `#chat`), on for every server that already has a row.
CREATE TABLE game_log_settings_new (
  guild_id INTEGER PRIMARY KEY,
  events INTEGER NOT NULL CHECK (events BETWEEN 0 AND 63)
);
INSERT INTO game_log_settings_new (guild_id, events) SELECT guild_id, events | 32 FROM game_log_settings;
DROP TABLE game_log_settings;
ALTER TABLE game_log_settings_new RENAME TO game_log_settings;
