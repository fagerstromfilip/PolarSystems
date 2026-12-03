-- Ranks the server owner gave a player by name on one game server (polarmanager server admin), so a fresh server has an admin before anyone links.
CREATE TABLE server_ranks (
    game   TEXT NOT NULL,
    player TEXT NOT NULL COLLATE NOCASE,
    rank   TEXT NOT NULL,
    PRIMARY KEY (game, player, rank)
);

-- Discord ranks are kept per sending link (client), so a second Discord server's bot cannot overwrite or wipe the first one's.
CREATE TABLE ranks_new (
    identity_id INTEGER NOT NULL REFERENCES identities (id) ON DELETE CASCADE,
    rank        TEXT    NOT NULL,
    source      TEXT    NOT NULL DEFAULT '',
    PRIMARY KEY (identity_id, rank, source)
);
INSERT INTO ranks_new (identity_id, rank) SELECT identity_id, rank FROM ranks;
DROP TABLE ranks;
ALTER TABLE ranks_new RENAME TO ranks;
