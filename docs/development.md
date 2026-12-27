# Development

## Build and run

```bash
./gradlew build shadowJar
```

The fat JAR is `build/libs/kodic.jar`. Toolchain: Kotlin 2.5.0, Gradle 9.9.4, Shadow 9.6.1, Amazon Corretto 25
(Gradle downloads it when missing), bytecode for Java 25. Klogger comes from `https://maven.kickner.bayern/releases`.

```bash
./gradlew devRun
```

starts Kodic on `http://localhost:18080` and a small demo app on `http://localhost:18081` (data in `build/dev`).
The first start prints the setup link. The demo app signs in with PKCE and shows the claims, and has a sign-out
link. `devRun` adds the demo app (public, PKCE) and a second app `family-only` (PKCE optional, only group `family`) to
the database for trying groups. Further apps are added under Admin › Apps.

## Tests

```bash
./gradlew test
```

Unit and route tests: config, OIDC flow, PKCE per client, groups, claims, signing key rotation, audit log,
webhook retries, invites, the admin and account actions, the pages and the command line parsing. Route tests host
the Ktor module with `testApplication`. The OIDC endpoints have one route test class each (`AuthorizeRoutesTest`,
`TokenRoutesTest`, `UserInfoAndMetadataTest`, `LogoutRoutesTest`, helpers in `OidcTestSupport.kt`) that covers every
refused request, the error codes, headers and the ID token, so a change to the endpoints shows up in CI. JUnit silently skips test methods that do not return `Unit`, so write
`fun x(): Unit = testApplication { ... }`.

`PasskeyVerificationTest` checks what Kodic must refuse: passkey answers with a foreign origin, RP ID or challenge,
without user verification, with a wrong signature, a counter that does not grow or the passkey of another account, for
registration, login and step-up. A browser never gives such answers, so `SoftPasskey` builds them in software. Every
wrong answer differs in one value from an accepted one. Extend it when the WebAuthn settings in `PasskeyService`
change.

### Browser tests

```bash
./gradlew playwrightInstall
./gradlew e2eTest
```

`EndToEndTest` starts Kodic in-process and drives Chromium through Playwright. Passkeys come from Chromium's
virtual authenticator (CDP `WebAuthn`), so the real `kodic.js` runs: first admin setup, app sign-in with token
exchange and signature check, sign-out back to the app, passkey login, invite of a second user on a phone-sized
screen, groups with `access_denied`, and the admin pages. Screenshots land in `build/e2e`, the ones in
`docs/images` come from there. `playwrightInstall -PwithDeps` also installs the system libraries (CI, needs sudo).

### Docker image

```bash
./gradlew build shadowJar
docker build --tag kodic:test .
env KODIC_DOCKER_IMAGE=kodic:test ./gradlew dockerImageTest
```

The [Dockerfile](../Dockerfile) packs the finished JAR, so the build comes first.
[DockerImageTest.kt](../src/test/kotlin/bayern/kickner/kodic/DockerImageTest.kt) starts the image with
[deploy/docker-compose.yml](../deploy/docker-compose.yml) itself (only image and host port are replaced) and a config made
from `config.example.json`. It checks the restrictions, sets up the first admin with a passkey from `SoftPasskey`, adds
an app and signs in to it with token exchange and signature check. Then it replaces the container like an update,
signs in again and recovers the admin with `recover`. The test fails without `KODIC_DOCKER_IMAGE`, so CI cannot skip it
unnoticed.

- `build.yml` runs it on every push on amd64 and arm64, the image is never pushed there.
- `release.yml` attaches the JAR first. Then the image job builds the image from that JAR, tests it and pushes it for both
  platforms.
- `rebuild-image.yml` compares once a day the digest of `amazoncorretto:25-al2023-headless` with the label
  `org.opencontainers.image.base.digest` of the published image. On a difference it builds the latest release again on
  the new base, tests it and pushes `<version>-r<n>`, `<version>` and `latest`. GitHub turns schedules off after 60 days
  without activity in the repository, watch for its mail and enable the workflow again.

Not covered: a real proxy with TLS and an update from the published image. The latter follows with 1.0, before that the
database may change in incompatible ways.

### OpenID conformance suite

Before 1.0 and after changes to the OIDC endpoints Kodic is checked by hand with the hosted
[OpenID conformance suite](https://www.certification.openid.net/) of the OpenID Foundation (free for testing, sign
in with Google or GitLab). Test plan "OpenID Connect Core: Basic Certification Profile Authorization server test"
with discovery, static client and `client_secret_basic`, against a Kodic reachable over HTTPS. It needs two apps
with the redirect URI `https://www.certification.openid.net/test/a/<alias>/callback` and "This app cannot do PKCE"
ticked, since the Basic plan sends no PKCE. Sign in with a passkey when the suite sends you to Kodic, delete both apps
afterwards. Whatever the suite finds is fixed together with a route test, so CI keeps it covered. Not part of CI:
the suite needs an interactive passkey login.

Tests named `not-logged-in` expect no Kodic session: sign out of Kodic first or use a private window, otherwise
`prompt=none` rightly issues a code and the test fails. Screenshots are asked for where Kodic shows an error page or
asks for the passkey again (`prompt=login`, `max_age`), those tests end as REVIEW.

