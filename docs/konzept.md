# Konzept: Kodic, ein schlanker Passkey-OIDC-Provider

**Kodic** (Kotlin Digital Identity Center), geschrieben als Wortmarke **µkodic.**, Paket `bayern.kickner.kodic`.

Stand: 21.12.2026. Status: umgesetzt (0.7.0), wird mit dem Code gepflegt. Was noch offen ist, steht in Abschnitt 14. Der frühere Arbeitstitel war Keyp, der Prüfbericht `konzept-pruefung.md` bezieht sich noch auf diesen ersten Entwurf.

Kodic läuft produktiv, 1.0 folgt nach der Testphase. Empfohlen ist die Fat-JAR mit systemd, das Docker-Image ist ein Angebot für Docker-Hosts.

## 1. Ausgangslage & Ziel

Pocket ID war attraktiv, weil es hübsch und einfach war. Mit v3.0 kamen MCP-Server, Terraform, HA und Theming dazu, LDAP und Custom Claims gab es schon vorher. Ziel ist ein eigener OIDC-Provider, der dauerhaft auf das Nötigste reduziert bleibt:

- Login an selbst gehosteten Apps (Dirl, Kovexy, Nextcloud, Immich ...) per Passkey.
- Eine einzige JAR, eine JSON-Config, eine SQLite-Datei, ein Schlüssel-File, ein Audit-Log.
- KISS ist das Produktmerkmal. Die Liste in Abschnitt 3 ist Teil des Versprechens, nicht nur ein Zwischenstand.
- Trotzdem schick: schlichtes, elegantes Design mit ruhigen Animationen. Der Login-Screen ist das Aushängeschild (Abschnitt 10).

## 2. Anforderungen

### Funktional

| ID | Anforderung |
|---|---|
| F1 | OpenID Connect Authorization Code Flow nach OIDC Core 1.0 |
| F2 | PKCE (RFC 7636), nur `S256`. Pro Client abschaltbar, für Clients ohne Secret immer Pflicht (Abschnitt 6) |
| F3 | Login ausschließlich per Passkey (WebAuthn, discoverable credential, ohne Benutzernamen-Eingabe) |
| F4 | Kein Passwort, keine Mail, kein SMTP, kein TOTP |
| F5 | Discovery (`/.well-known/openid-configuration`), JWKS, Token, UserInfo, RP-initiated Logout |
| F6 | Apps (Clients) werden im Admin-Bereich verwaltet: anlegen mit geführtem Formular (vier Fragen), bearbeiten, Secret erneuern, löschen. Das Secret erzeugt Kodic, zeigt es genau einmal und speichert nur den Hash. Danach alle Werte, die die App braucht, mit Kopieren-Knopf. Jede Änderung verlangt eine frische Passkey-Bestätigung (Abschnitt 11). Pro App einschaltbar: "Always ask for the passkey", jede Anmeldung verlangt den Passkey neu |
| F7 | Benutzer werden per Einmal-Link eingeladen. Den Link gibt der Admin selbst weiter |
| F8 | Ein Benutzer kann eigene Passkeys hinzufügen (nach Bestätigung mit einem vorhandenen), umbenennen und löschen. Der letzte Passkey kann nicht gelöscht werden. Hinweis in der UI, mindestens zwei Passkeys zu hinterlegen |
| F9 | Ein Admin kann Benutzer einladen, Anzeigename, Mail, Mail-Status und Gruppen ändern, Benutzer deaktivieren und löschen, einen "Passkey hinzufügen"-Link erzeugen und Benutzer zum gleichwertigen Admin machen oder die Rolle entziehen (mit Passkey-Bestätigung, nie die eigene, der letzte aktive Admin bleibt) |
| F10 | Benachrichtigungen ausschließlich per Webhook an KNot (`POST /hook`, `X-API-Key`, JSON `{subject, body}`), mit Wiederholung |
| F11 | Erster Start ohne Benutzer: ein Setup-Link für den ersten Admin wird ins Log geschrieben |
| F12 | Claims: `sub`, `preferred_username`, `name`, `email`, `email_verified`, `groups` |
| F13 | Gruppen: frei benannte Gruppen pro Benutzer, Claim `groups` mit Scope `groups`. Pro App optional erlaubte Gruppen: nur Mitglieder dürfen sich dort anmelden. Gruppen werden in Formularen aus den vorhandenen ausgewählt, nie als Freitext getippt. Eine neue Gruppe entsteht nur über das eigene Feld "New group" am Benutzer |
| F14 | `email_verified` setzt der Admin pro Benutzer, Standard `false` |
| F15 | Notfall-Zugang über die Kommandozeile: `recover=<username>` schreibt einen "Passkey hinzufügen"-Link ins Log |
| F16 | Signierschlüssel werden automatisch rotiert, zusätzlich manuell per `rotate-key` |
| F17 | Audit-Log für wichtige Ereignisse, im Admin-Bereich einsehbar und filterbar |
| F18 | `/healthz` für Monitoring |

### Nicht-funktional

| ID | Anforderung |
|---|---|
| N1 | Sicher per Default: keine Option, die ohne Not die Sicherheit senkt |
| N2 | Ein Prozess, Fat-JAR, systemd mit `DynamicUser`, hinter Reverse Proxy (TLS dort), bindet standardmäßig an `127.0.0.1` |
| N3 | Konventionen wie Dirl und Kovexy (Klogger, `ResultOf2`, sealed Typen, keine DI-Frameworks, JSON-Config, Englisch im Code, Deutsch im Konzept) |
| N4 | ORM ist Pflicht: Exposed (DSL) auf SQLite |
| N5 | So wenig JavaScript wie möglich, so viel wie nötig. Kein Framework |
| N6 | Funktioniert in aktuellen Versionen von Chrome, Firefox und Safari inkl. iOS/Android-Passkeys, auf Desktop und Handy |
| N7 | Immer die aktuellsten, nachweisbar veröffentlichten Versionen aller Werkzeuge und Bibliotheken |

## 3. Abgrenzung (Out of Scope, auch dauerhaft)

