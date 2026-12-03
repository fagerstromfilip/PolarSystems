# Privacy

Version 2026-11-17. Last changed 17 November 2026.

This page says what personal data PolarSystems handles, why, for how long, and what you can do about it. It covers the PolarSystems sites (`polarsystems.net`, the docs, the downloads, the account site and the dashboard). The PolarBot Discord bot is covered in full on the [privacy and data page](https://docs.polarsystems.net/privacy.html) in the docs, which lists every table and every retention period.

## Who is responsible

PolarSystems is self-hosted software. For the sites on `polarsystems.net`, the person who runs them is the controller of your personal data. For your own copy of PolarBot or the account site, whoever runs it is. You can reach the controller of `polarsystems.net` at **contact@polarsystems.net**.

## No tracking

- No analytics, no advertising and no tracking.
- No request from our pages to any other host: no fonts, scripts, images or widgets from third parties.
- The cookies we set are listed on the [cookies page](cookies.html). All are strictly necessary or set because you chose them, so there is no cookie banner.
- The static sites (this one, the docs, the downloads) keep no record of you.

We do keep anonymous, server-side totals of how the sites are used: the route that was asked for, the status code, counts of errors and how long the answer took. They contain no IP address, no account and no cookie, so they cannot be traced to a person. They help us see what is slow or broken.

## What an account stores

You do not need an account to read the sites. If you make one on the account site, we store:

- your email address and display name, and a hash of your password (Argon2id, with a secret added on the server);
- your passkeys (the public part), your authenticator app secret (encrypted) and your recovery codes (as hashes only), if you add them;
- your sign-ins and sessions: a device label (browser and system), a shortened IP address and the times; session tokens only as hashes;
- a random device ID for each device you signed in from, and counters of failed attempts;
- the Discord user ID, if you link a Discord account, and any role you were given;
- the version of this page and the terms you accepted, and when;
- an audit log of security events on your account (what happened, when, the result, a shortened IP address, the device label).

We use this to run your account, keep it secure and answer your requests. The legal basis is the agreement to provide the account you asked for, and our legitimate interest in keeping the sites secure. We do not sell it and do not use it for anything else.

## How long we keep it

- An account whose email address is never confirmed is deleted after 7 days.
- Your account is kept until you delete it.
- Ended sign-ins and sessions are deleted after 30 days.
- A device ID is deleted when the device has not been used for 400 days.
- Emailed codes and links are deleted when used or expired.
- Audit log entries are kept for 1 year. When you delete your account, its entries stay but your account is replaced by a pseudonymous ID that nobody can trace back to you without the server's secret key.
- Anonymous usage totals are kept for 90 days.

## Who else handles data

- **Email relays.** Brevo and smtp2go send our emails (sign-up codes, reset links, security notices). They receive your email address and the message, for sending only.
- **Have I Been Pwned.** When you choose a password, we check it against the Have I Been Pwned range service. Only the first 5 characters of the SHA-1 hash of the password leave the server. The password and the full hash never do. If the service does not answer, a built-in list is used instead.
- **Discord.** If you link a Discord account, Discord tells us your Discord user ID. PolarBot runs on Discord and handles what Discord gives it; see the docs page above.

We do not send your data anywhere else.

## Your rights

Under the GDPR you can:

- **See and export** your data: sign in and use "Download my data" on the [account site](https://account.polarsystems.net/data). You get one JSON file.
- **Correct** your email address on the account site, or ask us to correct anything else.
- **Delete** your account and its data: use "Delete my account" on the [account site](https://account.polarsystems.net/data/delete). It removes the account, its passkeys, authenticator app, recovery codes, sign-ins and Discord link at once.
- **Object to or restrict** how we handle your data, or ask a question: write to contact@polarsystems.net.

We answer within one month. If you think we handle your data wrongly, you can complain to the Swedish Authority for Privacy Protection (IMY, imy.se).

## Changes

When this page or the [terms](terms.html) change, the version and date at the top change too. People with an account are asked to read and accept the new version the next time they sign in.

Ask any privacy question at contact@polarsystems.net.
