# Review Decisions

Record of decisions made while working through reviews and analyses.
Check here before raising a point again.

## 2026-12-14: Passkey links cannot be revoked, revoke reports success for nothing
- Source: private review "Kodic-pruefung-2026-12-14", points S1 and C4
- Location: src/main/kotlin/bayern/kickner/kodic/user/InviteService.kt:104, src/main/kotlin/bayern/kickner/kodic/web/Controllers.kt:121
- Decision: implemented (reduced)
- Reason: A new passkey link now ends the older open one of the same account, which is enough to revoke a link that
  went to the wrong person. Revoke reports "invite-not-found" when nothing was revoked. Not done, on purpose for a
  small homelab: deleting open links on redeem and on disable, and listing open passkey links in the UI. A misused
  link still shows up as PASSKEY_ADDED in the audit log and the webhook.

## 2026-12-14: Disabling a user does not revoke access tokens
- Source: private review "Kodic-pruefung-2026-12-14", point S2
- Location: docs/security.md:21, src/main/kotlin/bayern/kickner/kodic/user/UserRepository.kt:157
- Decision: implemented (docs only)
- Reason: Tokens and codes are already rejected while the user is disabled. Re-enabling within the 60 minute token
  lifetime makes them valid again, which is harmless for a homelab. The docs and KDoc now say "rejected while
  disabled" instead of "revoked".

## 2026-12-14: Account page shows foreign audit data
- Source: private review "Kodic-pruefung-2026-12-14", point S3
- Location: src/main/kotlin/bayern/kickner/kodic/web/AccountRoutes.kt:31
- Decision: implemented
- Reason: The account page now shows only entries since the account was created, so a reused username does not see
  the history of the deleted account. Admin actions on the account stay visible, so users know when their account
  was changed, but without the admin's address.

## 2026-12-14: Broken surrogate in a label loses the audit entry
- Source: private review "Kodic-pruefung-2026-12-14", point S4
- Location: src/main/kotlin/bayern/kickner/kodic/audit/AuditLog.kt:147
- Decision: implemented
- Reason: Files.writeString throws on an unpaired surrogate (for example an emoji cut in half by take(64)), so the
  entry was lost while the action went through. The line is now written as UTF-8 bytes, which turn a broken
  surrogate into "?". Cutting labels at code point borders was left out, the fix makes it unnecessary.

## 2026-12-14: Redirect URI scheme check is case sensitive
- Source: private review "Kodic-pruefung-2026-12-14", point C3
- Location: src/main/kotlin/bayern/kickner/kodic/oidc/ClientRepository.kt:290
- Decision: implemented
- Reason: "HTTP://host/cb" passed as a custom scheme and skipped the https rule. Schemes are now compared in
  lowercase, and javascript, data, vbscript and file are rejected. Custom schemes of native apps stay allowed.

## 2026-12-14: Audit log read whole into memory, page number overflow
- Source: private review "Kodic-pruefung-2026-12-14", points S5 and C1
- Location: src/main/kotlin/bayern/kickner/kodic/audit/AuditLog.kt:152-177
- Decision: implemented (reduced)
- Reason: Only signed-in users can grow the log (anonymous visitors cannot), which is acceptable for a homelab.
  The page number is capped so a huge page no longer throws (C1). Reading the log line by line and a rate limit
  on /authorize were left out, the memory limit is listed under "Known limits" in docs/security.md.

## 2026-12-14: Passkey registrations without a quota
- Source: private review "Kodic-pruefung-2026-12-14", point S7
- Location: src/main/kotlin/bayern/kickner/kodic/passkey/PasskeyService.kt:98, src/main/kotlin/bayern/kickner/kodic/passkey/CeremonyStore.kt
- Decision: implemented (reduced)
- Reason: A new registration start ends the running one of the same account or invite, so one user can no longer
  fill the shared store and push out other people's invites. Left out: a maximum number of passkeys per account
  and the 1023 byte credential ID limit (WebAuthn level 3 section 7.1 step 25, a SHOULD). Real authenticators
  stay far below it, only a forged authenticator with an own account could send longer IDs.

## 2026-12-14: Audit log can fill the disk
- Source: private review "Kodic-pruefung-2026-12-14", point S8
- Location: src/main/kotlin/bayern/kickner/kodic/passkey/PasskeyRepository.kt:87, src/main/kotlin/bayern/kickner/kodic/web/Controllers.kt:47
- Decision: implemented (reduced)
- Reason: Filling the disk needs a signed-in user and tens of millions of requests, unrealistic for a homelab.
  Only the logic error was fixed: renaming a passkey to the same label is no change and writes no audit entry.
  No daily budget, disk reserve or rate limit for account posts.