- Passwörter, Mail-Versand und SMTP, SMS, TOTP, Magic Links. Mails werden nicht per Bestätigungsmail geprüft, der Admin setzt den Status
- LDAP, SCIM, externe Identity-Provider (Social Login)
- Dynamische Client-Registrierung
- Implicit Flow, Hybrid Flow, Device Code, Client Credentials, Password Grant
- Refresh-Tokens in v1 (nachrüstbar auf Wunsch, Web-Apps verwalten ihre Sitzung selbst)
- Custom Claims über `groups` hinaus
- Consent-Seite (alle Apps sind vom Admin eingetragen und damit vertrauenswürdig, deshalb die Passkey-Bestätigung bei jeder App-Änderung)
- Back-Channel-Logout. Das Abmelden bei Kodic selbst (RP-initiated Logout) ist dagegen enthalten
- Theming, eigenes CSS, Hintergrundbilder, mehrere Sprachen (UI nur Englisch)
- Avatare und Profilbilder. Stattdessen Initialen
- API, MCP, Terraform, HA/Cluster, Postgres
- Wildcards in Redirect-URIs, CORS für Browser-Apps (v1)
- Verschlüsselung der Daten auf der Platte (Abschnitt 11)

## 4. Architektur

```
Browser ──HTTPS──> Reverse Proxy (TLS) ──HTTP──> Kodic (Ktor/CIO, 127.0.0.1:8090)
                                                   │
                    ┌──────────────┬───────────────┼────────────────┬──────────────────┐
                    │              │               │                │                  │
             SQLite (Exposed)  signing-keys.json  audit/*.jsonl   KNot (Ktor Client)   Log (Klogger)
          users, passkeys,     (RSA-JWKs, 0600)  (ein File/Monat) Webhooks
          invites, sessions,
          codes, tokens
```

Pakete unter `bayern.kickner.kodic`:

| Paket | Inhalt |
|---|---|
| (root) | `Main.kt`: Argumente, Config laden, alles verdrahten, Server starten. `ResultOf2.kt` (eigene Kopie, ersetzt KotNexLib), `Common.kt` |
| `config` | `AppConfig`, `WebhookConfig`, `ConfigLoader` |
| `db` | Exposed-Tabellen, `openDatabase()` |
| `user` | `UserRepository`, `InviteService`, Gruppen |
| `passkey` | `KodicCredentialRepository` (Yubico-Adapter), `PasskeyService`, `CeremonyStore` |
| `session` | `SessionService` |
| `oidc` | `SigningKeys` (inkl. Rotation), `ClientRepository`, `AuthorizationService`, `TokenService`, `IdTokenFactory`, `Discovery` |
| `audit` | `AuditLog` mit `record(...)`, `AuditAction`, Lesen und Filtern der `jsonl`-Dateien |
| `web` | Routen, `Layout.kt` (Seitenbausteine), `Icons.kt` (Material Symbols Rounded als Pfaddaten), Security-Header, Origin-Prüfung |
| `notify` | `WebhookNotifier`, `FailedLoginAggregator` |
| `maintenance` | `CleanupJob` (abgelaufene Datensätze, alte Audit-Dateien), `KeyRotationJob` |

### Struktur nach MVI-Prinzip

"Eine Methode geht rein, die UI reagiert nur auf den Zustand", ohne Framework:

- **Intent:** Jede Aktion ist genau ein POST. Die Route übersetzt ihn nur in einen Typ, z. B. `AdminIntent.DisableUser(id)`.
- **Reducer:** Pro Bereich genau eine Funktion `fun handle(intent): Outcome`. Hier liegt die ganze Logik: Prüfung, DB-Änderung, Audit-Eintrag. Ohne Ktor testbar.
- **State und View:** Danach folgt ein Redirect (Post/Redirect/Get). Der GET lädt den Zustand (z. B. `AdminState`) und rendert ihn mit einer reinen Funktion `fun FlowContent.adminView(state)`. Die View kennt keine Services und entscheidet nichts.
- **Im Browser:** `dispatch(event)` ändert den Zustand, `render(state)` setzt nur `data-state="idle|waiting|success|error"`. Alles Sichtbare, auch Animationen, hängt in CSS an diesem Attribut.

### Ablauf Login (Authorization Code + PKCE)

1. App leitet zu `GET /authorize?response_type=code&client_id=..&redirect_uri=..&scope=openid ..&state=..&nonce=..&code_challenge=..&code_challenge_method=S256`.
2. Kodic prüft Client und Redirect-URI (exakter Stringvergleich). Ungültig: Fehlerseite, **nie** Redirect.
3. Weitere Fehler (PKCE fehlt bei Pflicht, Scope ohne `openid` ...): Redirect mit `error` und `state` zur App.
4. Gültige Session vorhanden, kein `prompt=login`, `max_age` nicht überschritten und, bei einer App mit `always_passkey`, letzter Passkey-Login höchstens 60 s her: weiter mit 6.
5. Sonst: Redirect auf `/login?return=<ursprüngliche /authorize-URL>`. Passkey-Login, neue Session (eine alte wird widerrufen), danach zurück zur `return`-URL, die erneut vollständig validiert wird. `return` muss mit `/authorize?` beginnen.
6. Hat der Client `allowedGroups` und der Benutzer ist in keiner davon: Redirect mit `access_denied`, Audit-Eintrag.
7. Auth-Code erzeugen (32 Byte, 60 s gültig, einmalig, Hash in DB), Redirect `redirect_uri?code=..&state=..&iss=..`.
8. App ruft `POST /token` mit Code, `code_verifier` und ggf. Client-Secret auf. Kodic gibt `access_token` (opak) und `id_token` (JWT RS256) zurück.
9. App ruft optional `GET /userinfo` mit dem Access-Token.

## 5. Technische Entscheidungen

Versionen gegen Maven Central geprüft am 11.12.2026. Regel: immer die neueste nachweisbar veröffentlichte Version.

