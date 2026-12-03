-- 0.8.0: `/server setup` makes a webhook in `#chat` so game chat shows the player's name and head. Only the webhook's ID is kept: its token
-- is fetched from Discord when needed (the bot made it), so no secret is stored. NULL: none (yet), game chat is posted by the bot.
ALTER TABLE game_channels ADD COLUMN chat_webhook_id INTEGER;
