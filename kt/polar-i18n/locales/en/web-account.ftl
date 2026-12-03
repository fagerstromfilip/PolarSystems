## web-account.ftl: the account site (sign up, sign in, security, devices, linking).

web-account-title = Account

pw-too-short = That password is too short. Use at least 12 characters.
pw-too-long = That password is longer than 65,536 bits (8,192 bytes). We admire the commitment, but please keep it under that.
pw-weak = That password is too easy to guess. Try a few unrelated words, or a longer phrase.
pw-contains-identity = That password contains part of your email address or name. Choose one that does not.
pw-breached = That password appears in a list of leaked passwords. Choose a different one.

web-account-field-name = Display name
web-account-field-email = Email address
web-account-field-password = Password
web-account-field-newpassword = Choose a password
web-account-field-code = 8-digit code
web-account-field-totp = Authenticator app code
web-account-field-recovery = Recovery code

web-account-signup-title = Create an account
web-account-signup-intro = Make an account to manage your PolarSystems servers and settings. We send a code to your email address to confirm it. You choose your password in the next step.
web-account-signup-submit = Create account
web-account-signup-have = Already have an account? Sign in
web-account-err-name = Enter a display name of 1 to 64 characters.
web-account-err-email = Enter a valid email address.

web-account-inbox-title = Check your inbox
web-account-inbox-text = We sent a message to { $email }. It has an 8-digit code and a link that work for 15 minutes. Enter the code below and choose a password, or open the link. If you do not see the message, check your spam folder.

web-account-verify-title = Confirm your email address
web-account-verify-text = Enter your email address and the 8-digit code from the message we sent you, and choose a password.
web-account-verify-link-text = Choose a password to confirm your email address and finish creating your account.
web-account-verify-rules = Your password needs at least 12 characters. A long passphrase of a few unrelated words is best. A passkey is even better, and we recommend you add one right after you sign up.
web-account-verify-submit = Confirm
web-account-verify-bad = That code or link is wrong or has expired. Check the code, or create the account again to get a new one.

web-account-second-title = Add a passkey
web-account-second-welcome = Welcome, { $name }. Your account is ready.
web-account-second-text = A passkey signs you in with your fingerprint, face or device PIN. It cannot be guessed or phished, and it protects your account far better than a password alone. We recommend you add one now.
web-account-second-passkey = Add a passkey
web-account-second-totp = Set up an authenticator app
web-account-second-skip-text = Without a passkey or an authenticator app, anyone who learns your password can sign in as you.
web-account-second-skip = I understand the risk, skip for now

web-account-signin-title = Sign in
web-account-signin-submit = Sign in
web-account-signin-forgot = Forgot your password?
web-account-signin-new = New here? Create an account
web-account-signin-failed = That email and password don't match an account, or sign-in is paused. Try again later.

web-account-signin-second-title = Two-step sign-in
web-account-signin-second-text = Enter a code to finish signing in.
web-account-signin-second-submit = Continue
web-account-signin-second-bad = That code is not right. Check it and try again.
web-account-start-again-title = Start again
web-account-start-again-text = This sign-in expired, or there were too many wrong codes. Start again with your email and password.
web-account-start-again-link = Back to sign in

web-account-stepup-title = Confirm it is you
web-account-stepup-text = This needs a fresh check. Confirm it is you in one of these ways.
web-account-stepup-submit = Confirm
web-account-stepup-bad = That is not right. Try again.
web-account-stepup-need-strong = This needs a passkey or an authenticator app, and your account has neither. Add one in your security settings, then come back.

web-account-home-title = Your account
web-account-home-text = You are signed in as { $email }.
web-account-signout = Sign out
web-account-banner-no-second-step = Your account has no passkey or authenticator app. Add one so that a stolen password is not enough to sign in.

web-account-limited-title = Too many attempts
web-account-limited-text = Try again in { $minutes } min.