| Entscheidung | Optionen | Wahl | Begründung |
|---|---|---|---|
| Sprache/Laufzeit | - | Kotlin 2.5.0, Amazon Corretto 25, Bytecode 25 | Marvins Standard. Kein Java-21-Ziel wie bei Dirl |
| Build | Ktor-Plugin, Shadow | Gradle 9.9.3, Shadow, `gradle.lockfile` | Wie Dirl |
| HTTP-Server | Netty, Jetty, CIO | Ktor 3.6.3, CIO | Wie KNot und Dirl |
| HTTP-Client | JDK HttpClient, Ktor Client | Ktor Client CIO mit `HttpRequestRetry` | Wiederholung für Webhooks in drei Zeilen |
| Datenbank | SQLite, H2 | SQLite (`sqlite-jdbc` 3.55.0.0) | Von außen lesbar, eine Datei |
| ORM | Exposed DSL, DAO | Exposed 1.6.2 DSL | Kein Entity-Caching, weniger Magie |
| WebAuthn | Yubico, webauthn4j | Yubico `webauthn-server-core` 2.10.1 | Höhere API (start/finish, JSON), ausgereift. webauthn4j glänzt bei Attestation, die wir mit `attestation=none` nicht nutzen |
| JOSE | Nimbus, jose4j, jjwt | `nimbus-jose-jwt` 10.11.1 (Connect2id) | Standard auf der JVM, Basis von Spring Security. Code liegt auf Bitbucket |
| OIDC-Endpunkte | Nimbus SDK, Spring AS, selbst | Selbst | Fünf Endpunkte, gezielt testbar. Absicherung durch die OpenID Conformance Suite |
| Signatur | RS256, ES256, EdDSA | RS256 (RSA 3072) | Von OIDC als Default vorgeschrieben, jede App kann es |
| Hash für Tokens | SHA-256, SHA-512 | SHA-256 | 256 Bit Zufall pro Token, auch gegen Quantenrechner ausreichend. PKCE `S256` schreibt SHA-256 ohnehin vor |
| Access-Token | JWT, opak | Opak, 1 h | Sofort widerrufbar, Apps nutzen es nur für `/userinfo` |
| UI | Compose, htmx, kotlinx.html | kotlinx.html, klassische Formulare | Wenige Seiten, Post/Redirect/Get |
| Icons | Icon-Font, SVG | Material Symbols Rounded als Inline-SVG-Pfade in `Icons.kt` (Apache 2.0, NOTICE) | Wie Kovexy. Kein Font-Download, kein Request |
| Schrift | Web-Font, System | Systemschriften | Schnell, keine externen Requests |
| Audit-Log | SQLite, jsonl | `jsonl`, eine Datei pro Monat | Einfacher. Nur wichtige Ereignisse, Filtern beim Lesen |
| Session-Cookie | Ktor Sessions, eigenes | Eigenes Cookie `__Host-kodic_session`, Hash in DB | Wenig Magie, Widerruf über DB |
| Logging | - | Klogger mit SLF4J-Provider | Wie Dirl |
| Versionsanzeige | Manifest, generiert | `BuildConfig` (Version und Build-Zeit), bei jedem Build in `build/` erzeugt | Wie Dirl, im Startlog und für Angemeldete unten auf jeder Seite sichtbar, vor der Anmeldung nicht |
| Config | - | JSON, kotlinx.serialization 1.13.0, `ignoreUnknownKeys = false` | Konvention |
| Tests | - | kotlin-test, Ktor test-host, Playwright 1.66.1 (Java) | Ende-zu-Ende mit virtuellem Authenticator |

KotNexLib entfällt. `ResultOf2` wird als eigene kleine Datei übernommen (wie in Dirl), Argumente werden ohne `ArgsInterpreter` gelesen.

## 6. Konfiguration (`config.json`)

Nur, was man wirklich ändert. Alles andere sind feste, gute Standardwerte (Abschnitt 6.1).

| Feld | Typ | Default | Beschreibung |
|---|---|---|---|
| `issuer` | String | - (Pflicht) | Öffentliche Basis-URL, z. B. `https://auth.example.com`. `https` außer bei `localhost`. Ohne Pfad, Query und Fragment |
| `host` | String | `127.0.0.1` | Bind-Adresse |
| `port` | Int | `8090` | Port |
| `dataDir` | String | `data` | Ordner für DB, Schlüssel und Audit-Log. Mit systemd `DynamicUser` `/var/lib/kodic` |
| `rpName` | String | `Kodic` | Name im Passkey-Dialog |
| `sessionLifetimeHours` | Int | `12` | Absolute Lebensdauer der Kodic-Session. Höchstens `24` |
| `webhook` | `WebhookConfig?` | `null` | ohne: keine Benachrichtigungen |

Apps stehen nicht in der Config, sondern in der Tabelle `clients` (Abschnitt Datenmodell). Felder einer App:

| Feld | Beschreibung |
|---|---|
| `id` | `client_id`, beim Anlegen aus dem Namen abgeleitet (`My Dirl` wird `my-dirl`, bei Kollision `my-dirl-2`), danach fest |
| `name` | Anzeigename, erscheint auf dem Login ("Sign in to Dirl"), höchstens 60 Zeichen |
| `secret_hash` | SHA-256 des Secrets. Kodic erzeugt 48 Buchstaben und Ziffern (285 Bit), keine `-` oder `_`, die beim Abtippen verloren gehen. `null` heißt public (läuft nur im Browser oder auf dem Handy) |
| `pkce` | PKCE verlangen. Abschalten nur für Apps mit Secret, unter "Advanced", für alte Apps |
| `always_passkey` | Jede Anmeldung an dieser App verlangt den Passkey neu, auch bei laufender Session. Standard aus |
| `allowed_groups` | Leer: alle Benutzer. Sonst nur Mitglieder mindestens einer Gruppe |
| `redirect_uris` | Exakter Vergleich, 1 bis 10. `https`, `http` nur für localhost, sonst Custom-Scheme. Kein Fragment |
| `post_logout_redirect_uris` | 0 bis 10, gleiche Regeln |

Ob die App ein Secret hat, wird beim Anlegen mit "Where does it run?" entschieden ("On its own server" oder "Only in the browser or on a phone") und ändert sich danach nicht. Schickt eine App mit abgeschaltetem PKCE trotzdem eine `code_challenge`, wird sie geprüft. Kodic merkt sich das, und die Seite der App zeigt wie bei Pocket ID: "This app sends PKCE."

`WebhookConfig`: `url` (KNot-`/hook`-URL), `apiKey`, `failedLoginWindowMinutes` (Default 15).

RP-ID und Origin werden aus `issuer` abgeleitet. Ein Wechsel der Domain macht alle Passkeys unbrauchbar. Das steht in README und Startup-Log.

### 6.1 Feste Werte

| Wert | Festgelegt |
|---|---|
| Access-Token | 60 min |
| ID-Token | 60 min |
| Auth-Code | 60 s |
| Einladung, Passkey-Link | 24 h |
| Passkey-Zeremonie | 5 min |
| Rate-Limit | 20 Versuche pro Minute und IP auf Login, Passkey-Bestätigung, Einladung und Token |
| Audit-Log | 90 Tage |
| Schlüsselrotation | alle 90 Tage, neuer Schlüssel 2 Tage vorher veröffentlicht, alter bleibt 1 Tag |

## 7. Kommandozeile

| Argument | Bedeutung |
|---|---|
| `config=<path>` | Config-Datei, Default `config.json`. `config=-` liest sie von der Standardeingabe (so übergibt sie die systemd-Unit) |
| `check` | Nur die Config prüfen, dann beenden |
| `recover=<username>` | Schreibt einen "Passkey hinzufügen"-Link (24 h, einmalig) für diesen Benutzer ins Log und beendet sich. Für den ausgesperrten Admin. Wer Shell-Zugriff hat, kommt ohnehin an DB und Schlüssel, die Option öffnet also keine neue Lücke |
| `rotate-key` | Neuer Signierschlüssel sofort, der alte bleibt 1 Tag in `/jwks`. Für den Notfall (Verdacht auf Leak) |

