# kodic.

[![Build](https://github.com/nexus421/Kodic/actions/workflows/build.yml/badge.svg)](https://github.com/nexus421/Kodic/actions/workflows/build.yml)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white)
![JDK](https://img.shields.io/badge/JDK-25%2B-ED8B00?logo=openjdk&logoColor=white)
![Ktor](https://img.shields.io/badge/Ktor-3.6-087CFA?logo=ktor&logoColor=white)
![License](https://img.shields.io/badge/License-Apache%202.0-blue)

Kodic (Kotlin Digital Identity Center) is a small, self-hosted OpenID Connect provider that signs people in with
passkeys and nothing else. No passwords, no mail, no codes. One JAR, one JSON config, one SQLite file, one key file
and an audit log. Simple to run, simple to use, users and apps are managed in the UI.

> **Status: experiment and proof of concept.** Kodic builds, passes its unit and browser tests and the OpenID
> conformance suite, and is used for testing, not yet in real operation. Before 1.0 there is only the fat JAR, a Docker image is planned for 1.0.
> Breaking changes to config and database are possible until then and are announced in the release notes.

![Sign in to an app](docs/images/login.png)

| Account | Users |
|---|---|
| ![Account](docs/images/account.png) | ![Users](docs/images/users.png) |
| **Add an app** | **App ready, secret shown once** |
| ![Add an app](docs/images/app-new.png) | ![App ready](docs/images/app-created.png) |
| **Activity** | **On the phone** |
| ![Activity](docs/images/activity.png) | ![Invite on the phone](docs/images/invite-phone.png) |

## Features

- OpenID Connect authorization code flow with PKCE (`S256`), discovery, JWKS, UserInfo and RP-initiated logout
- Tested with the conformance suite of the OpenID Foundation (Basic OP profile, 35 tests, no failure), not certified
- ID tokens state the passkey sign-in as `acr` and `amr`, so apps can check it
- Sign-in with passkeys only, discoverable credentials with user verification, no username to type
- Accounts by invite link only, the admin passes the link on, Kodic sends no mail
- Apps added in the UI in four questions, every value the app needs with a copy button, the secret shown once
- Every app change confirmed with a passkey
- Groups per user as `groups` claim, apps can be limited to groups
- `email_verified` set by the admin, never assumed
- PKCE required by default, optional only for confidential apps that cannot do it, with a hint when an app could
- Signing keys rotate every 90 days on their own, published two days ahead, `rotate-key` for emergencies
- Audit log of what matters (sign-ins, passkeys, admin actions, key changes, problems), filterable in the UI
- `recover=<username>` on the command line for an admin who lost every passkey
- Notifications to KNot by webhook, `/healthz` for monitoring
- Server-rendered pages, one small script, strict Content Security Policy, works on phones

## Scope

Kodic follows KISS and should stay small, in the code and in daily use: as little configuration as possible, as
much as needed. Every feature brings new settings, new pages and new things that can break, and in an identity
provider every one of them is one more thing to trust. So new features are not ruled out, but most requests will be
declined, good ideas included. As long as Kodic is a proof of concept, expect changes, after 1.0 security fixes, bug
fixes and dependency updates keep coming.

Kodic will not get:

- Passwords, mail or SMTP, TOTP, SMS or magic links
- LDAP, SCIM or social login through other providers
- Dynamic client registration
- Implicit or hybrid flow, device code, client credentials or password grant
- A consent screen, back-channel logout, avatars or theming
- Custom claims beyond `groups`
- An API, MCP, Terraform, high availability or Postgres
- AI features

Refresh tokens and CORS for browser apps are not in v1, they can come when an app really needs them. If you need the
rest, a larger tool like Pocket ID, Authentik or Keycloak is a better fit. Bug reports are always welcome. Report
security issues privately, see [SECURITY.md](SECURITY.md). Please open an issue before you send a pull request for a
new feature.

## Quick start

Needs Java 25 or newer. Take `kodic.jar` from the [latest release](https://github.com/nexus421/Kodic/releases) or
build it with `./gradlew build shadowJar` (JDK 25, Gradle downloads Corretto if missing). Copy
[config.example.json](config.example.json) to `config.json`, set `issuer` (see
[Configuration](docs/configuration.md#minimal-config)), then:

```bash
java -jar kodic.jar config=config.json
```

On the first start without users Kodic writes one setup link for the first admin to its log. Open it, choose a
username, create a passkey. Then add your apps under Admin › Apps. For local tests use `"issuer": "http://localhost:8090"` and `"dataDir": "data"`,
browsers treat localhost as secure and passkeys work there. To click through everything with a demo app:

```bash
./gradlew devRun
```

As a service with systemd and a reverse proxy see [Deployment](docs/deployment.md).

## Documentation

- [Usage](docs/usage.md): first admin, invites, passkeys, groups, apps, activity, recovery, switching from Pocket ID
- [Configuration](docs/configuration.md): config file, connecting an app
- [Deployment](docs/deployment.md): systemd, reverse proxy, backups, command line tools
- [Security](docs/security.md): what Kodic protects and what you should do
- [Development](docs/development.md): build, tests, browser tests, endpoints, project layout
- [Decisions](docs/decisions.md): what was decided and why, in short
- [Concept](docs/konzept.md) (German): requirements, design and reasoning

## Why Kodic

Kodic does one thing: let a small circle of people sign in to self-hosted apps with passkeys. It is reduced to what
that needs and aims to be simple, stable, secure and reliable. A feature has to earn its place, because every feature
is one more thing to configure, maintain and trust.

It exists because Pocket ID, which was pleasant and simple, grew towards MCP servers, Terraform, HA, LDAP and theming.
Kodic follows KISS instead.

Kodic is written with AI. Code, tests and documentation were created with Claude by Anthropic, directed, tested and
reviewed by me.

## License

[Apache License 2.0](LICENSE), Copyright 2026 Marvin Kickner. Whoever passes Kodic on, changed or not, has to keep
the [NOTICE](NOTICE) file with it. The name "Kodic" is not licensed with the code. Icons are path data from Material
Symbols (Apache 2.0), see NOTICE.
