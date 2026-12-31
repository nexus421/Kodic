# Decisions

Short list of what was decided and why. Reviews do not report these again. The reasoning in full is in the
[concept](konzept.md) (German).

- **Passkeys only.** No passwords, mail, SMS or TOTP. Recovery is a passkey link from an admin or `recover` on the
  server.
- **No mail and no SMTP.** Invites are links the admin passes on. `email_verified` is set by the admin.
- **PKCE `S256` by default**, optional only for confidential clients that cannot do it. Public clients always need
  it. A verifier without challenge is rejected.
- **Apps are managed in the UI**, stored in the database, no dynamic registration. Kodic generates the secret, shows
  it once and keeps only its hash. Every app change needs a fresh passkey (step-up), because without a consent page
  a foreign redirect URI would hand out sign-ins silently. Groups are picked from the existing ones, never typed.
- **Admins are equal.** The first account is an admin, invites are users unless the admin ticks the role, any admin
  can make a user an admin or take the role back with a fresh passkey. Nobody changes his own role, the last active
  admin stays. The admin role is no group: groups only decide about apps.
- **Step-up also guards the way to a new passkey**: everyone who adds one to the own account, a passkey link for an
  admin and an admin invite. A new passkey signs in and passes every later step-up, so a session alone must not be
  able to create one. The invite and passkey link forms always ask, the server only insists where admin rights are at
  stake. The price: who lost the device with the passkey and has only an open session left needs a passkey link from
  an admin, Kodic cannot tell that case from a thief.
- **No step-up for groups, profiles and passkey links of normal users.** A stolen admin session or an unlocked
  computer can use them to get into the apps. Accepted: locking the computer is the user's job, and more
  confirmations would only be in the way.
- **`prompt=login` and `max_age` are requests, not a guarantee.** They travel in the browser's address, so whoever
  has the session can remove them. Kodic cannot notice that. An app that insists on a fresh sign-in checks
  `auth_time` in the ID token, which Kodic always sends, or the admin ticks the next point for it.
- **"Always ask for the passkey" per app**, off by default. The app gets a code only when the last passkey sign-in is
  at most 60 seconds old, `prompt=none` always ends with `login_required`. It depends only on what the server knows,
  so it works for apps that never look at `auth_time`. A time instead of a one-time proof per app: the sign-in time is
  already in the session, every sign-in replaces the old session, and two tabs or a reload just work. Accepted for
  that: within the 60 seconds a sign-in for another app counts too. The 60 seconds are fixed, they only cover the way
  back from the login page. Kodic cannot end the session the app keeps itself.
- **Groups** as plain names per user, `groups` claim with scope `groups`, `allowedGroups` per client. No custom
  claims beyond that.
- **Only the claims Kodic keeps**: `sub`, `preferred_username`, `name`, `email`, `email_verified`, `groups`. Scope
  `profile` returns `name` and `preferred_username`, none of the other profile claims (birthdate, gender, picture and
  so on). OIDC Core 5.4 makes scope claims voluntary, the conformance suite only warns about it.
- **ID token and `/userinfo` carry the same claims**, built by one function. Many apps read only the ID token and
  never call `/userinfo`, and Keycloak, Authelia and Pocket ID do the same. The spec allows it, the conformance suite
  warns that `email` appears in the ID token without being asked for there.
- **`acr` "phr" and `amr` `["pop", "mfa"]` in every ID token**, because every session starts with a passkey and user
  verification. "phr" (phishing-resistant, OpenID EAP ACR values), not "phrh", since synced passkeys are not bound to
  hardware. Apps can check that a passkey was used. Requested `acr_values` change nothing, there is only one level.
  Not in `/userinfo`, they describe the sign-in and not the user.
- **No `claims` parameter, no request objects.** Discovery says so, `claims` and the other optional parameters are
  ignored and the sign-in goes on. Apps get what their scopes allow.
- **Session 12 hours, at most 24.** One passkey tap a day is cheap, a long session is not.
- **Fixed values** for token, code and link lifetimes and the rate limit. One knob less to set wrong.
- **No refresh tokens in v1.** Web apps keep their own sessions. Can come later when an app needs them.
- **No back-channel logout, no consent screen, no avatars, no theming, no background image.** Initials instead of
  pictures.
- **Signing keys rotate every 90 days**, published two days ahead, old key one day. Protects old backups.
- **No encryption at rest.** The database holds only hashes and public keys. A passphrase would have to be typed at
  every restart or lie next to the file.
- **SHA-256 for token hashes.** 256 bit random tokens, PKCE needs SHA-256 anyway. SHA-512 would add nothing.
- **Audit log as `jsonl`**, one file per month, filtered while reading. Simpler than a table for a few thousand
  lines.
- **Libraries**: Yubico `webauthn-server-core` (high-level API, mature), Nimbus JOSE+JWT (standard on the JVM, used by
  Spring Security), own OIDC endpoints (five endpoints, each with route tests), Exposed DSL
  on SQLite.
- **Build like Dirl**: Shadow, lockfile, Klogger with SLF4J provider, own `ResultOf2` instead of KotNexLib. Java 25
  and newer only, always the newest released versions.