Exit-Codes: `0` Erfolg, `1` Server konnte nicht starten (z. B. Port belegt), `64` unbekanntes Argument, `78` Config, DB oder Schlüssel abgelehnt, unbekannter Benutzer bei `recover`.

## 8. Klassen & Funktionen

Allgemein: Zeit (`clock: () -> Long`) und Zufall (`random: SecureRandom`) sind Parameter mit Default. `Main.kt` reicht die eine Uhr explizit überall durch. Erwartete Fehler sind `ResultOf2`/sealed Typen, keine Exceptions. Jeder Bereich der UI hat ein `sealed interface ...Intent` und eine `handle`-Funktion (Abschnitt 4).

### `config`

- `fun loadConfig(path: Path): ResultOf2<AppConfig, List<String>>` sammelt alle Fehler auf einmal: Issuer-Schema, `sessionLifetimeHours` außerhalb 1 bis 24, Webhook-URL kein http(s). Secrets erscheinen nie in Fehlermeldungen.

### `user`

- `UserRepository`: `create`, `findById`, `list`, `update(id, displayName, email, emailVerified, groups)`, `setDisabled`, `setAdmin`, `delete`, `countActiveAdmins`. Fehler `UsernameTaken`, `InvalidUsername`, `EmailTaken`, `LastAdmin`, `SelfAction`, `SelfRole`, `NotFound`.
- Gruppennamen: `[a-z0-9._-]{1,40}`, als Liste am Benutzer gespeichert.
- `InviteService`: `createNewUserInvite(username, displayName, email, emailVerified, groups, isAdmin)`, `createAddPasskeyInvite(userId)`, `peek`, `consume` (atomar per `UPDATE ... WHERE used_at IS NULL AND expires_at > now`), `createAdminSetupInviteIfNoUsers`.

### `passkey`

Wie im Prototyp: `KodicCredentialRepository`, `CeremonyStore`, `PasskeyService` mit `residentKey = REQUIRED`, `userVerification = REQUIRED`, `attestation = none`, `excludeCredentials`. User-Handle = 16 Byte der User-UUID.

### `session`

- `SessionService(db, clock, random, lifetime)` mit `create`, `resolve` (prüft Ablauf und ob der User deaktiviert ist), `revoke`, `revokeAll`.

### `oidc`

- `SigningKeys(file, clock, random)`: hält eine Liste von Schlüsseln mit Zustand `NEXT` (veröffentlicht, signiert noch nicht), `ACTIVE`, `RETIRING` (nur noch in `/jwks`). `fun rotateIfDue()`, `fun rotateNow()`, `val active`, `val publicJwkSet`. Beschädigte Datei: Start mit Exit 78, nie stilles Neuerzeugen.
- `ClientRepository`: `all`, `find`, `create` (erzeugt ID und Secret), `update`, `renewSecret`, `delete` (löscht offene Codes und Access-Tokens mit), `recordSignIn`, `authenticate` (Hash des gesendeten Secrets, Vergleich in konstanter Zeit). Die Prüfung der Eingaben liegt hier, nicht in den Routen.
- `AuthorizationService`: `validate`, `decide` (prüft zusätzlich `allowedGroups`). PKCE-Pflicht je nach Client.
- `CodeRepository`: Codes gehasht, `redeem` atomar. Zweiter Einlöseversuch widerruft alle Tokens aus dem Code.
- `TokenService.exchange`: Grant, Client-Auth, Code, Ablauf, Client, `redirect_uri`, `code_verifier` (falls Challenge vorhanden), User aktiv.
- `IdTokenFactory.create(...)`, `claimsFor(user, scopes)` (eine Funktion für ID-Token und UserInfo). `email_verified` aus dem Benutzer, `groups` nur mit Scope `groups`. Das ID-Token trägt zusätzlich immer `acr` "phr" (phishing-resistent) und `amr` `["pop", "mfa"]`, weil jede Session mit Passkey und Nutzerprüfung beginnt.
- `discoveryDocument(issuer)` mit `scopes_supported = openid profile email groups`.

### `audit`

- `AuditLog(dir, clock)` mit `fun record(actor, action, target, client, ip, detail)`. Eine Zeile JSON pro Ereignis, Datei `audit-YYYY-MM.jsonl`. Schreiben über einen einzigen Schreiber, nie Tokens, Codes, Links oder Secrets.
- `fun read(filter: AuditFilter, page: Int): AuditPage` liest rückwärts, filtert nach Benutzer, Aktion, App und Zeitraum.
- `AuditAction`: `LOGIN` (Passkey-Login bei Kodic), `APP_SIGN_IN` (Code für eine App ausgestellt), `LOGOUT`, `LOGIN_FAILED`, `ACCESS_DENIED_GROUP`, `CODE_REPLAYED`, `PASSKEY_ADDED`, `PASSKEY_REMOVED`, `PASSKEY_RENAMED`, `USER_INVITED`, `INVITE_REVOKED`, `USER_CREATED`, `USER_UPDATED`, `USER_DISABLED`, `USER_ENABLED`, `USER_DELETED`, `ADMIN_GRANTED`, `ADMIN_REVOKED`, `PASSKEY_LINK_CREATED`, `RECOVERY_LINK_CREATED`, `ADMIN_SETUP_LINK_CREATED`, `KEY_CREATED`, `KEY_REMOVED`.
- Fehlversuche werden zusammengefasst (z. B. "4 attempts in 2 min"), damit das Log nicht vollläuft.

### `web`

- Routen: OIDC (`/.well-known/openid-configuration`, `/jwks`, `/authorize` GET+POST, `/token`, `/userinfo` GET+POST, `/logout` GET zeigt Bestätigung, POST meldet ab), Login (`/login`, `/login/start`, `/login/finish`), Einladung (`/invite/{token}` mit `start` und `finish`), Account (`/account`, Passkeys hinzufügen, umbenennen, löschen), Admin (`/admin`, Benutzer, `/admin/users/{id}/role`, Einladungen), Apps (`/admin/apps`, `/admin/apps/new`, `/admin/apps/{id}` mit `secret` und `delete`), Passkey-Bestätigung (`/account/confirm/start`, `/account/confirm/finish`). Dazu `GET /admin/activity` (Filter als Query-Parameter), `GET /healthz` (200, wenn die DB antwortet, ohne Details), Gruppen und Mail-Status im Admin-Formular, Hinweis "unterstützt PKCE" pro App.
- `Layout.kt`: `page`, `pageHeader`, `card`, `postButton`, `iconButton`, `badge`, `chip`, Formularfelder. Tabellen werden am Handy gestapelt.
- `RateLimiter`, Body-Limit 64 KiB, `requireSameOrigin` für alle POST außer `/token` und `/userinfo`.
- Security-Header: `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; frame-ancestors 'none'; form-action 'self'; base-uri 'none'`, `Referrer-Policy: same-origin` (wie Dirl, `no-referrer` lässt Browser bei Formularen `Origin: null` senden), `X-Content-Type-Options: nosniff`, `Cache-Control: no-store` auf allem Dynamischen.