Last run on 13.12.2026 (suite 5.3.5, 35 tests): no failure. Warnings and skipped tests are expected and decided in
[decisions.md](decisions.md): access token only in the header, only the claims Kodic keeps, the same claims in ID
token and `/userinfo`, no `claims` parameter, no request objects, no refresh tokens, no scopes `address` and
`phone`. The ID token then got `acr` and `amr`, the repeated `acr_values` test passed without a warning the same
day.

## Updating dependencies

Exact versions of all dependencies, transitive ones included, are locked in `gradle.lockfile`. After changing a
version in `build.gradle.kts` run:

```bash
./gradlew dependencies --write-locks
```

Always take the newest released version, checked on Maven Central. The build rejects alpha, beta, RC and milestone
versions, so version ranges of libraries cannot pull them in either. A Gradle update also needs the new
`distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties`.

The actions in `.github/workflows` are pinned to commit hashes. Once a week [Dependabot](../.github/dependabot.yml)
opens one pull request against `master` with all new versions, hash and version comment. Actions pinned to a hash get
no Dependabot alerts, these pull requests are the only way their fixes arrive.

## Icons

`src/main/resources/static/icon.svg` is the app icon. `./gradlew renderIcons` renders the PNG versions
(`apple-touch-icon.png`, `icon-192.png`, `icon-512.png`) with Playwright, they are versioned. `favicon.svg` is the
bolder small version. UI icons are Material Symbols Rounded path data in `web/Icons.kt`, see the comment there for
adding one.

Pages link the files under `static/` through `staticUrl` in `web/Layout.kt`, which adds a hash of the content as
query. Static files are cached for an hour, changed content gets a new address, so browsers load the new stylesheet
and script right after an update. Never put version or build time there, the sign-in page uses these addresses too.

## Project layout

| Package | Content |
|---|---|
| (root) | `Main.kt` (arguments, commands, wiring), `ResultOf2.kt` |
| `config` | `AppConfig`, `WebhookConfig`, validation |
| `db` | Exposed tables, `openDatabase()` |
| `user` | `UserRepository`, `InviteService`, profiles and groups |
| `passkey` | Yubico adapter, `PasskeyService`, `PasskeyRepository`, `CeremonyStore` |
| `session` | `SessionService`, `Confirmations` (one-time passkey step-up for new passkeys, app and role changes) |
| `oidc` | `SigningKeys` (rotation), `ClientRepository` (apps), `AuthorizationService`, `TokenService`, claims, discovery, client hints |
| `audit` | `AuditLog` (`jsonl`, one file per month), actions, filter |
| `notify` | `WebhookNotifier`, `FailedLoginAggregator` |
| `maintenance` | `CleanupJob`, `KeyRotationJob` |
| `web` | Routes, controllers, views, `Layout.kt`, `Icons.kt` |

The pages follow one rule (MVI without a framework): every action is one POST, the route turns it into an intent
(`AdminIntent`, `AccountIntent`, `AppIntent`), a controller's `handle()` does the work (checks, database, audit, webhook) and
returns an `Outcome`. The route then redirects (Post/Redirect/Get), and the next GET loads a state object and renders
it with a view function that decides nothing. In the browser `kodic.js` does the same in small: `dispatch()` sets
`data-state` on the scene, CSS draws every state.

Times in pages: `kodic.js` writes the browser's time zone into the cookie `__Host-kodic_tz`, `localNow()` in
`web/CallSupport.kt` turns it into the `now` of a state object, and `shortTime` and `dayLabel` use its zone.

The sign-in scene is layered from back to front: sky (stars), the sun next to the passkey button, the planet (the
horizon) and the content. The sun rises from far below and stays hidden behind the planet until it crosses the
horizon, so no element between the scene and the sun may form a stacking context (see the comment in `kodic.css`).
The number of stars in `Layout.kt` (`TWINKLES`, `GLINTS`) must match the `:nth-child` rules in `kodic.css`.

## Endpoints

| Endpoint | Purpose |
|---|---|
| `GET /.well-known/openid-configuration` | Discovery |
| `GET /jwks` | Public signing keys |
| `GET, POST /authorize` | Authorization code flow |
| `POST /token` | Code exchange |
| `GET, POST /userinfo` | Claims for a bearer token, only from the `Authorization` header |
| `GET, POST /logout` | RP-initiated logout (GET asks, POST signs out) |
| `GET /healthz` | 200 while the database works |
| `/login`, `/login/start`, `/login/finish` | Passkey login |
| `/invite/{token}`, `.../start`, `.../finish` | Invite and passkey links |
| `/account`, `/account/passkeys/...` | Own account |
| `POST /account/confirm/start`, `/account/confirm/finish` | Passkey confirmation before a new passkey, an app or role change |
| `/admin`, `/admin/users/{id}`, `.../role`, `/admin/invites`, `/admin/activity` | Administration |
| `/admin/apps`, `/admin/apps/new`, `/admin/apps/{id}`, `.../secret`, `.../delete` | Apps |

## Code style

Same conventions as Dirl: `.not()` instead of `!`, small `if`s without braces, `runCatching` by default, expected
outcomes as `ResultOf2` and sealed types instead of exceptions, injectable `clock`, KDoc on every public declaration.
No em dashes, no en dashes and no semicolons in prose. Code, KDoc, comments and docs are English, the concept stays
German.
