# Review Decisions

Record of decisions made while working through reviews and analyses.
Check here before raising a point again.

## 2026-12-14 – Passkey links cannot be revoked, revoke reports success for nothing
- Source: private review "Kodic-pruefung-2026-12-14", points S1 and C4
- Location: src/main/kotlin/bayern/kickner/kodic/user/InviteService.kt:104, src/main/kotlin/bayern/kickner/kodic/web/Controllers.kt:121
- Decision: implemented (reduced)
- Reason: A new passkey link now ends the older open one of the same account, which is enough to revoke a link that
  went to the wrong person. Revoke reports "invite-not-found" when nothing was revoked. Not done, on purpose for a
  small homelab: deleting open links on redeem and on disable, and listing open passkey links in the UI. A misused
  link still shows up as PASSKEY_ADDED in the audit log and the webhook.
