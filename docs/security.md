# Security

Kodic decides who may enter every app behind it. This page says what it protects, how, and what is left to you.

## What Kodic does

- **Passkeys only.** Discoverable WebAuthn credentials with user verification (fingerprint, face, PIN). Nothing to
  phish, nothing to reuse. The browser binds every passkey to the issuer's host.
- **Authorization code flow with PKCE `S256`**, required by default. `plain` is always rejected. An app without PKCE
  needs a secret and `"pkce": false`, a challenge it sends anyway is still checked. A verifier without challenge is
  rejected (downgrade).
- **Codes** live 60 seconds and work once. A replayed code revokes every token issued with it and is logged.
- **Redirect URIs** match exactly. An unknown client or redirect URI gets an error page, never a redirect.
  `iss` is part of every authorization response (RFC 9207).
- **Tokens are stored as SHA-256 hashes only**: sessions, codes, access tokens, invites. A copy of the database holds
  no usable token. Access tokens are opaque and revoked at once when a user is disabled or deleted.
- **Sessions** last 12 hours by default, at most 24, and are replaced on every login (no session fixation). The
  cookie is `__Host-kodic_session`, `Secure`, `HttpOnly`, `SameSite=Lax`.
- **Every form post and passkey call** must carry the issuer's `Origin` (CSRF protection).
  `Referrer-Policy: same-origin` keeps browsers sending it.
- **Strict Content Security Policy**: own scripts and styles only, no inline script, no framing, forms only to Kodic
  (the logout page additionally to the one registered target of the app).
- **Rate limit**: 20 attempts per minute and client address on login, invite and token endpoints.
- **Signing keys** (RSA 3072, RS256) rotate every 90 days, published two days ahead, the old key stays one day.
  `rotate-key` replaces the key at once.
- **Audit log** of sign-ins, passkey changes, admin actions, key changes and problems, 90 days. Failed sign-ins are
  bundled per window and reported by webhook.
- **Logs and webhooks never contain** tokens, codes, secrets or links. Two links are written to the log on purpose:
  the setup link of the first start and the link of `recover`, both only on the server.
- **Client secrets** are compared in constant time and never appear in messages.
- The WebAuthn user handle is a random UUID, no personal data on the authenticators.

## What Kodic does not do

- **No encryption at rest.** The database holds hashes and public passkey keys only. The secrets are the signing
  keys and the client secrets in the config, protected by file permissions and the systemd sandbox. Use an encrypted
  disk if your host offers one.
- **No mail**, so no verification of addresses. `email_verified` is what the admin ticks. Apps that link accounts by
  mail trust it, only tick it for addresses you know.
- **No refresh tokens and no back-channel logout.** Signing out at Kodic ends the Kodic session, not the sessions
  apps keep themselves.
- **No step-up for admin actions.** A stolen admin session can act as admin until it ends (12 hours by default).

## What you should do

- Run Kodic behind a TLS reverse proxy and bind it to loopback (the default).
- Keep `config.json` readable for root only (the systemd unit hands Kodic a read-only copy).
- Give every user at least two passkeys on different devices.
- Use long random client secrets, at least 32 characters (Kodic refuses shorter ones).
- Back up `dataDir` and treat the backup like the original, see [Deployment](deployment.md#backups).
- Watch the activity page and the webhook for failed sign-ins, denied access and replayed codes.

## Known limits

- One process, one SQLite file. No high availability by design.
- Quantum computers would threaten RSA and the elliptic curves of passkeys, but signatures only matter at the moment
  they are checked. SHA-256 stays strong enough. Kodic will follow once browsers and apps support quantum-safe
  signatures.

## Reporting a vulnerability

Please report security problems privately, see [SECURITY.md](../SECURITY.md).
