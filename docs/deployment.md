# Deployment

Kodic is one fat JAR. It listens on `127.0.0.1:8090` by default and expects a reverse proxy in front that
terminates TLS. Java 25 or newer is needed (for example Amazon Corretto 25).

## systemd

[deploy/kodic.service](../deploy/kodic.service) runs Kodic as a dynamic user with a hardened sandbox. The data
lives in `/var/lib/kodic`, the config stays root's own file in `/etc/kodic` and is handed to Kodic as a read-only
credential.

```bash
sudo mkdir -p /opt/kodic /etc/kodic
sudo cp kodic.jar /opt/kodic/
sudo install -m 0600 config.json /etc/kodic/config.json
sudo cp deploy/kodic.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now kodic
journalctl -u kodic -f
```

In the config set `"dataDir": "/var/lib/kodic"`. The first start writes the setup link for the first admin to the
journal.

Exit codes: `0` success, `1` the server could not start (port taken), `64` unknown argument, `78` config,
database, signing keys or command target rejected. The unit does not restart on 64 and 78, a restart would not help.

## Reverse proxy

Forward the issuer's host to `127.0.0.1:8090` and set `X-Forwarded-For`. Kodic uses the last entry of that header
for the audit log and the rate limit (`trustForwardedHeaders`, on by default). If Kodic is reachable without the
proxy, switch it off, otherwise anyone can fake the address.

Caddy:

```
auth.example.com {
    reverse_proxy 127.0.0.1:8090
}
```

nginx:

```
server {
    listen 443 ssl;
    server_name auth.example.com;
    # ssl_certificate ...
    location / {
        proxy_pass http://127.0.0.1:8090;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}
```

The issuer must be the public URL without path. Passkeys are bound to its host name: a new domain makes every
passkey unusable, everybody then needs a passkey link.

## Monitoring

`GET /healthz` answers `200 ok` while the database works, `503` otherwise. It shows no details.

## Backups

Everything is in `dataDir`:

| File | What | How |
|---|---|---|
| `kodic.db` | Users, passkeys, invites, sessions | `sqlite3 /var/lib/kodic/kodic.db ".backup /backup/kodic.db"` (consistent while Kodic runs) |
| `signing-keys.json` | Signing keys (private) | Copy, keep the copy as private as the original |
| `audit/` | Audit log, one file per month | Copy |

The config with client secrets lives in `/etc/kodic`. Without `signing-keys.json` a restored Kodic creates a new key,
apps then reject the tokens they still hold and sign in again. Keys rotate every 90 days, so an old backup does not
stay a risk forever.

## Command line tools

Both run as a second process next to the running server and change the same files, so they must run as the
service's user. With the unit above:

```bash
sudo systemd-run --unit=kodic-cli --pty --wait --collect \
  -p DynamicUser=yes -p User=kodic -p StateDirectory=kodic -p WorkingDirectory=/var/lib/kodic \
  -p LoadCredential=config.json:/etc/kodic/config.json \
  /usr/bin/java -jar /opt/kodic/kodic.jar config=/run/credentials/kodic-cli.service/config.json recover=alice
```

- `recover=<username>` writes a one-time "add a passkey" link for that user to the output, valid 24 hours. For an
  admin who lost every passkey. Whoever can run it already has the server, so it opens no new door. It is logged in
  the audit log and sent by webhook.
- `rotate-key` replaces the signing key at once, for example when a backup with the key leaked. The old key stays in
  `/jwks` for a day, a running Kodic picks the new key up within a minute.
- `check` only validates the config.

This `systemd-run` call is written from the systemd documentation and was not tried on a real server yet. Without
the unit (a plain `java -jar` setup) run the same JAR with the same config as the user that owns `dataDir`.

## Updates

Stop the service, replace the JAR, start it. Before 1.0 the database may change in incompatible ways, the release
notes say when a fresh `dataDir` is needed. Read them before updating.
