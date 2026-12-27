# Deployment

Kodic is one fat JAR. It listens on `127.0.0.1:8090` by default and expects a reverse proxy in front that
terminates TLS. Java 25 or newer is needed (for example Amazon Corretto 25).

The recommended way is the fat JAR as a systemd service. The [Docker](#docker) image is an offer for hosts that run
everything in Docker.

## systemd

[deploy/kodic.service](../deploy/kodic.service) runs Kodic as a dynamic user with a hardened sandbox. The data
lives in `/var/lib/kodic`, the config stays root's own file in `/etc/kodic`. systemd opens it as root and hands it to
Kodic on standard input (`StandardInput=file:` and `config=-`). That needs no mount, so the unit also runs in an
unprivileged LXC or Incus container without nesting.

Every release carries `kodic.jar` and its SHA-256 sum. The unit and `config.example.json` come straight from
`master`, which matches the latest release. A server needs no clone:

```bash
cd "$(mktemp -d)"
curl -fL --remote-name-all https://github.com/nexus421/Kodic/releases/latest/download/kodic.jar{,.sha256} \
  https://raw.githubusercontent.com/nexus421/Kodic/master/{deploy/kodic.service,config.example.json}
sha256sum -c kodic.jar.sha256
```

For a fixed version replace `latest/download` with `download/v0.2.0` and `master` with `v0.2.0`. Then install, edit the config and start:

```bash
sudo mkdir -p /opt/kodic /etc/kodic
sudo install -m 0644 kodic.jar /opt/kodic/kodic.jar
sudo install -m 0600 config.example.json /etc/kodic/config.json
sudoedit /etc/kodic/config.json
sudo install -m 0644 kodic.service /etc/systemd/system/kodic.service
sudo systemctl daemon-reload
sudo systemctl enable --now kodic
journalctl -u kodic -f
```

Keep `"dataDir": "/var/lib/kodic"` from the example and set `issuer`, see [Configuration](configuration.md). Apps
are added in the admin area once you are signed in. The first start writes the setup link for the first admin to the journal.

Exit codes: `0` success, `1` the server could not start (port taken), `64` unknown argument, `78` config,
database, signing keys or command target rejected. The unit does not restart on 64 and 78, a restart would not help.

## Docker

In an empty directory get the compose file and the example config, both match the latest release:

```bash
curl -fL --remote-name-all https://raw.githubusercontent.com/nexus421/Kodic/master/{deploy/docker-compose.yml,config.example.json}
mv config.example.json config.json
```

In `config.json` set `issuer` and `"host": "0.0.0.0"`, leave `port` and `dataDir` as they are. The compose file
publishes the port only on `127.0.0.1` of the host. Then:

```bash
sudo install -d -o 10001 -g 10001 -m 0700 data
sudo chown 10001:10001 config.json
sudo chmod 0400 config.json
docker compose up -d
docker compose logs kodic
```

The log shows the setup link for the first admin. It also warns that Kodic listens on `0.0.0.0`, which is fine as long
as the port stays published on `127.0.0.1`. Update with `docker compose pull` and `docker compose up -d`.

- `ghcr.io/nexus421/kodic` for amd64 and arm64, tagged with the version and `latest`. It holds the `kodic.jar` of the
  release on Corretto 25, runs as UID 10001 and expects the config in `/etc/kodic/config.json` and the data in
  `/var/lib/kodic`.
- Base image updates: a daily workflow rebuilds the image of the latest release when Corretto or Amazon Linux changed.
  The rebuild holds the same `kodic.jar`, passes the image test and gets the tag `<version>-r2`, `-r3` and so on (never
  overwritten), `<version>` and `latest` move to it. Older releases are not rebuilt.
- The compose file restricts the container like the unit: read-only file system except `data` and `/tmp`, no
  capabilities, no core dumps. `/tmp` needs `exec`, the SQLite driver unpacks its native library there.
- A rejected config or database ends Kodic with 78 and Compose starts it over and over, `docker compose logs` shows
  why.
- `localhost` in the config is the container itself, so a webhook to a KNot on the same host needs its `https` address.

## Reverse proxy

Forward the issuer's host to `127.0.0.1:8090` and set `X-Forwarded-For`. Kodic uses the last entry of that header
for the audit log and the rate limit. Make Kodic reachable for the proxy alone: keep `host` at `127.0.0.1`, or close
the port in the firewall when Kodic runs on another host. Anyone who reaches Kodic directly could fake the address.
A proxy in a container joins Kodic's Docker network and forwards to `kodic:8090`, no other container belongs into that
network.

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

Everything is in `dataDir`, with Docker that is the directory `data` next to the compose file:

| File | What | How |
|---|---|---|
| `kodic.db` | Users, passkeys, invites, sessions, apps | `sqlite3 /var/lib/kodic/kodic.db ".backup /backup/kodic.db"` (consistent while Kodic runs) |
| `signing-keys.json` | Signing keys (private) | Copy, keep the copy as private as the original |
| `audit/` | Audit log, one file per month | Copy |

The config lives in `/etc/kodic`, client secrets exist only as hashes in `kodic.db`. Without `signing-keys.json` a restored Kodic creates a new key,
apps then reject the tokens they still hold and sign in again. Keys rotate every 90 days, so an old backup does not
stay a risk forever.

## Command line tools

Both change the files of the service, so they run as its dynamic user while Kodic is stopped. systemd does not
document two units under the same dynamic user at the same time. With the unit above:

```bash
sudo systemctl stop kodic
sudo cat /etc/kodic/config.json | sudo systemd-run --unit=kodic-cli --pipe --wait --collect \
  -p DynamicUser=yes -p User=kodic -p StateDirectory=kodic -p WorkingDirectory=/var/lib/kodic \
  /usr/bin/java -jar /opt/kodic/kodic.jar config=- recover=alice
sudo systemctl start kodic
```

With Docker:

```bash
docker compose stop
docker compose run --rm kodic recover=alice
docker compose start
```

- `recover=<username>` writes a one-time "add a passkey" link for that user to the output, valid 24 hours. For an
  admin who lost every passkey. Whoever can run it already has the server, so it opens no new door. It is logged in
  the audit log and sent by webhook.
- `rotate-key` replaces the signing key at once, for example when a backup with the key leaked. Kodic signs with the
  new key once it is started again, the old key stays in `/jwks` for a day.
- `check` only validates the config.

Tested on a production server with `check` and `recover`, the link added a passkey. Without the unit (a plain
`java -jar` setup) run the same JAR with the same config as the user that owns `dataDir`.

## Updates

Download the new JAR and its sum as above, then:

```bash
sudo install -m 0644 kodic.jar /opt/kodic/kodic.jar
sudo systemctl restart kodic
```

If the release notes say the unit changed, download and install the new `kodic.service` too and run `daemon-reload`. Before 1.0 the database may change in incompatible ways, the release
notes say when a fresh `dataDir` is needed. Read them before updating.
