# Deployment

Kodic is one fat JAR. It listens on `127.0.0.1:8090` by default and expects a reverse proxy in front that
terminates TLS. Java 25 or newer is needed.

Recommended is the fat JAR with systemd, the [Docker](#docker) image is an offer for hosts that run everything in Docker.

## systemd

[deploy/kodic.service](../deploy/kodic.service) runs Kodic as a dynamic user with a hardened sandbox. The data
lives in `/var/lib/kodic`, the config stays root's own file in `/etc/kodic`. The unit hands it to
Kodic on standard input (`config=-`).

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

In an empty directory:

```bash
curl -fL -O https://raw.githubusercontent.com/nexus421/Kodic/master/deploy/docker-compose.yml \
  -o config.json https://raw.githubusercontent.com/nexus421/Kodic/master/deploy/config.docker.json
```

Set `issuer` in `config.json`, then:

```bash
docker compose up -d
docker compose logs kodic
```

The log shows the setup link for the first admin. Its warning about `0.0.0.0` is fine, the compose file publishes the
port only on `127.0.0.1`. Update with `docker compose pull` and `docker compose up -d`.

- The data is in the volume `kodic_data`. `docker compose down -v` deletes it with all users and passkeys.
- The container runs as UID 10001 and has to be able to read `config.json`. With a webhook the file holds an API key,
  then protect it with `sudo chown 10001 config.json` and `sudo chmod 0400 config.json`.
- `ghcr.io/nexus421/kodic` for amd64 and arm64, tagged with the version and `latest`. Security updates of the base image
  reach the latest release within a day, with the same `kodic.jar`.
- The container is restricted like the unit, see [deploy/docker-compose.yml](../deploy/docker-compose.yml).
- After a rejected config or database Compose starts Kodic over and over, the log says why.
- `localhost` in the config is the container itself, a webhook to KNot on the same host needs its `https` address.

## Reverse proxy

Kodic speaks plain HTTP and needs a reverse proxy with TLS in front, which one is up to you. Kodic expects from it:

- It forwards the issuer's host to Kodic's port.
- It sets `X-Forwarded-For`. Kodic uses the last entry for the audit log and the rate limit.
- Only the proxy can reach the port. Anyone who reaches Kodic directly could fake the address.

The issuer must be the public URL without path. Passkeys are bound to its host name: a new domain makes every
passkey unusable, everybody then needs a passkey link.

## Monitoring

`GET /healthz` answers `200 ok` while the database works, `503` otherwise. It shows no details.

## Backups

Everything is in `dataDir`:

| File | What | How |
|---|---|---|
| `kodic.db` | Users, passkeys, invites, sessions, apps | With an SQLite backup tool while Kodic runs, a plain copy only while it is stopped |
| `signing-keys.json` | Signing keys (private) | Copy, keep the copy as private as the original |
| `audit/` | Audit log, one file per month | Copy |

With Docker copy the whole volume while Kodic is stopped, and keep `config.json` as well:

```bash
docker compose stop
docker compose cp kodic:/var/lib/kodic backup
docker compose start
```

With systemd the config lives in `/etc/kodic`. Client secrets exist only as hashes in `kodic.db`. Without
`signing-keys.json` a restored Kodic creates a new key, apps then reject the tokens they still hold and sign in again.
Keys rotate every 90 days, so an old backup does not stay a risk forever.

## Command line tools

Both change the files of the service, so they run as its dynamic user while Kodic is stopped. With the
unit above:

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

Without the unit (a plain `java -jar` setup) run the same JAR with the same config as the user that owns `dataDir`.

## Updates

Read the release notes first. Before 1.0 the database may change in incompatible ways, they say when a fresh `dataDir`
is needed or the unit changed. Then download the latest release and install it, a wrong sum stops before that:

```bash
cd "$(mktemp -d)"
curl -fL --remote-name-all https://github.com/nexus421/Kodic/releases/latest/download/kodic.jar{,.sha256}
sha256sum -c kodic.jar.sha256 && \
  sudo install -m 0644 kodic.jar /opt/kodic/kodic.jar && \
  sudo systemctl restart kodic
```

If the unit changed, install the new one before that:

```bash
cd "$(mktemp -d)"
curl -fL --remote-name-all https://raw.githubusercontent.com/nexus421/Kodic/master/deploy/kodic.service
sudo install -m 0644 kodic.service /etc/systemd/system/kodic.service
sudo systemctl daemon-reload
```

With Docker see [above](#docker).