## 2026-12-14: trustForwardedHeaders off behind a proxy shares one rate limit
- Source: private review "Kodic-pruefung-2026-12-14", point S6
- Location: docs/deployment.md:44, docs/configuration.md:50, src/main/kotlin/bayern/kickner/kodic/Main.kt:282
- Decision: implemented (docs only)
- Reason: The docs advised switching the setting off when Kodic is reachable without the proxy. Behind a proxy that
  makes every visitor share the proxy's address, so one anonymous client could lock everyone out. The docs and the
  start warning now say to keep it on and make the port reachable for the proxy only.

## 2026-12-14: Remove trustForwardedHeaders
- Source: follow-up of point S6 of private review "Kodic-pruefung-2026-12-14"
- Location: src/main/kotlin/bayern/kickner/kodic/config/AppConfig.kt, src/main/kotlin/bayern/kickner/kodic/web/CallSupport.kt:46
- Decision: implemented (breaking config change)
- Reason: Kodic needs a proxy in every real setup (plain HTTP, https issuer), so the switch had no safe use and its
  wrong setting locked everyone out. The address always comes from X-Forwarded-For, the start warning for a
  non-loopback host stays. A config that still has the key fails to start with exit code 78.

## 2026-12-14: Signature counter can go down, max_age=0 within the same millisecond
- Source: private review "Kodic-pruefung-2026-12-14", points C6 and C7
- Location: src/main/kotlin/bayern/kickner/kodic/passkey/PasskeyRepository.kt:102, src/main/kotlin/bayern/kickner/kodic/oidc/AuthorizationService.kt:132
- Decision: rejected
- Reason: Yubico already rejects a counter that does not grow (validateSignatureCounter, on by default), C6 is only
  a race between two parallel logins with the same counting authenticator. Synced passkeys always send 0. C7 needs
  a session created in the same millisecond, the user did sign in just then. Neither is worth code here.

## 2026-12-14: Long email throws, issuer with uppercase host or default port passes check
- Source: private review "Kodic-pruefung-2026-12-14", points C8 and C10
- Location: src/main/kotlin/bayern/kickner/kodic/user/UserRepository.kt:196, src/main/kotlin/bayern/kickner/kodic/config/ConfigLoader.kt:69
- Decision: implemented
- Reason: An email over 254 characters now gets the normal "invalid email" message instead of an exception from
  Exposed. The config check rejects an issuer with an uppercase host or the default port, which would pass and
  then fail every origin check, because browsers send the origin lowercase and without the default port. The
  varchar columns stay: SQLite ignores their length, but Exposed enforces it as a last limit.

## 2026-12-14: Used codes deleted after 60 s, late replay revokes nothing
- Source: private review "Kodic-pruefung-2026-12-14", point C2
- Location: src/main/kotlin/bayern/kickner/kodic/maintenance/CleanupJob.kt:53
- Decision: implemented
- Reason: The cleanup deleted used codes at their 60 second expiry, so a later replay was "unknown" and neither
  revoked the first token nor reached the audit log. Used codes now stay as long as an access token lives.

## 2026-12-14: Passkey link audits the raw label
- Source: private review "Kodic-pruefung-2026-12-14", point C5
- Location: src/main/kotlin/bayern/kickner/kodic/web/InviteRoutes.kt:71
- Decision: implemented
- Reason: Audit and webhook got the label as typed, the database the cleaned one (64 characters). Both now use
  cleanPasskeyLabel, so log and account page show the same name.

## 2026-12-14: Pre-release libraries at runtime
- Source: private review "Kodic-pruefung-2026-12-14", point C9
- Location: build.gradle.kts, gradle.lockfile
- Decision: implemented
- Reason: Yubico's range httpclient5 [5.0.0,6) resolved to 5.7-beta1 with httpcore5 5.5-beta4. The build now rejects
  pre-release versions, the rewritten lock has httpclient5 5.6.6 and httpcore5 5.4.4. Rewriting the lock also moved
  Jackson from 2.23.0 to 2.23.1. No CI grep, the build rule is enough.

## 2026-12-14: Docs and KDoc out of date
- Source: private review "Kodic-pruefung-2026-12-14", point C11
- Location: .gitignore:2, deploy/kodic.service:17, src/main/kotlin/bayern/kickner/kodic/config/AppConfig.kt:15, OAuthError, ClientError, UserError, PasskeyError, KodicEvent
- Decision: implemented
- Reason: The config no longer holds client secrets (apps live in the database), the key file is signing-keys.json.
  The OAuthError factories, the error cases and the webhook events got one line of KDoc each, as CLAUDE.md asks.

