# Cookies

PolarSystems sets a small number of cookies. Every one is either strictly necessary for something you asked for, or set only because you chose it. That is why the sites show no cookie banner and ask for no consent: the law does not require consent for these.

The sites use no analytics, no advertising and no tracking, and load nothing from other hosts. The static sites (this one, the docs and the downloads) set no cookies at all.

All cookies are `Secure` and `HttpOnly`, so scripts cannot read them, and `SameSite=Lax`. The ones with a `__Host-` prefix belong to exactly one host and cannot be set by another.

## Strictly necessary

These make sign-up, sign-in and the account and dashboard pages work. Without them the pages cannot protect you or know who you are.

- **`__Host-ps_pre`**
  - Set by: the account site, when you open a form such as sign-up or sign-in.
  - Purpose: a random value that ties the form to your browser, so another site cannot submit it for you (CSRF protection).
  - Lifetime: until you close the browser.
- **`__Host-ps_account`**
  - Set by: the account site, when you sign in.
  - Purpose: keeps you signed in on the account site. It holds a random token; only a hash of it is stored on the server.
  - Lifetime: up to 30 days, or until you sign out or end the sign-in.
- **`__Host-ps_dash`**
  - Set by: the dashboard, when you open it from your signed-in account.
  - Purpose: keeps you signed in on the dashboard.
  - Lifetime: up to 30 days, or until you sign out or end the sign-in.
- **`__Host-ps_pending`**
  - Set by: the account site, after a correct password and before the second step.
  - Purpose: remembers that you passed the first step of sign-in.
  - Lifetime: 5 minutes.
- **`__Host-ps_handoff`**
  - Set by: the dashboard, while it hands your account sign-in over to the dashboard.
  - Purpose: makes sure the hand-over finishes in the same browser that started it.
  - Lifetime: 2 minutes.
- **`__Host-ps_device`**
  - Set by: the account site, on every successful sign-in.
  - Purpose: a random device ID that marks this browser as one you have signed in from before. It lets sign-in protection (failed-attempt limits and "new device" notices) tell you apart from someone guessing your password. You can remove it by clearing cookies; the next sign-in is then treated as a new device.
  - Lifetime: 400 days, refreshed at each sign-in.

## Set because you chose it

- **`ps_theme`**
  - Set by: the account site, only when you pick Light or Dark in the footer. Choosing "System" removes it.
  - Purpose: remembers your choice of colours on every PolarSystems site.
  - Lifetime: 1 year.

## Local storage

The sites do not use local storage, session storage or any similar browser storage.

## Questions

Write to contact@polarsystems.net. How we handle personal data is on the [privacy page](privacy.html), and the rules for using the sites are in the [terms](terms.html).
