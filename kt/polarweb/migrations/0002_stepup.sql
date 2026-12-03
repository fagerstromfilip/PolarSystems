-- A step-up made with a passkey, authenticator app or recovery code is strong (1); one made with the password is not (0).
-- Admin-level actions need a fresh and strong step-up.
ALTER TABLE signins ADD COLUMN step_up_strong INTEGER NOT NULL DEFAULT 0 CHECK (step_up_strong IN (0, 1));
