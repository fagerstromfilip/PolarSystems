-- 0.3.1: the staff announcements channel for PolarBot's update notices
-- (`/config announcements-channel`). NULL: auto-detect a staff-announcements channel by name,
-- then fall back to the log channel.
ALTER TABLE guild_settings ADD COLUMN announcements_channel_id INTEGER;