## 2026-12-14: Hardening: sessions after passkey removal, webhook over http, silent key reload failure
- Source: private review "Kodic-pruefung-2026-12-14", section 5 (hardening)
- Location: src/main/kotlin/bayern/kickner/kodic/web/Controllers.kt:53, src/main/kotlin/bayern/kickner/kodic/config/ConfigLoader.kt:60, src/main/kotlin/bayern/kickner/kodic/oidc/SigningKeys.kt:132
- Decision: implemented
- Reason: Removing a passkey (often a lost device) now ends every other session of the account. The webhook URL must
  be https except for localhost, the API key travels in a header. A key file that changed but cannot be read is
  logged once and retried, instead of being remembered as loaded and ignored without a word.

## 2026-12-14: Hardening not done
- Source: private review "Kodic-pruefung-2026-12-14", section 5 (hardening)
- Location: various
- Decision: rejected
- Reason: Low value for a small homelab. PKCE hint set by anonymous /authorize calls (only a misleading hint for the
  admin), file permissions outside systemd (the unit sets them), Chromium with system packages in the release job,
  429 answers not audited, no length limit for nonce and state (needs a session), control characters in passkey
  labels (own account only), and same-site neighbour hosts telling whether someone is signed in or an admin.

## 2026-12-14: Broken key file quotes private key material in the log
- Source: found while working on the hardening of private review "Kodic-pruefung-2026-12-14"
- Location: src/main/kotlin/bayern/kickner/kodic/oidc/SigningKeys.kt:204
- Decision: implemented
- Reason: The JSON parser quotes the file after "JSON input", and the start aborts with that message, so a cut
  signing-keys.json put part of a private key into the journal. The read error now ends before "JSON input", as
  ConfigLoader already does for the config.

## 2026-12-14: A stolen admin session adds its own passkey and passes the step-up
- Source: private review "Kodic-pruefung-2026-12-14", point N1 (reproduced here with an end-to-end test)
- Location: src/main/kotlin/bayern/kickner/kodic/web/AccountRoutes.kt, AdminRoutes.kt, Controllers.kt, AppViews.kt, static/kodic.js
- Decision: implemented
- Reason: A session alone could add a passkey to an admin account (account page, passkey link, admin invite) and then
  confirm app and role changes with it, which broke the promise in docs/security.md. These three ways now need a
  passkey confirmation of the same session. The invite and passkey link forms always ask, the server insists only
  for admin rights. An end-to-end test lets a second browser with the copied cookie try it and fail.

## 2026-12-14: Avatar size blocked by the own CSP
- Source: private review "Kodic-pruefung-2026-12-14", point N7 (reproduced here in Chromium)
- Location: src/main/kotlin/bayern/kickner/kodic/web/Layout.kt:228, src/main/resources/static/kodic.css
- Decision: implemented
- Reason: The avatar set its size in a style attribute, which style-src 'self' blocks: the profile avatar was 34 px
  instead of 68 px and every page logged CSP violations. The size is a CSS class now, the CSP stays strict.

## 2026-12-14: Token rate limit counts the app server's address
- Source: private review "Kodic-pruefung-2026-12-14", point N4 (not proven)
- Location: src/main/kotlin/bayern/kickner/kodic/web/OidcRoutes.kt:98
- Decision: rejected
- Reason: Only availability, for one minute, and only if an app passes codes from forged callbacks to /token without
  checking state first. Good OIDC libraries do not. Not worth moving the limit for a homelab.

## 2026-12-14: Environment dependent points of the review
- Source: private review "Kodic-pruefung-2026-12-14", points N2, N3, N5, N6 (not proven)
- Location: web/CallSupport.kt:47 (N2), the session cookie parsing of Ktor (N3), oidc/SigningKeys.kt (N5), gradle.lockfile (N6)
- Decision: N2, N3, N6 rejected, N5 implemented (see the entry on the review of the review commits below)
- Reason: N2 needs a proxy that appends its own X-Forwarded-For line instead of extending the existing one. N3 needs
  a browser that stores a cookie name with control characters, a proxy that passes it and a foreign site under the
  same parent domain. N6 needs someone other than the author to write to maven.kickner.bayern. N5 is covered: an
  unreadable key file is logged and retried now.

## 2026-12-14: Review of the review commits, two gaps
- Source: own review of the commits since v0.3.0, both reproduced with throwaway tests
- Location: src/main/kotlin/bayern/kickner/kodic/web/Controllers.kt (SetAdmin), src/main/kotlin/bayern/kickner/kodic/oidc/SigningKeys.kt (rotateIfDue)
- Decision: implemented
- Reason: A passkey link created without step-up for a normal user still worked after the user was made an admin,
  so it gave an admin passkey without step-up. Granting the admin role now deletes the user's open links. And a
  key file written by rotate-key that the server could not read was overwritten by the server's next scheduled
  rotation, losing the new key. The rotation now waits, warns once and goes on when the file can be read again.