Bei der Umsetzung gefunden: Browser wenden `form-action` auch auf die Weiterleitung nach einem Formular-POST an. Die Abmeldeseite (`GET /logout`) erlaubt deshalb zusätzlich genau die Origin der registrierten `post_logout_redirect_uri`, sonst käme RP-initiated Logout nicht zur App zurück.

### `notify`

- `WebhookNotifier` mit Ktor `HttpRequestRetry` (3 Versuche, exponentielle Pause). Fehler nur ins Log, nie an den Aufrufer.
- Ereignisse: Benutzer angelegt, gelöscht, deaktiviert, Admin-Rolle vergeben oder entzogen, Passkey hinzugefügt oder entfernt, Passkey-Link oder Recovery-Link erzeugt, gebündelte Fehlversuche, Schlüssel rotiert, Admin-Setup-Link erzeugt. Nachrichten enthalten nie Links, Tokens oder Codes.

### `maintenance`

- `CleanupJob` (jede Minute): abgelaufene Codes, Access-Tokens, Sessions, Einladungen. Einmal täglich: Audit-Dateien älter als 90 Tage.
- `KeyRotationJob` (beim Start und jede Minute): `SigningKeys.rotateIfDue()`.

## 9. Datenmodell (SQLite via Exposed)

| Tabelle | Spalten |
|---|---|
| `users` | `id` UUID PK, `username` (unique, `[a-z0-9._-]{2,32}`), `display_name`, `email` (nullable, unique), `email_verified` (Default false), `groups` (Text, durch Leerzeichen getrennt), `is_admin`, `disabled`, `created_at` |
| `passkeys` | `id` UUID PK, `user_id` FK cascade, `credential_id` unique, `public_key_cose`, `signature_count`, `label`, `backup_eligible`, `backed_up`, `transports`, `created_at`, `last_used_at` |
| `invites` | `id`, `token_hash` unique, `kind` (`NEW_USER`/`ADD_PASSKEY`/`ADMIN_SETUP`), `user_id` FK nullable, `username`, `display_name`, `email`, `email_verified`, `groups`, `is_admin`, `created_at`, `expires_at`, `used_at` |
| `sessions` | `id`, `token_hash` unique, `user_id` FK cascade, `auth_time`, `expires_at` |
| `auth_codes` | `id`, `code_hash` unique, `client_id`, `user_id` FK cascade, `redirect_uri`, `scopes`, `nonce`, `code_challenge` (nullable), `auth_time`, `expires_at`, `used_at` |
| `access_tokens` | `id`, `token_hash` unique, `client_id`, `user_id` FK cascade, `scopes`, `code_id`, `expires_at`, `revoked` |
| `clients` | `id` PK, `name`, `secret_hash` (nullable), `pkce`, `always_passkey` (Default false), `allowed_groups` (Text, durch Leerzeichen getrennt), `redirect_uris` und `post_logout_redirect_uris` (eine pro Zeile), `created_at`, `last_sign_in_at` |
| `client_hints` | `client_id` PK, `sent_pkce_at` (für den Hinweis "unterstützt PKCE") |

Alle Tokens nur als SHA-256-Hash. Zeitpunkte als Unix-Millisekunden. Vor 1.0 sind brechende Änderungen am Schema erlaubt, ohne Migrationscode, aber immer angekündigt.

## 10. Design

Referenz: Design-Canvas in Claude (privat), Boards "H · Finaler Kandidat", "Icon k. · final", "Account · Horizont-Stil", "Admin · Benutzer & Einladung", "Activity · Audit-Log".

### Marke

- Wortmarke **µkodic.** in Kleinbuchstaben, der Punkt in Cyan. Der Punkt ist das wiederkehrende Markenzeichen. Das µ steht klein und hochgestellt in Cyan davor und sagt: winzig und einfach. Es gehört nur zur Wortmarke, gesprochen und technisch bleibt es Kodic bzw. `kodic`. Auf der Anmeldeseite steigt das µ als Letztes an seinen Platz (Entscheidung vom 15.12.2026).
- Icon **k.**: kleines k mit Punkt auf der Grundlinie, abgerundetes Quadrat (Radius 24 von 100), Verlaufsrand Cyan zu Violett. Eigene kräftigere Fassung für 16 und 32 px. Varianten: dunkel, hell (Punkt violett), einfarbig, maskierbar.

### Farben (Dirl-Familie)

| Rolle | Wert |
|---|---|
| Grund | `#04060F`, `#060914`, Karten `rgba(9,13,28,.94)` |
| Linien | `#1A2033`, `#2A3248` |
| Text | `#F3F5FB`, gedämpft `#A3ADC2`, schwach `#8391A7` |
| Marke | Blau `#2F6BFF`, Cyan `#22D3EE`, Violett `#8B5CF6` |
| Status | Grün nur für "ok" in Listen, Rot für Fehler, Gelb für Warnung und Schlüssel |

### Login (Horizont)

- Sternenhimmel über einem Planetenrand. Ein Lichtstreifen in Cyan und Violett gleitet langsam über den Rand.
- Wortmarke oben links (am Handy oben mittig). Sie schreibt sich beim Öffnen in 1,8 s, dann steigt das µ an seinen Platz, danach atmet nur der Punkt.
- Ruhiger Einstieg, gestaffelt, unter 2 s: Himmel und Horizont, dann Titel "Sign in to <App>", dann Passkey-Knopf, dann Text.
- Zustände über `data-state`: *bereit* (Knopf schwebt leicht), *wartet* (Licht läuft um den Rand, Horizont pulsiert, Wellen vom Knopf), *Erfolg* (violettes Leuchten, Sterne werden hell, Knopf violett mit Haken), *Fehler* (Horizont blitzt rot, Knopf schüttelt).
- Kein Strich vom Horizont zum Knopf.

### App-Seiten

