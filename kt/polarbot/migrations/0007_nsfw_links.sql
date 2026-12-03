-- 0.3.1: what the scanner does with a link to an adult site (the NSFW-link category, separate
-- from the scam score): 'ignore', 'log', 'delete' or 'delete_timeout'. Never applied in
-- channels Discord marks age-restricted, and only 'log' while actions are off (log-only).
-- New guilds (no row) get 'delete' (`ScanSettings::defaults`); guilds that already have a
-- row keep the gentler 'log' until an admin runs `/scanner nsfw-links`.
ALTER TABLE scan_settings ADD COLUMN nsfw_action TEXT NOT NULL DEFAULT 'delete'
  CHECK (nsfw_action IN ('ignore', 'log', 'delete', 'delete_timeout'));
UPDATE scan_settings SET nsfw_action = 'log';