web-account-totp-title = Set up an authenticator app
web-account-totp-replace-title = Replace your authenticator app
web-account-totp-start-text = An authenticator app makes a new 6-digit code every 30 seconds. We will show a secret and a QR code once. Add them to your app before you leave the page, because they cannot be shown again.
web-account-totp-replace-text = The new secret is shown once. Your current authenticator app keeps working until you confirm a code from the new one.
web-account-totp-start-submit = Show the secret
web-account-totp-qr-label = QR code for your authenticator app
web-account-totp-scan = Scan the QR code with your app, or type this secret into it.
web-account-totp-once = This secret and QR code are shown only once. If you leave this page before you confirm, start again to get a new one.
web-account-totp-confirm-text = Enter the code your app shows to confirm.
web-account-totp-confirm-submit = Confirm
web-account-totp-bad = That code is not right, so nothing changed. Start again to get a new secret.
web-account-totp-expired = This setup expired or was replaced by a newer one. Start again to get a new secret.
web-account-totp-again = Start again
web-account-totp-done-title = Authenticator app is on
web-account-totp-done-text = Your authenticator app is set up. We sent you an email about this change.
web-account-totp-remove-title = Remove your authenticator app
web-account-totp-remove-text = You can sign in without it afterwards, but your account will be easier to take over.
web-account-totp-remove-submit = Remove authenticator app
web-account-totp-removed-title = Authenticator app removed
web-account-totp-removed-text = Your authenticator app is removed. We sent you an email about this change.
web-account-totp-last-factor = This account needs two-step sign-in, so you cannot remove its only authenticator app. Add a passkey first.

web-account-recovery-title = Recovery codes
web-account-recovery-count = Recovery codes left: { $count }
web-account-recovery-text = A recovery code works once, in place of an authenticator app code, if you lose your device. Recovery codes cannot be shown again. You can only make a new set.
web-account-recovery-warning = Making new codes stops every old code from working at once.
web-account-recovery-submit = Generate new codes
web-account-recovery-need-factor = Add an authenticator app or a passkey first. Your first recovery codes are made together with it.
web-account-recovery-new-title = Your new recovery codes
web-account-recovery-new-text = Your old codes stopped working just now. These are shown only once.
web-account-recovery-first-text = Your account has its first recovery codes. These are shown only once.
web-account-recovery-save = Save them somewhere safe, such as a password manager, before you leave this page.

web-account-passkey-title = Passkeys
web-account-passkey-intro = A passkey signs you in with your fingerprint, face or device PIN. You can have several, for example one on your phone and one on a security key.
web-account-passkey-none = You have no passkeys yet.
web-account-passkey-dates = Added { $added }. Last used { $used }.
web-account-passkey-rename-label = New name
web-account-passkey-rename-submit = Rename
web-account-passkey-remove-submit = Remove this passkey
web-account-passkey-remove-title = Remove a passkey
web-account-passkey-removed-title = Passkey removed
web-account-passkey-removed-text = That passkey no longer works to sign in.
web-account-passkey-last-factor = This account needs two-step sign-in, so you cannot remove its only passkey. Add another passkey or an authenticator app first.
web-account-passkey-add-title = Add a passkey
web-account-passkey-add-name = Name for this passkey
web-account-passkey-add-submit = Add a passkey
web-account-passkey-add-failed = The passkey could not be added. It may be on your account already, or you may have reached the limit of 20 passkeys.
web-account-passkey-needs-support = Adding a passkey needs a browser with passkey support and JavaScript turned on.
web-account-passkey-default-name = Passkey
web-account-passkey-done-title = Passkey added
web-account-passkey-done-text = You can now sign in with this passkey.
web-account-passkey-error = The passkey did not work. Try again, or use your password.
web-account-passkey-signin-submit = Sign in with a passkey
web-account-passkey-signin-failed = That passkey did not work. Try again, or sign in with your email and password.

