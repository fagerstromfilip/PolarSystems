# Passkeys

A passkey is the safest way to sign in: it cannot be typed into a fake site and there is nothing to remember. It lives on your phone, computer or security key and is unlocked with your fingerprint, face, device PIN or the key's own PIN.

## Add one

Account page, *Security*, *Passkeys*, *Add a passkey*. Give it a name you will recognise, such as "Laptop". Your browser asks you to confirm. You can have several; the list shows when each was added and last used.

Passkeys need the small script `/static/webauthn.js` and a browser that supports passkeys. Without script, the sign-in page shows the password form.

## Sign in with one

Choose *Sign in with a passkey*. You do not type your email address.

## Remove one

*Security*, *Passkeys*, *Remove*. This asks you to confirm with a passkey or authenticator app again. If it is your last second factor, add another first.

Admin pages in the dashboard need at least one passkey or an [authenticator app](authenticator-app.md).
