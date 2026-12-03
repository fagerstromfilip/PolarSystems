-- 0.8.0: `/server logs` gets eight more types for game_event (64 deaths, 128 advancements, 256 commands, 512 world, 1024 kicks-bans,
-- 2048 lifecycle, 4096 chat-deaths, 8192 chat-advancements); on for every server that already has a row, except commands.
CREATE TABLE game_log_settings_new (
  guild_id INTEGER PRIMARY KEY,
  events INTEGER NOT NULL CHECK (events BETWEEN 0 AND 16383)
);
INSERT INTO game_log_settings_new (guild_id, events) SELECT guild_id, events | 16064 FROM game_log_settings;
DROP TABLE game_log_settings;
ALTER TABLE game_log_settings_new RENAME TO game_log_settings;
