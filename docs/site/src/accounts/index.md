# Your PolarSystems account

One account at `account.polarsystems.net` for PolarSystems sites. You use it to link your Discord account and your game accounts, and to open the [dashboard](../dashboard/index.md) if you manage a Discord server or a game server.

- [Sign in](sign-in.md)
- [Passkeys](passkeys.md)
- [Authenticator app](authenticator-app.md)
- [Recovery codes](recovery-codes.md)
- [Devices and sign-ins](devices.md)
- [Link Discord and game accounts](linking.md)
- [Delete your account](delete.md)

## Creating an account

Open the site, choose *Create an account* and enter your name, your email address and a password. We send an 8-digit code and a link to the address; the account works once you confirm it, and unconfirmed accounts are deleted after 7 days. The next page asks you to add a passkey. You can skip it, but a password alone is the weakest way in.

A password needs at least 12 characters, must not be easy to guess, must not contain your name or email address, and must not appear in known data leaks. For the leak check only the first five characters of the password's SHA-1 hash leave the server; if that service does not answer, a list of the 100,000 most common passwords is used instead. Passwords are stored only as Argon2id hashes.

## What an account can do

- With a password only, you can use the account site and link accounts.
- Admin pages in the dashboard need a passkey or an authenticator app. A password-only account cannot get them.

[Privacy and data](../privacy.md) says what is stored and for how long.
