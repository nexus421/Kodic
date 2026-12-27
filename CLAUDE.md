# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project state

Kodic (Kotlin Digital Identity Center, wordmark "µkodic.", spoken and technical name Kodic or `kodic`), a small self-hosted OpenID Connect provider that signs
people in with passkeys only (Kotlin, Ktor CIO, Exposed on SQLite, Yubico webauthn-server-core, Nimbus JOSE+JWT,
kotlinx.html). Status: in production, 1.0 follows after the test phase. The fat JAR with systemd is the recommended way, the Docker
image an offer for others that only CI runs. Until 1.0 breaking changes to config, behaviour and database are fine without compatibility code, but every break must be
announced (commit message, answer, docs).

[SECURITY.md](SECURITY.md) in the root is the policy for reporting vulnerabilities, [docs/security.md](docs/security.md) the
details. The German concept [docs/konzept.md](docs/konzept.md) is the source of every design decision, [docs/decisions.md](docs/decisions.md)
lists them in short. Reviews and audits do not report again what decisions.md and the "Known limits" of
[docs/security.md](docs/security.md) name as decided, a new decision goes there as one bullet. Read security.md before
changing security relevant code (OIDC endpoints, PKCE, sessions, passkeys, origin checks, CSP, keys, audit).

The user does git himself: never commit, push or create a repository unless asked.

## Commands

Use the Gradle wrapper.

```bash
./gradlew build shadowJar
```

```bash
./gradlew devRun
```

`devRun` starts Kodic on `http://localhost:18080` and a demo app on `http://localhost:18081`, data in `build/dev`.
The setup link for the first admin is in its output.

```bash
./gradlew playwrightInstall
./gradlew e2eTest
```

`e2eTest` runs `EndToEndTest` (tag `e2e`, excluded from `test`) in Chromium with a virtual passkey authenticator and
writes screenshots to `build/e2e`. JUnit silently skips test methods that do not return `Unit`, so write
`fun x(): Unit = testApplication { ... }`.

`./gradlew dockerImageTest` with `KODIC_DOCKER_IMAGE` runs `DockerImageTest` (tag `docker`, excluded from `test`) against
the Docker image with `deploy/docker-compose.yml`. It needs docker and runs in CI, see docs/development.md. A changed
route or form field of the first run has to be changed there too.

Dependencies are locked (`gradle.lockfile`). After a version change run `./gradlew dependencies --write-locks`.
Always the newest released version, checked on Maven Central. `./gradlew renderIcons` renders the PNG icons from
`static/icon.svg`.

The fat JAR is `build/libs/kodic.jar`. After changing dependencies or the Shadow config, check that
`unzip -p build/libs/kodic.jar META-INF/services/org.slf4j.spi.SLF4JServiceProvider` prints
`bayern.kickner.klogger.slf4j.KloggerServiceProvider`.

## Toolchain

- Kotlin 2.5.0, Gradle 9.9.4, Shadow 9.6.1, Ktor 3.6.3, Exposed 1.6.2, Yubico 2.10.1, Nimbus 10.11.1. Toolchain and
  target Amazon Corretto 25, no older Java target.
- Klogger 0.5.0 (with SLF4J provider) from `https://maven.kickner.bayern/releases`. KotNexLib is not used,
  `ResultOf2` is an own copy.
- `BuildConfig` (`VERSION`, `BUILD_TIME`) is generated into `build/` on every build, never commit it.

## Architecture

`Main.kt` parses the command (`serve`, `check`, `recover=<username>`, `rotate-key`) and wires everything into one
`web.Services` object (`createServices` takes a `clock` for tests). Packages: `config`, `db`, `user`, `passkey`,
`session`, `oidc`, `audit`, `notify`, `maintenance`, `web`, see docs/development.md.

Pages follow MVI without a framework: one POST per action, the route builds an intent (`AdminIntent`,
`AccountIntent`, `AppIntent`), a controller's `handle()` does the work and returns an `Outcome`, then Post/Redirect/Get and a view
function that renders a state object and decides nothing. `kodic.js` sets `data-state` on the scene, CSS draws it.

Security invariants, keep them when adding code:

- Every state-changing POST checks `isSameOrigin` (except `/token`), admin actions go through `adminPost`, which also
  checks the role. Keep `Referrer-Policy: same-origin`, `no-referrer` makes browsers send `Origin: null`.
- Never `unsafe {}` or raw HTML in kotlinx.html, never `innerHTML` in JavaScript, no inline scripts (CSP).
  Notices after a redirect go through the fixed `?notice=` keys in `web/Layout.kt`, never text in the URL.
- Tokens, codes, sessions, invites and client secrets are stored only as SHA-256 hashes. Never log or audit tokens, codes, links or
  secrets. Audit entries go through `AuditLog.record`.
- An unknown client or redirect URI never causes a redirect. Redirect URIs match exactly.
- PKCE: `plain` is never accepted, a client with `pkce: true` or without secret always needs `S256`.
- Every app change (`appPost`), every role change (`/admin/users/{id}/role`), every passkey added on the account page
  and every other way to a new admin passkey (passkey link for an admin, admin invite) redeems a one-time passkey
  confirmation of the same session. Groups are chosen from the known groups, never typed into an app form.
- An app with `alwaysPasskey` gets a code only when the session's `auth_time` is at most 60 seconds old, never because of
  anything in the request. Nothing but a passkey sign-in or a redeemed invite may create a session.
- A signing key file that cannot be read is an error, never a reason to create a new key.

## Code style

Same conventions as Dirl and [DemoAiProject](https://github.com/nexus421/DemoAiProject): `.not()` instead of `!`,
small `if`s without braces, `runCatching` by default, expected outcomes as `ResultOf2` and sealed types instead of
exceptions, injectable `clock`, `staticLog` with `private const val TAG` in top-level code and receiver helpers in
classes, KDoc on every public declaration. No em dashes, no en dashes and no semicolons in prose (README, KDoc,
comments, UI strings). Code, KDoc, comments and docs are English, the concept stays German.

UI: page building blocks (`respondAuthPage`, `respondAppPage`, `card`, `badge`, `chip`, `field`, `iconButton`) are in
`web/Layout.kt`, styles in `static/kodic.css` (dark only, CSS variables). Check new pages in the browser at desktop
and phone width (the e2e test takes screenshots of both). Motion only on the sign-in pages, always off with
`prefers-reduced-motion`. Green, yellow and red are kept for status. Icons only where they carry meaning, Material
Symbols Rounded path data in `web/Icons.kt`.

Keep the README short: no implementation details there, they belong into docs/. Update docs/ and KDoc in the same
change as the code.