- Statischer Hintergrund: Punktraster, leiser Glow, der Horizont als flacher Bogen über die ganze Breite unten. Bewegung nur auf dem Login.
- Kopfleiste mit Wortmarke, Navigation mit Icons (Account, Admin, Activity), Initialen-Avatar mit Verlaufsring, Abmelden.
- Am Handy eine Tab-Leiste unten.

### Regeln

- Kein Inline-Skript, kein `innerHTML`, kein `unsafe {}` in kotlinx.html (strenge CSP).
- JS nur für WebAuthn, Zustandswechsel und das Zeitzonen-Cookie, Richtwert höchstens 200 Zeilen in einer Datei.
- Animationen nur in CSS. Bei `prefers-reduced-motion` alles sofort und ohne Bewegung.
- Icons nur, wo sie Bedeutung tragen (Navigation, Gerätetyp, Aktionen, Status), nach Material-Regeln: einheitliche Größe 20/24 px, ein Stil, Icon-Buttons immer mit `aria-label`.
- Touch-Ziele mindestens 44 px, Kontrast mindestens 4.5:1.
- Neue Seiten werden im Browser in Desktop- und Handybreite geprüft.

## 11. Sicherheit (Zusammenfassung)

- PKCE `S256`, für public Clients Pflicht, Codes 60 s und einmalig, Redirect-URIs exakt.
- Client-Secrets erzeugt Kodic, zeigt sie einmal und speichert nur den SHA-256-Hash. Vergleich in konstanter Zeit.
- Step-up für Apps: Jede App-Änderung (anlegen, speichern, neues Secret, löschen) verlangt direkt davor den Passkey des Admins (`userVerification: required`, nur seine eigenen Passkeys). Die Bestätigung ist ein Einmal-Nachweis, an die Session gebunden, 2 Minuten gültig, im Speicher. Grund: Ohne Consent-Seite würde eine geklaute Admin-Session mit einer fremden Redirect-URI still Logins abgreifen. Jede Änderung landet im Audit und per Webhook mit den Redirect-URIs. Dasselbe gilt für Rollenwechsel (`/admin/users/{id}/role`): Admin machen oder Rolle entziehen nur mit Passkey, nie die eigene Rolle, der letzte aktive Admin bleibt. Der Rest der Benutzerverwaltung hat bewusst kein Step-up.
- Step-up für neue Passkeys: Jeder Benutzer bestätigt mit einem vorhandenen Passkey, bevor er einen neuen hinzufügt. Sonst könnte eine geklaute Session einen eigenen Passkey anlegen und sich damit jederzeit frisch anmelden. Folge: Wer nur noch eine offene Session und keinen Passkey mehr hat, braucht einen Link vom Admin.
- Empfindliche Apps (`always_passkey`): `prompt=login` und `max_age` stehen nur in der Browser-URL und lassen sich löschen. Mit dem Schalter entscheidet Kodic selbst: Code nur, wenn der letzte Passkey-Login höchstens 60 s her ist (`auth_time` der Session, fester Wert). Kein Einmal-Nachweis pro App, weil jeder Login die alte Session ersetzt und so zwei Tabs und Neuladen funktionieren. Bewusst akzeptiert: In den 60 s zählt auch der Login für eine andere App, und die eigene Session der App kann Kodic nicht beenden.
- Cookies: `__Host-` Präfix, `Secure`, `HttpOnly`, `SameSite=Lax`, `Path=/`. Ausnahme ohne `HttpOnly`: `__Host-kodic_tz`, das Skript setzt darin die Zeitzone des Browsers, nur für die Anzeige von Zeiten.
- CSRF: Origin-Prüfung bei allen Formular-POSTs. Clickjacking: `frame-ancestors 'none'`.
- Rate-Limit pro IP, `iss` im Authorization-Response (RFC 9207), keine personenbezogenen Daten im User-Handle.
- Session absolut 12 h (höchstens 24 h). Danach einmal am Tag den Passkey.
- Keine Verschlüsselung auf der Platte: Die DB enthält nur Hashes und öffentliche Passkey-Schlüssel. Geheim sind nur die Signierschlüssel, Client-Secrets liegen nur als Hash vor. Schutz über Dateirechte, `DynamicUser` und `StateDirectory`. Ob die Platte des VPS verschlüsselt ist, ist nicht zugesichert (Hetzner).
- Schlüsselrotation alle 90 Tage, damit ein altes Backup mit Schlüssel wertlos wird.
- Logs und Audit enthalten nie Tokens, Codes, Secrets oder Links. Ausnahmen, bewusst: Admin-Setup-Link beim ersten Start und `recover`-Link, beide nur im Log des Servers.
- Quantensicherheit: SHA-256 ist ausreichend. RSA- und Passkey-Signaturen wären angreifbar, gelten aber nur im Moment der Prüfung. Umstieg, sobald Browser und Apps quantensichere Verfahren können.
- systemd-Härtung: `DynamicUser`, `StateDirectory=kodic`, `NoNewPrivileges`, `ProtectSystem=strict`, `ProtectHome`, `PrivateTmp`, `CapabilityBoundingSet=`, `RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX`, `SystemCallFilter=@system-service`. Nicht `MemoryDenyWriteExecute` (bricht den JIT der JVM).

## 12. Fehlerfälle & Edge Cases

