<p align="center">
  <img src="src/main/resources/static/icon.svg" width="96" alt="Kodic logo">
</p>

<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/wordmark-dark.svg">
    <img src="docs/images/wordmark-light.svg" width="184" alt="µkodic.">
  </picture>
</h1>

<p align="center">
  <b>Probably the simplest OpenID Connect provider you can host yourself.</b><br>
  Passkeys only. No passwords, no mail, no codes. Your apps in four questions.
</p>

<p align="center">
  <a href="https://github.com/nexus421/Kodic/actions/workflows/build.yml"><img src="https://github.com/nexus421/Kodic/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <a href="https://github.com/nexus421/Kodic/releases"><img src="https://img.shields.io/github/v/release/nexus421/Kodic?include_prereleases&label=release" alt="Latest release"></a>
  <a href="docs/development.md#openid-conformance-suite"><img src="https://img.shields.io/badge/OpenID_conformance-Basic_OP_passed-brightgreen" alt="OpenID conformance suite, Basic OP profile passed"></a>
  <img src="https://img.shields.io/badge/Java-25%2B-orange" alt="Java 25 or newer">
  <a href="docs/deployment.md#docker"><img src="https://img.shields.io/badge/Docker-amd64_%7C_arm64-2496ED?logo=docker&logoColor=white" alt="Docker image for amd64 and arm64"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="License Apache-2.0"></a>
</p>

<p align="center">
  <img src="docs/images/login.png" width="900" alt="Kodic sign-in page: a passkey button under a night sky above a glowing horizon">
  <br>
  <a href="docs/screenshots.md">More screenshots</a>
</p>

> [!NOTE]
> Kodic runs in production, 1.0 follows after the test phase. It passes its unit, browser and conformance tests. Until
> 1.0 breaking changes to config and database are possible, the release notes announce them.

## Features

**Sign-in**

- Passkeys only, discoverable credentials with user verification, no username to type
- Accounts by invite link only, the admin passes the link on, Kodic sends no mail
- `recover=<username>` on the command line for an admin who lost every passkey

**Apps**

- OpenID Connect authorization code flow with PKCE (`S256`), discovery, JWKS, UserInfo and RP-initiated logout
- Tested with the conformance suite of the OpenID Foundation: Basic OP profile, 35 tests, no failure
- Apps added in the UI, every value the app needs with a copy button, the secret shown once
- PKCE required by default, optional only for confidential apps that cannot do it, with a hint when an app could
- Groups per user as `groups` claim, apps can be limited to groups
- `email_verified` set by the admin, never assumed

**Operation**

- Every app change and role change confirmed with a passkey
- Signing keys rotate every 90 days on their own, published two days ahead, `rotate-key` for emergencies
- Audit log of what matters (sign-ins, passkeys, admin actions, key changes, problems), filterable in the UI
- No database server, no mail server, no Redis: one process with an embedded SQLite file next to your apps
- Notifications to KNot by webhook, `/healthz` for monitoring
- One fat JAR with a hardened systemd unit, or a Docker image with a compose file
- Server-rendered pages, one small script, strict Content Security Policy, works on phones

## Scope

> **µ** for micro: small and simple on purpose. You still say Kodic.

Kodic follows KISS and should stay small, in the code and in daily use: as little configuration as possible, as
much as needed. Every feature brings new settings, new pages and new things that can break, and in an identity
provider every one of them is one more thing to trust. So new features are not ruled out, but most requests will be
declined, good ideas included. Until 1.0 expect changes, after 1.0 security fixes, bug fixes and dependency updates
keep coming.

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
username, create a passkey. Then add your apps under Admin › Apps. For local tests use
`"issuer": "http://localhost:8090"` and `"dataDir": "data"`, browsers treat localhost as secure and passkeys work
there. To click through everything with a demo app:

```bash
./gradlew devRun
```

As a service behind a reverse proxy see [Deployment](docs/deployment.md), with [systemd](docs/deployment.md#systemd)
(recommended) or [Docker](docs/deployment.md#docker).

## Documentation

- [Screenshots](docs/screenshots.md): the main pages on desktop and phone
- [Usage](docs/usage.md): first admin, invites, passkeys, groups, apps, activity, recovery, switching from another provider
- [Configuration](docs/configuration.md): config file, connecting an app
- [Deployment](docs/deployment.md): systemd, Docker, what the reverse proxy must do, backups, command line tools
- [Security](docs/security.md): what Kodic protects and what you should do
- [Development](docs/development.md): build, tests, browser tests, endpoints, project layout
- [Decisions](docs/decisions.md): what was decided and why, in short
- [Concept](docs/konzept.md) (German): requirements, design and reasoning

## Background

Kodic (Kotlin Digital Identity Center) exists because Pocket ID, which was pleasant and simple, grew: first LDAP and
custom claims, with 3.0 an MCP server, Terraform, high availability and theming. Kodic keeps to the small part: let a
few people sign in to self-hosted apps with passkeys, simply, stably and securely.

Kodic is written with AI. Code, tests and documentation were created with Claude by Anthropic, directed, tested and
reviewed by me.

## License

[Apache License 2.0](LICENSE), Copyright 2026 Marvin Kickner. Whoever passes Kodic on, changed or not, has to keep
the [NOTICE](NOTICE) file with it. The name "Kodic" is not licensed with the code. Icons are path data from Material
Symbols (Apache 2.0), see NOTICE.
