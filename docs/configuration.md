# Configuration

Kodic reads one JSON file at startup, `config.json` unless `config=<path>` names another. `config=-` reads it from
standard input, which is how the systemd unit hands it over. Unknown keys are errors,
so a typo never falls back to a default silently. Every problem is reported at once, then Kodic exits with code 78.
`java -jar kodic.jar config=config.json check` only validates the file.

## Minimal config

```json
{
  "issuer": "https://auth.example.com"
}
```

[config.example.json](../config.example.json) holds the server settings with their
defaults (`dataDir` set for the systemd unit and the Docker image). Apps are not part of the config: they are added under **Admin › Apps**
(see [usage](usage.md#apps)) and live in the database.

## Full example

Every field, with the webhook:

```json
{
  "issuer": "https://auth.example.com",
  "host": "127.0.0.1",
  "port": 8090,
  "dataDir": "/var/lib/kodic",
  "rpName": "Kodic",
  "sessionLifetimeHours": 12,
  "webhook": {
    "url": "https://knot.example.com/hook",
    "apiKey": "replace-with-the-knot-api-key",
    "failedLoginWindowMinutes": 15
  }
}
```

## Fields

| Field | Type | Default | Description |
|---|---|---|---|
| `issuer` | String | required | Public base URL, `https` (http only for localhost), lowercase host, no default port, no path. Passkeys are bound to its host: changing it later makes every passkey unusable |
| `host` | String | `127.0.0.1` | Bind address, `0.0.0.0` in the Docker image. TLS belongs to the reverse proxy |
| `port` | Int | `8090` | |
| `dataDir` | String | `data` | Holds `kodic.db`, `signing-keys.json` and `audit/`. With the systemd unit and in the Docker image `/var/lib/kodic` |
| `rpName` | String | `Kodic` | Name shown in the passkey dialog |
| `sessionLifetimeHours` | Int | `12` | Kodic session, absolute, 1 to 24. After it a passkey is needed again |
| `webhook` | Object | none | KNot target, see below |

### Webhook

`url` (KNot `/hook`, `https`, http only for localhost), `apiKey` (sent as `X-API-Key`, never logged) and
`failedLoginWindowMinutes` (default 15: failed logins are collected and reported once per window). Kodic retries a
failed delivery three times with growing pauses. Messages never contain links, tokens or codes.

## Fixed values

Not configurable on purpose: access and ID tokens 60 minutes, authorization codes 60 seconds and once, invite and
passkey links 24 hours and once, passkey dialogs 5 minutes, 20 attempts per minute and client address on login,
passkey confirmation, invite and token endpoints, audit entries 90 days, signing key rotation every 90 days.

## Scopes and claims

| Scope | Claims |
|---|---|
| `openid` (required) | `sub` (the user's UUID, never changes) |
| `profile` | `preferred_username`, `name` |
| `email` | `email`, `email_verified` (as set by the admin) |
| `groups` | `groups` (list of group names) |

The same claims are in the ID token and the UserInfo answer.

## Connecting an app

When an app is added, Kodic shows every value it needs with a copy button: client ID, the secret (once), issuer,
discovery URL, the single endpoints, scopes and claims. Most apps only need the issuer or the discovery URL
(`https://auth.example.com/.well-known/openid-configuration`), the client ID, the secret and the scopes.

**Dirl**, for example, takes in its `oidc` section `issuer` (`https://auth.example.com`, exactly, without a slash at
the end), `clientId` and `clientSecret`. Its redirect URI is its public address plus `/auth/callback`, for example
`https://dirl.example.com/auth/callback`. With the scope `groups` and an app limited to a group, only members of that
group get in.

Whether an app trusts `email_verified` to link existing accounts differs from app to app. Only tick "Email is
verified" for addresses you know are right.