| Fall | Verhalten |
|---|---|
| Unbekannte `client_id` oder nicht registrierte `redirect_uri` | Fehlerseite, kein Redirect (sonst offener Redirector) |
| `code_challenge` fehlt (bei PKCE-Pflicht) oder Methode ≠ `S256` | Redirect mit `invalid_request` |
| `response_type` ≠ `code` | Redirect mit `unsupported_response_type` |
| Scope ohne `openid` | Redirect mit `invalid_scope` |
| `prompt=none` und keine Session | Redirect mit `login_required` |
| `prompt=login` | Neuer Passkey-Login, auch bei vorhandener Session |
| `prompt=consent` / `select_account` | Ignoriert (kein Consent, ein Konto pro Session) **[Annahme]** |
| `max_age` | Wird beachtet: ist `auth_time` älter, neuer Login |
| App mit `always_passkey`, letzter Login älter als 60 s | Neuer Passkey-Login, auch ohne `prompt` und `max_age` |
| App mit `always_passkey` und `prompt=none` | Immer Redirect mit `login_required` |
| Code zweimal eingelöst | `invalid_grant`, alle Tokens aus dem Code widerrufen |
| Code abgelaufen (> 60 s) | `invalid_grant` |
| `code_verifier` falsch | `invalid_grant` |
| `redirect_uri` beim Token-Request anders | `invalid_grant` |
| Public Client sendet Secret / Confidential ohne Secret | `invalid_client` (401) |
| Benutzer zwischen Login und Token-Request deaktiviert | `invalid_grant` |
| Benutzer deaktiviert oder gelöscht | Sessions und Access-Tokens sofort ungültig |
| Passkey-Challenge abgelaufen (> 5 min) oder Server neu gestartet | Fehlermeldung "Please try again", neue Zeremonie |
| Passkey unbekannt (gelöscht) | Fehlermeldung, Fehlversuch zählt für Webhook |
| Signaturzähler rückläufig (und nicht 0) | Login abgelehnt, Webhook-Ereignis (Hinweis auf geklonten Authenticator) |
| Letzter Passkey löschen | Abgelehnt |
| Letzten Admin löschen, deaktivieren oder herabstufen | Abgelehnt |
| Einladung abgelaufen oder benutzt | Fehlerseite |
| Username einer Einladung inzwischen vergeben | Fehlerseite beim Einlösen |
| Zwei Tabs lösen dieselbe Einladung ein | Atomarer `consume`, der zweite bekommt eine Fehlerseite |
| KNot nicht erreichbar | Log-Warnung, Login läuft normal weiter |
| `signing-key.json` beschädigt | Start abbrechen mit Exit 78, **nicht** neu erzeugen (sonst still alle Tokens ungültig) |
| Config ungültig | Alle Fehler ausgeben, Exit 78 |
| Aufruf über falschen Host (Origin ≠ Issuer) | WebAuthn schlägt fehl, Formulare lehnt `requireSameOrigin` ab |
| Neustart ohne Benutzer | Alte Setup-Einladung wird gelöscht, genau eine neue ins Log |
| `return` zeigt auf fremde Seite | Wird durch `/account` ersetzt |
| Admin deaktiviert, löscht oder stuft sich selbst herab | Abgelehnt |
| Zwei Benutzer mit derselben Mail | Abgelehnt (`EmailTaken`) |
| Request-Body > 64 KiB | 413 |
| `GET /logout` von fremder Seite | Nur Bestätigungsseite, keine Abmeldung |
| Port belegt | Exit 1 (vorher widersprüchlich 78) |
| Benutzer nicht in `allowedGroups` des Clients | Redirect mit `access_denied`, Audit `ACCESS_DENIED_GROUP` |
| `pkce: false` und Client sendet keine Challenge | Erlaubt, nur bei Clients mit Secret |
| `pkce: false` und Client sendet Challenge | Wird geprüft, Hinweis in der Admin-Seite |
| App ohne Secret und ohne PKCE | Speichern abgelehnt, solche Apps brauchen immer PKCE |
| `sessionLifetimeHours` > 24 | Config abgelehnt |
| `recover=<username>` für unbekannten Benutzer | Fehlermeldung, Exit 78 |
| Rotation fällig während des Betriebs | Neuer Schlüssel erscheint 2 Tage vorher in `/jwks`, erst dann wird damit signiert |
| Apps cachen JWKS | Durch das Vorveröffentlichen kein Problem. Unbekanntes `kid` lädt bei gängigen Bibliotheken neu |
| Audit-Datei nicht schreibbar | Log-Fehler, Login läuft weiter, `/healthz` meldet weiter 200 (Audit ist kein Betriebsrisiko) |
| Nur ein Passkey hinterlegt | Hinweis auf der Account-Seite |

## 13. Tests

