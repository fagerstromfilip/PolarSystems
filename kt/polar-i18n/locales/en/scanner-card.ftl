## scanner-card.ftl: owned by its phase 3 task (see the phase 3 plan, "Task 0 output: ownership").

## Modlog card for a flagged message (polarbot/src/scanner/card.rs). Field names are also
## used to read the card back, so they must stay unique.
scan-card-title = Flagged message · score { $score }
scan-card-field-action = Action
scan-card-field-author = Author
scan-card-field-channel = Channel
scan-card-field-message = Message
scan-card-field-content = Content
scan-card-field-reasons = Reasons
scan-card-field-domains = Domains (⚠ = risky)
scan-card-field-handled = Handled
scan-card-no-reasons = No single reason stands out
scan-card-action-log = Logged only
scan-card-action-del = Message deleted
scan-card-action-to = Message deleted, author timed out
scan-card-action-kick = Message deleted, author kicked
scan-card-action-ban = Message deleted, author banned
scan-card-action-hack = Hacked account: matching messages deleted
scan-card-action-hack-timeout = Hacked account: matching messages deleted, author timed out
scan-card-action-failed = ⚠ Failed: { $error }
scan-card-btn-yes = Scam
scan-card-btn-no = Not scam
scan-card-btn-undo = Undo
scan-card-btn-act = Delete & time out
scan-card-handled = Handled by { $moderator }: { $outcome }
scan-card-more-messages = { $count ->
    [one] 1 more flagged message from this author was deleted
   *[other] { $count } more flagged messages from this author were deleted
}

## Card buttons (polarbot/src/scanner/components.rs)
scan-btn-invalid = This button is no longer valid.
scan-btn-wrong-guild = This card belongs to another server.
scan-btn-already-handled = This card has already been handled.
scan-btn-outcome-yes = confirmed as scam
scan-btn-outcome-no = marked as not scam
scan-btn-outcome-blocked = added to the block list: { $domains }
scan-btn-outcome-lifted-timeout = timeout lifted
scan-btn-outcome-lifted-ban = ban lifted
scan-btn-outcome-nothing-to-undo = nothing to undo
scan-btn-outcome-failed = failed: { $error }
scan-btn-offer = Only a log was made. Delete the message and time out { $user }? { $link }
scan-btn-act-done = Message deleted and { $user } timed out.
