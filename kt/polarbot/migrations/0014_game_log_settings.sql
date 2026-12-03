-- 0.8.0: `/server logs` chooses which event types the game `#logs` channels show. One row per guild that changed it; `events` is a bit set
-- (1 join, 2 leave, 4 server state, 8 moderation, 16 chat filter hits); no row means all. Server settings, not personal data.
CREATE TABLE game_log_settings (
  guild_id INTEGER PRIMARY KEY,
  events INTEGER NOT NULL CHECK (events BETWEEN 0 AND 31)
);