| Test | Prüft | Erwartung |
|---|---|---|
| `ConfigLoaderTest.validConfig` | Vollständige gültige Datei | `Success` |
| `ConfigLoaderTest.collectsAllErrors` | http-Issuer, Pfad, falscher Port, Webhook-URL | Alle Fehler in einer Liste, API-Key nicht im Text |
| `ConfigLoaderTest.unknownKey` | Tippfehler im Feldnamen | `Failure` |
| `AuthorizationServiceTest.unknownClient` | | `ShowError` |
| `AuthorizationServiceTest.redirectUriMismatch` | Andere URI, auch nur Slash am Ende | `ShowError` |
| `AuthorizationServiceTest.missingPkce` | | `RedirectError(invalid_request)` |
| `AuthorizationServiceTest.plainPkce` | | `RedirectError(invalid_request)` |
| `AuthorizationServiceTest.noOpenidScope` | | `RedirectError(invalid_scope)` |
| `AuthorizationServiceTest.valid` | | `Valid` mit allen Feldern |
| `TokenServiceTest.happyPath` | Code + richtiger Verifier | ID-Token mit `iss`, `aud`, `sub`, `nonce`, Signatur gegen JWKS gültig |
| `TokenServiceTest.wrongVerifier` | | `invalid_grant` |
| `TokenServiceTest.codeReuse` | Zweites Einlösen | `invalid_grant`, erstes Access-Token widerrufen |
| `TokenServiceTest.expiredCode` | Uhr + 61 s | `invalid_grant` |
| `TokenServiceTest.redirectMismatch` | | `invalid_grant` |
| `TokenServiceTest.publicClientWithSecret` / `confidentialWithoutSecret` / `wrongSecret` | | `invalid_client` |
| `TokenServiceTest.disabledUser` | User nach Code deaktiviert | `invalid_grant` |
| `ClaimsTest.scopes` | `openid` allein / `profile` / `email` | Nur die passenden Claims |
| `SessionServiceTest.expiry` | Uhr nach Ablauf | `null` |
| `SessionServiceTest.disabledUser` | | `null` |
| `InviteServiceTest.singleUse` | Zweimal `consume` | Zweites Mal `null` |
| `InviteServiceTest.expired` | | `null` |
| `PasskeyServiceTest.lastPasskey` | Einzigen Passkey löschen | `LastPasskey` |
| `PasskeyVerificationTest` (nachgebauter Passkey `SoftPasskey`) | Falsche Origin, RP-ID, Challenge, Signatur, fehlende User Verification, fremder Passkey, alter Zähler | Registrierung, Login und Step-up lehnen ab |
| `CeremonyStoreTest.ttlAndSingleUse` | | Nach TTL und nach `take` weg |
| `SigningKeysTest.createThenLoad` | Erst erzeugen, dann laden | Gleicher `kid`, Datei 0600 |
| `SigningKeysTest.corruptFile` | | `Failure`, Datei unverändert |
| `OidcRoutesTest.discovery` | | Pflichtfelder, `code_challenge_methods_supported = [S256]` |
| `OidcRoutesTest.userinfo` | Gültiges / widerrufenes Token | 200 / 401 mit `WWW-Authenticate` |
| `WebhookNotifierTest` | Fake-Server | Richtiger Header und JSON, Fehler bricht nichts ab |
| `AuthorizationServiceTest.promptNoneWithoutSession` / `maxAgeExceeded` | | `login_required` / neuer Login |
| `LoginReturnTest.rejectsForeignReturn` | `return=https://evil` | `/account` |
| `LogoutTest.getShowsConfirmation` / `postWithUnregisteredRedirect` | | Keine Abmeldung / Redirect auf `/login` |
| `UserRepositoryTest.lastAdmin` / `selfDisable` / `duplicateEmail` | | `LastAdmin` / `SelfAction` / `EmailTaken` |
| `RateLimiterTest.windowResets` | 21. Versuch, dann Uhr + 60 s | Abgelehnt, dann wieder erlaubt |
| `OriginCheckTest.rejectsForeignOrigin` | POST mit fremdem `Origin` | 403 |
| `CleanupJobTest.deletesOnlyExpired` | | Gültige Einträge bleiben |
| `BootstrapTest.onlyOneSetupInvite` | Zwei "Starts" ohne User | Nur der zweite Link gültig |
| `ClientRepositoryTest` | public App mit PKCE aus, schlechte Redirect-URIs, ungültige Gruppe, ID-Kollision | Fehler mit Meldung, `dirl-2`, Secret nur als Hash |
| `AppManagementTest` | App-Änderung ohne, mit fremder, abgelaufener oder doppelt benutzter Bestätigung | Abgelehnt, nichts gespeichert |
| `AlwaysPasskeyTest` | App mit `always_passkey`: Parameter gelöscht, Return-URL direkt geöffnet, 60 s und 61 s, zwei Tabs, `prompt=none`, kopierte Session mit eigenem Passkey, App ohne Schalter | Ohne frischen Login kein Code, danach ohne Schleife, App ohne Schalter unverändert |
| `AdminRoleTest` | Rollenwechsel ohne Bestätigung, eigene Rolle, Nicht-Admin, neuer Admin entzieht dem ersten die Rolle | Nur mit Bestätigung, eigene Rolle abgelehnt, Rolle sofort weg |
| `ConfigLoaderTest.sessionLifetimeTooLong` | 25 h | Fehler |
| `AuthorizationServiceTest.pkceOptionalForConfidential` | `pkce: false`, keine Challenge | `Valid` |
| `AuthorizationServiceTest.groupDenied` | Benutzer ohne erlaubte Gruppe | `access_denied` |
| `TokenServiceTest.challengeCheckedEvenIfOptional` | `pkce: false`, Challenge gesendet, falscher Verifier | `invalid_grant` |
| `ClaimsTest.groupsAndEmailVerified` | Scope `groups`, `email_verified` aus dem Benutzer | Passende Claims |
| `SigningKeysTest.rotation` | Uhr + 88 d, + 90 d, + 91 d | Neuer Schlüssel erst veröffentlicht, dann aktiv, alter dann entfernt |
| `AuditLogTest.filterAndPaging` | Einträge über zwei Monatsdateien | Richtige Reihenfolge, Filter greifen, keine Secrets |
| `RecoverTest.writesLinkForKnownUser` | `recover=alex` | Link gültig, Audit-Eintrag |
| `HealthTest` | DB erreichbar | 200 |
| `EndToEndTest` (Playwright, virtueller Authenticator) | Einrichtung, Dirl im UI anlegen mit Passkey-Bestätigung, Secret einmal, OIDC-Login, Abmelden, Einladung, App auf Gruppe beschränkt | Code eingetauscht, ID-Token gültig, Session weg |

Zusätzlich vor 1.0 und bei Änderungen an den OIDC-Endpunkten: **OpenID Conformance Suite** von Hand über die gehostete Suite der OpenID Foundation gegen eine per HTTPS erreichbare Instanz. Nur zum Testen, keine kostenpflichtige Zertifizierung. Nicht in der CI, weil der Passkey-Login interaktiv ist; jeder Fund der Suite bekommt einen Routen-Test.

Der Test `createTestUser("a")` aus dem Prototyp scheitert an der Mindestlänge des Benutzernamens und wird korrigiert.

## 14. Offene Punkte

| # | Punkt | Stand |
|---|---|---|
| O1 | Eigenes Favicon per Config | Billig und nützlich, noch nicht entschieden. Hintergrundbild ist gestrichen |
| O2 | Refresh-Tokens | Nicht in v1, auf Wunsch nachrüsten |
| O3 | Docker-Image | Umgesetzt am 27.12.2026, gebaut und getestet in der CI, veröffentlicht ab dem nächsten Release nach 0.8.0 |
| O4 | Pro Ziel-App prüfen: PKCE-Unterstützung, Verhalten nach Ablauf des Access-Tokens, Gruppen-Claim | Vor dem Einsatz, Ergebnis in `docs/` |

## 15. Umsetzungsschritte

Stand 11.12.2026: Alle Schritte sind umgesetzt und getestet (Unit-, Routen- und Browser-Tests). Offen ist nur der Lauf der Conformance Suite. Stand 13.12.2026: Die OIDC-Endpunkte haben je eine Klasse mit Routen-Tests für alle Fehlerfälle. Am 13.12.2026 lief die gehostete Conformance Suite (Basic OP, 35 Tests) ohne Fehler, nur mit erwarteten Warnungen und übersprungenen Tests.

1. Projekt nach `Kodic/` verschieben und umbenennen (Paket, JAR, Cookie, DB-Datei, systemd-Unit, Texte). Git macht Marvin.
2. Build wie Dirl: Shadow, `gradle.lockfile`, Klogger-SLF4J-Provider, Kotlin 2.5.0, Corretto 25, aktuelle Versionen.
3. KotNexLib durch eigene `ResultOf2.kt` ersetzen.
4. Konfiguration verschlanken (feste Werte), Ungereimtheiten und den kaputten Test beheben.
5. Features: Gruppen und `allowedGroups`, `email_verified`, PKCE pro Client mit Hinweis, Recovery, Rotation, Audit-Log und Activity-Seite, `/healthz`, Webhook-Wiederholung.
6. UI nach Abschnitt 10, MVI-Struktur.
7. Doku wie Dirl: kurze README (Status PoC, Fat-JAR vor 1.0, Docker für 1.0), `docs/` mit usage, configuration, deployment (inkl. Backup), security, development, decisions. Konzept nach `docs/`, dazu `CLAUDE.md`, GitHub Actions (Build mit Tests und Browser-Tests, Release mit JAR und Prüfsumme).
8. Playwright-Test und Lauf der Conformance Suite.