- **UI**: server-rendered kotlinx.html, one script for passkeys and states, animations only in CSS and only on the
  sign-in pages, strict CSP. Material Symbols Rounded as inline SVG where icons carry meaning.
- **Pages show times in the browser's zone**, which `kodic.js` sends in a cookie. The server renders with it, so days
  and times are right without rewriting the page in the browser. The first page after a change of the zone still
  shows the old one. Stored data, webhooks and the console do not depend on it.
- **Version and build time are for signed-in users only**, at the bottom of their pages like in Dirl. Nothing that
  Kodic answers before the sign-in names them, so an attacker does not read off which known holes an old version has.
  The addresses of stylesheet and script carry a hash of the content instead of the build time.
- **Design "Horizont"**: Dirl colours (blue, cyan, violet), wordmark "µkodic." that writes itself, icon "k.", success
  in violet. The small raised µ rises in last and says tiny and simple. It is only part of the wordmark, name and
  code stay Kodic and `kodic`. Green and red stay for status. A night sky with twinkling stars over the horizon, no space theme.
  Every animation of the passkey button shows a state: a ring counts down the passkey dialog, it tears on an error,
  on success the sun rises behind the horizon, melts into the button and lifts it off. On phones the button sits on
  the horizon within thumb reach.
- **Passkey dialog timeout 60 s**, sent with every ceremony, so the countdown ring matches what the browser does.
  The server keeps a ceremony 5 minutes, one running registration per account or invite: a new start ends the
  older one.
- **Client address always from `X-Forwarded-For`** (last entry), no switch. Kodic speaks plain HTTP and the issuer
  must be https, so a proxy always sits in front. The port is reachable for the proxy alone. The former
  `trustForwardedHeaders` was removed after 0.3.0: switched off behind a proxy it made all visitors share one rate
  limit.
- **`Referrer-Policy: same-origin`**, not `no-referrer`: with `no-referrer` browsers send `Origin: null` on form posts
  and the origin check would reject them.
- **The logout page allows the app's registered target in `form-action`**: browsers apply `form-action` to the
  redirect after the post, without it RP-initiated logout could not return to the app. For a native app's own scheme
  (`com.example.notes:/logout`) the scheme alone is allowed, Chrome does not match such an address with a host.
- **SQLite transactions stay deferred**, no `transaction_mode=IMMEDIATE`. It would make every page and `/healthz` wait
  for each writer and cut the read throughput under load to about half or less. Instead redeeming a code starts with
  its write, then SQLite waits for another writer. A transaction that reads first is repeated twice after a short
  pause. If the database stays busy, the visitor gets a short page with 503, an app the same as JSON.
- **A database without a column the new version needs** ends with exit 1 and a stack trace, not with 78. The release
  notes name the column, a check of its own is not worth it before 1.0.
- **`id_token_hint` alone does not lead back to the app once its signing key was rotated out.** The user is signed out
  and stays at Kodic. An app that sends `client_id` as well is not affected.
- **The same code sent twice at the very same moment** can leave the first token valid when the replay is handled before
  that token is stored. That token still went only to a request with the right client and PKCE verifier.
- **Conformance suite by hand, not in CI.** The hosted OpenID suite needs an interactive passkey login. CI covers
  the endpoints with route tests instead, and every finding of the suite gets one.
- **`/userinfo` takes the access token only from the `Authorization: Bearer` header**, not from a form body (RFC
  6750 section 2.2 makes the body optional, OIDC recommends the header). Tokens in a body end up in logs and proxies
  more easily, and common client libraries use the header. The conformance suite only warns about it.
- **The fat JAR with systemd is the recommended way, the Docker image an offer** for hosts that run everything in Docker.
  It changes nothing in Kodic: no environment variables for the config, no proxy and no TLS in the compose file. The
  author does not run it himself, so CI tests it on every push.
- **With Docker the data is in a named volume**, not in a directory next to the compose file. The volume takes owner and
  mode from the image, so nobody has to create a directory for UID 10001 first.
- **The image is built from the released JAR**, not from source, and its base is not pinned in the Dockerfile. A daily
  rebuild brings security updates of Corretto and Amazon Linux to the latest release only.
- **A Docker problem never holds back a release.** The JAR is attached first, the image job tests and pushes afterwards.
- **Releases carry only the JAR and its sum.** The systemd unit and the example config are downloaded from `master`,
  which matches the latest release, the same as in Dirl.
- **The unit hands the config over on standard input** (`StandardInput=file:`, `config=-`), not with
  `LoadCredential`. The credentials directory needs a mount that an unprivileged LXC or Incus container without
  nesting does not allow, and Kodic then found no config. Standard input keeps `DynamicUser` and a config only root
  can read, and runs everywhere.
- **The docs describe Kodic only.** They say what Kodic needs from its surroundings (a reverse proxy with TLS, for
  example), never how to set up other tools or apps. Such instructions would have to follow every change over there.
- **Apache License 2.0**, not MIT: the NOTICE file with the author has to travel with every copy, the name "Kodic"
  is not licensed with the code, and contributors grant a patent license.