web-account-sec-title = Security
web-account-sec-factors = Two-step sign-in
web-account-sec-passkeys-none = You have no passkeys.
web-account-sec-passkeys-manage = Manage passkeys
web-account-sec-passkey-line = { $name }: added { $added }, last used { $used }
web-account-sec-totp-on = Authenticator app: on since { $since }.
web-account-sec-totp-off = Authenticator app: off.
web-account-sec-totp-manage = Manage authenticator app
web-account-sec-recovery-count = Recovery codes left: { $count }
web-account-sec-recovery-manage = Manage recovery codes
web-account-sec-signins = Where you are signed in
web-account-sec-signin-line = { $device }, near { $ip }. Started { $created }, last seen { $seen }.
web-account-sec-this-device = This sign-in
web-account-sec-end = End this sign-in
web-account-sec-end-others = End all other sign-ins
web-account-sec-end-done = The other sign-ins are ended.
web-account-sec-activity = Recent activity
web-account-sec-activity-label = Your last 50 account events
web-account-sec-col-when = When
web-account-sec-col-what = What
web-account-sec-col-result = Result
web-account-sec-col-ip = Near
web-account-sec-col-device = Device
web-account-sec-change = Change your sign-in details
web-account-sec-change-password = Change your password
web-account-sec-change-email = Change your email address
web-account-sec-delete = Download your data or delete your account

web-account-pwchange-title = Change your password
web-account-pwchange-text = Choose a new password. Every other sign-in ends, and we send you an email about the change.
web-account-pwchange-submit = Change password
web-account-pwchange-done-title = Password changed
web-account-pwchange-done-text = Your password is changed and your other sign-ins are ended.

web-account-emchange-title = Change your email address
web-account-emchange-text = Enter your new address. We send a code to it, and a notice to your current address. Nothing changes until you enter the code.
web-account-emchange-submit = Send the code
web-account-emchange-sent-title = Check your new inbox
web-account-emchange-sent-text = If that address can be used, we sent a code to it. It works for 15 minutes. Enter it below, or open the link in the message.
web-account-emchange-confirm-title = Confirm your new address
web-account-emchange-confirm-submit = Change address
web-account-emchange-bad = We could not change your address. The code or link may be wrong or expired, or the address may not be available.
web-account-emchange-done-title = Email address changed
web-account-emchange-done-text = Your account now uses the new address.

web-account-reset-title = Reset your password
web-account-reset-text = Enter your email address. If it has an account, we send a code and a link to reset your password.
web-account-reset-submit = Send the link
web-account-reset-sent-title = Check your inbox
web-account-reset-sent = If that address has an account, we sent a link.
web-account-reset-sent-more = The message has an 8-digit code and a link that work for 15 minutes.
web-account-reset-confirm-title = Choose a new password
web-account-reset-confirm-text = Choose a new password. Every sign-in ends. Any passkey or authenticator app on your account stays, and you still need it to sign in.
web-account-reset-confirm-submit = Reset password
web-account-reset-bad = That code or link is wrong or has expired. Ask for a new one.
web-account-reset-done-title = Password reset
web-account-reset-done-text = Your password is reset and all your sign-ins are ended. Sign in with the new password.

## Linking a Discord account
web-account-link-title = Linked accounts
web-account-link-linked = Your Discord account is linked. The dashboard uses it to find the Discord servers where you are an admin.
web-account-link-not-linked = Link your Discord account to manage your Discord servers from the dashboard. We ask Discord only for your Discord ID, and we do not keep anything else.
web-account-link-start = Link Discord account
web-account-link-unlink = Unlink your Discord account
web-account-link-unlink-title = Unlink your Discord account
web-account-link-unlink-text = After you unlink, the dashboard no longer shows your Discord servers. You can link again at any time.
web-account-link-unlink-submit = Unlink
web-account-link-cancel = Cancel
web-account-link-back = Back to linked accounts
web-account-link-failed-title = Linking did not work
web-account-link-failed-text = The link request has expired, was already used, or Discord did not answer. Nothing was changed. Start again from the linked accounts page.
web-account-link-taken-title = Already linked
web-account-link-taken-text = That Discord account is linked to another PolarSystems account.
web-account-link-already-title = Already linked
web-account-link-already-text = Your account is linked to a different Discord account. Unlink it first, then link the other one.

web-account-home-link = Linked accounts