## 2026-12-14: Second review of the day's commits, points not worth a change
- Source: own review of the commits of 2026-12-14 (points 1, 2, 4, 5, 6 proven with throwaway tests, 7 from the code)
- Location: web/Controllers.kt:56 (1), web/AccountRoutes.kt passkey finish (2), web/Controllers.kt:48 (4),
  audit/AuditLog.kt:157 (5), build.gradle.kts:30 (6), oidc/SigningKeys.kt:121 (7)
- Decision: rejected
- Reason: (1) A stolen session of a normal user can add its own passkey, remove the owner's and so sign the owner
  out everywhere. Normal users add passkeys without step-up by decision, so a stolen session already owns the
  account, ending other sessions on removal only makes that faster and helps with a lost device. (2) A registration
  started before a promotion to admin can still be finished after it without step-up. Needs the promotion within the
  5 minutes of the ceremony and a stolen session at that moment. (4) Renaming a passkey to blanks stores "Passkey"
  but audits an empty label. (5) A page number past the end lands on one empty page when the total fills whole
  pages. (6) The pre-release filter misses SNAPSHOT, eap, dev, CR, preview and pre, the lockfile and the update
  check catch those. (7) While a rotation waits for an unreadable key file it generates and drops one RSA key per
  minute. All cosmetic or far fetched for a homelab.

## 2026-12-20: Forced sign-in can be removed from the address, a session adds its own passkey
- Source: own analysis, both reproduced with throwaway tests
- Location: src/main/kotlin/bayern/kickner/kodic/oidc/AuthorizationService.kt (decide), src/main/kotlin/bayern/kickner/kodic/web/AccountRoutes.kt
- Decision: implemented, replaces points (1) and (2) of "Second review of the day's commits" as far as adding passkeys goes
- Reason: prompt=login and max_age can be removed by whoever has the session, and many apps never check auth_time. An
  app can now be set to always ask for the passkey, which depends only on the sign-in time on the server. That alone
  would not hold: a stolen session of a normal user could add its own passkey and sign in freshly with it. So every
  user now confirms with an existing passkey before adding one. Still accepted: a stolen session can remove passkeys
  except the last, and a stolen admin session can create passkey links for normal users.

## 2026-12-22: Two sign-ins at the same moment, one ended in a 500
- Source: private review of 2026-12-22, point F1, reproduced on a real disk (20 of 40 pairs without the fix, 0 with it)
- Location: oidc/CodeRepository.kt (redeem), db/Database.kt, web/FailureAnswer.kt, web/KodicModule.kt
- Decision: implemented
- Reason: redeem read the code before it wrote. SQLite refuses the write of such a transaction at once while another
  one writes, the busy timeout does not apply. The update comes first now and waits. Other transactions that read
  before they write are repeated after a short pause. If the database stays busy, the answer is a 503 with a short
  text, any other failure a 500 without the error text, which only goes to the log. Accepted: four or more admins
  changing something at the same moment can still see the busy answer.

## 2026-12-22: Signing out did not lead back into a native app
- Source: private review of 2026-12-22, point F2, reproduced in Chromium 149 and 161
- Location: src/main/kotlin/bayern/kickner/kodic/web/KodicModule.kt (allowFormTarget)
- Decision: implemented
- Reason: the review took this for a limit of Chrome. But the logout page never allowed a target without a host, and
  Chrome does not match an own scheme with one. The scheme alone works, other schemes stay blocked.

## 2026-12-22: The copy button could say "Copied" for good
- Source: private review of 2026-12-22, point F6
- Location: src/main/resources/static/kodic.js (copy)
- Decision: implemented
- Reason: a second click within two seconds took "Copied" for the original text and put it back afterwards.

## 2026-12-22: Missing column, old id_token_hint, the same code twice at once
- Source: private review of 2026-12-22, points F3, F4 and F5, all reproduced with the JAR
- Location: Main.kt, oidc/Claims.kt (audienceOfIdTokenHint), oidc/TokenService.kt
- Decision: rejected, listed in decisions.md
- Reason: (F3) Only an update with a new column is affected and the release notes name it. (F4) Only an app that sends
  no client_id, one day after its key was retired, and the user is signed out anyway. (F5) The first token stayed
  valid in 1 of 30 tries, it went to a request with the right client and PKCE verifier. A fix would rebuild the token
  issue.

## 2026-12-22: Docs and KDoc that disagreed with the code
- Source: private review of 2026-12-22, doc corrections for Kodic
- Location: CLAUDE.md, docs/configuration.md, docs/security.md, docs/konzept.md, four KDoc comments
- Decision: implemented
- Reason: the rate limit covers the passkey confirmation too, both maintenance jobs run every minute, Kodic is in
  production, an app without secret and PKCE is refused when saving. Texts only.
