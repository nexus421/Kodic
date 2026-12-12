# Configuration

Kodic reads one JSON file at startup, `config.json` unless `config=<path>` names another. Unknown keys are errors,
so a typo never falls back to a default silently. Every problem is reported at once, then Kodic exits with code 78.
`java -jar kodic.jar config=config.json check` only validates the file.

## Minimal config

```json
{
  "issuer": "https://auth.example.com",
  "clients": [
    { "id": "grafana", "name": "Grafana", "secret": "at-least-32-random-characters-here", "redirectUris": ["https://grafana.example.com/login/generic_oauth"] }
  ]
}
```

## Fields

| Field | Type | Default | Description |
|---|---|---|---|
| `issuer` | String | required | Public base URL, `https` (http only for localhost), no path. Passkeys are bound to its host: changing it later makes every passkey unusable |
| `host` | String | `127.0.0.1` | Bind address. TLS belongs to the reverse proxy |
| `port` | Int | `8090` | |
| `dataDir` | String | `data` | Holds `kodic.db`, `signing-keys.json` and `audit/`. With the systemd unit `/var/lib/kodic` |
| `rpName` | String | `Kodic` | Name shown in the passkey dialog |
| `sessionLifetimeHours` | Int | `12` | Kodic session, absolute, 1 to 24. After it a passkey is needed again |
| `trustForwardedHeaders` | Boolean | `true` | Client address from the last `X-Forwarded-For` entry. Only safe when Kodic is reachable through the proxy alone |
| `clients` | List | `[]` | The apps, see below |
| `webhook` | Object | none | KNot target, see below |

### Clients

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | String | required | `client_id`, 1 to 64 characters of letters, digits, `.`, `_`, `-` |
| `name` | String | required | Shown on the login page ("Sign in to Grafana") and in the admin area |
| `secret` | String | none | Without: public client (native apps, PKCE only). With: at least 32 characters, `client_secret_basic` or `client_secret_post` |
| `pkce` | Boolean | `true` | Require PKCE `S256`. `false` is only accepted for a client with secret, for apps that cannot do PKCE |
| `allowedGroups` | List | `[]` | Empty: every user may sign in. Otherwise only members of at least one of these groups, others get `access_denied` |
| `redirectUris` | List | required | Exact match. `https`, `http` only for localhost, or a custom scheme of a native app. No fragments |
| `postLogoutRedirectUris` | List | `[]` | Allowed targets after RP-initiated logout |

An app with `"pkce": false` that sends a PKCE challenge anyway gets it checked. The Apps page then shows a hint to
switch PKCE on for it.

### Webhook

`url` (KNot `/hook`), `apiKey` (sent as `X-API-Key`, never logged) and `failedLoginWindowMinutes` (default 15:
failed logins are collected and reported once per window). Kodic retries a failed delivery three times with growing
pauses. Messages never contain links, tokens or codes.

## Fixed values

Not configurable on purpose: access and ID tokens 60 minutes, authorization codes 60 seconds and once, invite and
passkey links 24 hours and once, passkey dialogs 5 minutes, 20 attempts per minute and client address on login,
invite and token endpoints, audit entries 90 days, signing key rotation every 90 days.

## Scopes and claims

| Scope | Claims |
|---|---|
| `openid` (required) | `sub` (the user's UUID, never changes) |
| `profile` | `preferred_username`, `name` |
| `email` | `email`, `email_verified` (as set by the admin) |
| `groups` | `groups` (list of group names) |

The same claims are in the ID token and the UserInfo answer.

## Examples for apps

Kodic's discovery document is `https://auth.example.com/.well-known/openid-configuration`, most apps only need that
URL, client ID, secret and the scopes. Check each app's own documentation for the exact field names.

**Grafana** (`grafana.ini`, generic OAuth): `client_id`, `client_secret`, `scopes = openid profile email groups`,
`auth_url = https://auth.example.com/authorize`, `token_url = https://auth.example.com/token`,
`api_url = https://auth.example.com/userinfo`, `use_pkce = true`, and for roles for example
`role_attribute_path = contains(groups[*], 'grafana-admins') && 'Admin' || 'Viewer'`. Redirect URI:
`https://grafana.example.com/login/generic_oauth`.

**Nextcloud** (app "OpenID Connect user backend"): discovery URL, client ID and secret, PKCE on, scope
`openid profile email groups`, group mapping on the `groups` claim if wanted.

**Immich**: OAuth settings with issuer URL, client ID and secret, scope `openid email profile`. For the mobile app
add `app.immich:///oauth-callback` to `redirectUris`.

Whether an app trusts `email_verified` to link existing accounts differs from app to app. Only tick "Email is
verified" for addresses you know are right.
