## web-mail.ftl: emails sent by the account site.

web-mail-footer = You got this email because of activity on your PolarSystems account.

web-mail-verify-subject = Confirm your email address
web-mail-verify-body =
    Your PolarSystems code is { $code }. It works for 15 minutes.

    You can also open this link: { $link }

    If you did not ask for this, ignore this email.

web-mail-reset-subject = Reset your password
web-mail-reset-body =
    Your PolarSystems code to reset your password is { $code }. It works for 15 minutes.

    You can also open this link: { $link }

    This only resets your password. If you did not ask for this, ignore this email and your password stays as it is.

web-mail-email-change-new-subject = Confirm your new email address
web-mail-email-change-new-body =
    Your PolarSystems code to confirm this email address is { $code }. It works for 15 minutes.

    You can also open this link: { $link }

    If you did not ask for this, ignore this email.

web-mail-email-change-old-subject = Your email address is being changed
web-mail-email-change-old-body =
    Someone asked to change the email address on your PolarSystems account.

    If this was you, there is nothing to do. If not, sign in and change your password: { $link }

web-mail-new-device-subject = New sign-in to your account
web-mail-new-device-body =
    Your account was signed in to from a new device: { $device }, near { $ip }.

    If this was you, there is nothing to do. If not, sign out that device and change your password: { $link }

web-mail-password-changed-subject = Your password was changed
web-mail-password-changed-body =
    The password on your PolarSystems account was changed.

    If this was not you, review your account now: { $link }

web-mail-factor-changed-subject = Your sign-in methods changed
web-mail-factor-changed-body =
    A passkey or authenticator app on your PolarSystems account was added or removed.

    If this was not you, review your account now: { $link }

web-mail-recovery-used-subject = A recovery code was used
web-mail-recovery-used-body =
    A recovery code was used to sign in to your PolarSystems account.

    If this was not you, review your account now: { $link }

web-mail-recovery-regenerated-subject = New recovery codes were made
web-mail-recovery-regenerated-body =
    New recovery codes were made for your PolarSystems account. The old ones no longer work.

    If this was not you, review your account now: { $link }

web-mail-account-deleted-subject = Your account was deleted
web-mail-account-deleted-body =
    Your PolarSystems account was deleted, as you asked.

    If this was not you, tell the owner as soon as you can. You can read how on this page: { $link }

web-mail-locked-subject = Sign-in to your account is paused
web-mail-locked-body =
    There were too many failed attempts to sign in to your PolarSystems account, so sign-in is paused for a while.

    If this was you, wait and try again. If not, review your account: { $link }

web-mail-signup-existing-subject = You already have an account
web-mail-signup-existing-body =
    Someone tried to create a PolarSystems account with this email address, but you already have one.

    If this was you, sign in here instead: { $link }