## Linking game accounts
web-account-games-title = Game accounts
web-account-games-text = Link your Minecraft or Stormworks account to your Discord account. In the game, ask for a link code, then enter the 6-digit code here.
web-account-games-need-discord = Link your Discord account first. Game accounts are linked to the person behind your Discord account.
web-account-games-need-discord-link = Link your Discord account
web-account-games-list-title = Linked game accounts
web-account-games-none = No game accounts are linked yet.
web-account-games-line = { $platform }: { $account }, linked on { $since }
web-account-games-platform-minecraft = Minecraft
web-account-games-platform-stormworks = Stormworks
web-account-games-remove = Unlink
web-account-games-code = Link code
web-account-games-code-help = The 10 digits you got in the game.
web-account-games-code-bad = Enter the 10 digits from the game.
web-account-games-code-wrong = That code did not work. It may be wrong, used or expired. Ask for a new one in the game.
web-account-games-submit = Link game account
web-account-games-remove-title = Unlink a game account
web-account-games-remove-text = Unlink { $platform } account { $account } from your Discord account? You can link it again later with a new code.
web-account-games-remove-submit = Unlink
web-account-games-cancel = Cancel
web-account-games-back = Back to game accounts
web-account-games-unavailable-title = The game-server manager is not reachable
web-account-games-unavailable-text = Can't reach the game-server manager right now. Nothing was changed.
web-account-games-link = Game accounts

# Your data: summary, export and deletion.
web-account-data-title = Your data
# Args: $email.
web-account-data-text = We keep the account for { $email }: your name, email address, password (only as a hash), passkeys, authenticator app and recovery codes (only as hashes or encrypted), where you are signed in, the Discord account you linked, your roles, and a log of what you did on this site. Nothing is copied from PolarBot or the game servers; it is fetched when you ask for it.
web-account-data-retention = Accounts whose email address is never confirmed are deleted after 7 days. Ended sign-ins are deleted after 30 days, and log entries after 1 year. When you delete your account, its log entries keep only a pseudonymous ID.
web-account-data-export-link = Download my data
web-account-data-delete-link = Delete my account
web-account-export-title = Download my data
web-account-export-text = You get one JSON file with everything about your account, plus what PolarBot and the game-server manager store about your linked Discord account. It contains no password, code or secret. If PolarBot or the manager cannot be reached in time, that part of the file says so.
web-account-export-submit = Download
web-account-delete-title = Delete your account
web-account-delete-text = This deletes your account, passkeys, authenticator app, recovery codes, sign-ins and Discord link for good. It cannot be undone. We send a confirmation email to your address.
web-account-delete-email = Type your email address to confirm
web-account-delete-email-bad = That is not the email address of this account.
web-account-delete-unlink = Also unlink my game accounts
web-account-delete-submit = Delete my account
web-account-delete-cancel = Keep my account
web-account-delete-owner = Owner accounts cannot be deleted here. Ask the person who runs this site to remove the owner role first.
web-account-delete-unlink-failed = Your game accounts could not be unlinked because the game-server manager did not answer in time. Nothing was deleted, and some game accounts may already be unlinked. You can try again; unlinking twice does no harm. Or untick "Also unlink my game accounts" to delete your account anyway; your game accounts then stay linked.
web-account-delete-unlink-forbidden = A moderation action is active on one of your game accounts, so the link can't be removed. Nothing was deleted. Untick "Also unlink my game accounts" to delete anyway (the link stays).
web-account-deleted-title = Your account was deleted
web-account-deleted-text = Your account is gone and you are signed out. We sent a confirmation to your email address.
web-account-games-remove-forbidden = A moderation action is active on one of your game accounts, so the link can't be removed.

web-account-continue = Continue to your security settings

# GDPR
web-account-terms-accept = I accept the
web-account-terms-privacy = privacy policy
web-account-terms-and = and the
web-account-terms-terms = terms
web-account-terms-error = Tick the box to accept the privacy policy and the terms.
web-account-accept-title = Privacy policy and terms
web-account-accept-text = We changed the privacy policy or the terms, or you have not accepted them yet. Read them and accept to carry on.
web-account-accept-submit = Accept and continue

# home
# Args: $done, $total.
web-account-home-sec-line = Password, passkeys, authenticator app and recovery codes: { $done } of { $total } set up.
web-account-home-sec-title = Security
web-account-home-link-line = Your Discord account and your game accounts.
web-account-home-data-title = Your data
web-account-home-data-line = Download what we keep about you, or delete your account.
web-account-home-theme-title = Appearance
web-account-home-theme-light = Light
web-account-home-theme-dark = Dark
web-account-home-theme-system = System
web-account-sec-advanced = Advanced
