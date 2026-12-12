# Kritische Prüfung: Konzept Keyp

> **Historisch:** Diese Prüfung bezieht sich auf den ersten Entwurf unter dem Arbeitstitel Keyp. Ihre Ergebnisse sind in `konzept.md` eingearbeitet, das inzwischen Kodic heißt und die Entscheidungen vom 11.12.2026 enthält.

Stand: 11.12.2026. Geprüft wurde `konzept.md` gegen die Anforderungen F1 bis F12 und N1 bis N6.

Legende: **K** = eindeutige Korrektur, direkt ins Konzept eingearbeitet. **E** = Entscheidung nötig, als Annahme ins Konzept (Abschnitt 12) aufgenommen.

## 1. Abdeckung der Anforderungen

| Anforderung | Abgedeckt | Befund |
|---|---|---|
| F1 Code Flow | ja | |
| F2 PKCE S256 Pflicht | ja | |
| F3 Passkey discoverable | ja | |
| F4 kein Passwort/Mail/TOTP | ja | |
| F5 Discovery, JWKS, Token, UserInfo, Logout | teilweise | **P1** Logout war nur als Route genannt, Verhalten fehlte |
| F6 Clients nur in Config | ja | |
| F7 Einladungslinks | ja | |
| F8 eigene Passkeys verwalten | ja | |
| F9 Admin-Funktionen | teilweise | **P2** Bearbeiten von Mail/Anzeigename stand nur in Annahme A13, nicht in F9 und nicht in den Routen |
| F10 Webhook | ja | **P3** Unklar, ob Einladungslinks im Webhook stehen |
| F11 Setup-Link | teilweise | **P4** Verhalten bei mehrfachem Neustart ohne Benutzer fehlte |
| F12 Claims | ja | |
| N1 sicher per Default | teilweise | siehe Abschnitt 2 |
| N2 bis N6 | ja | **P5** Klogger und KotNexLib liegen auf `maven.kickner.bayern`, auch dieser Host muss für den Build erreichbar sein |

## 2. Schwachstellen

| # | Befund | Art | Lösung |
|---|---|---|---|
| S1 | `PendingAuthorization` im In-Memory-Store war unnötige Zustandshaltung (Neustart verliert laufende Logins, keine Klasse dafür definiert) | K | Login-Seite bekommt die ursprüngliche `/authorize`-URL als `return`-Parameter. Nach dem Login wird dorthin zurückgeleitet und alles erneut validiert. Zustandslos, und `return` wird auf das Präfix `/authorize?` beschränkt (kein offener Redirect) |
| S2 | CSP `form-action` mit allen Redirect-URIs war unnötig breit | K | Der Login endet per `fetch` und `location.assign`, nicht per Formular. `form-action 'self'` reicht |
| S3 | Rate-Limiter war gefordert, aber keine Klasse definiert | K | `RateLimiter` im Paket `web` ergänzt |
| S4 | Session-Fixation nicht behandelt | K | Beim Login wird eine vorhandene Session widerrufen und immer eine neue erzeugt |
| S5 | "Atomar" bei `consume` nicht konkretisiert | K | `UPDATE ... SET used_at = now WHERE hash = ? AND used_at IS NULL AND expires_at > now`, Erfolg nur bei genau einer geänderten Zeile |
| S6 | Issuer mit Pfad (`https://host/auth`) würde Cookie-Präfix `__Host-` (verlangt `Path=/`) und RP-ID-Ableitung brechen | K | Config-Validierung: Issuer ohne Pfad, Query und Fragment |
| S7 | Zwei Benutzer mit derselben Mail würden in Apps, die über Mail verknüpfen, im selben Konto landen | K | `email` ist unique (wenn gesetzt) |
| S8 | Kein CORS: Single-Page-Apps (öffentliche Clients im Browser) können `/token` nicht aufrufen | E | A14: v1 ohne CORS, nur serverseitige Apps und native Apps |
| S9 | Kein Prozess für Schlüsselrotation | E | A15: v1 ohne Rotation. Manuell: Datei löschen beendet alle Sessions der Apps beim nächsten Token-Check. Später: zweiter Schlüssel im JWKS |
| S10 | Admin-Aktionen ohne erneute Bestätigung (eine gestohlene Session reicht für alles) | E | A16: v1 ohne Step-up. Option später: destruktive Admin-Aktionen nur, wenn `auth_time` jünger als 15 Minuten |
| S11 | `trustForwardedHeaders = true` ist gefährlich, wenn Keyp ohne Proxy erreichbar ist | K | Default bleibt `true` (Bind auf 127.0.0.1), aber Warnung im Log, wenn `host` nicht Loopback ist und der Wert `true` ist |

## 3. Schlüssigkeit

| # | Befund | Art | Lösung |
|---|---|---|---|
| L1 | Abschnitt 4 sagt "ID im Formular", Abschnitt 7 hat dafür keine Klasse | K | Durch S1 erledigt |
| L2 | A13 (Admin ändert Mail/Name) widersprach F9 (nicht erwähnt) | K | F9 ergänzt, Route `POST /admin/users/{id}` ergänzt |
| L3 | Ereignis `AddPasskeyLinkCreated` ohne Aussage, ob der Link enthalten ist | K | Webhook-Nachrichten enthalten nie Links oder Tokens, nur Benutzername und Zeitpunkt |

## 4. Nicht bedachte Fehlerfälle

| # | Fall | Art | Verhalten |
|---|---|---|---|
| E1 | Neustart ohne Benutzer erzeugt jedes Mal einen neuen Setup-Link, alte bleiben gültig | K | Vor dem Erzeugen werden offene Admin-Setup-Einladungen gelöscht. Es gibt immer höchstens einen gültigen Link |
| E2 | `/logout` per GET kann von fremden Seiten ausgelöst werden | K | `GET /logout` zeigt eine Bestätigungsseite, `POST /logout` meldet ab. `post_logout_redirect_uri` nur, wenn für den per `client_id` oder `id_token_hint` bestimmten Client registriert |
| E3 | `return`-Parameter zeigt auf fremde Seite | K | Nur relative URLs mit Präfix `/authorize?` |
| E4 | Admin deaktiviert sich selbst | K | Abgelehnt (wie "letzter Admin") |
| E5 | Doppelte Passkey-Registrierung desselben Authenticators | K | `excludeCredentials` ist schon vorgesehen, zusätzlich Unique-Index auf `credential_id` |
| E6 | Riesige Request-Bodies auf `/login/finish` | K | Body-Limit 64 KiB auf allen POST-Routen |

## 5. Unklare Annahmen zur Umsetzung

| # | Befund | Art |
|---|---|---|
| U1 | Wie `webauthn.js` Optionen und Antwort kodiert (Yubico erwartet Base64url-JSON im Format der WebAuthn-Spezifikation) | K: im Konzept präzisiert |
| U2 | Was die Login-Antwort an den Browser enthält | K: JSON `{ "redirect": "/authorize?..." }` oder `{ "redirect": "/account" }` |
| U3 | Wie Tests an die Uhr kommen | K: bereits über `clock`-Parameter gelöst, für Routen-Tests wird dieselbe Uhr in `Dependencies` gesetzt |

## 6. Fehlende Tests (ergänzt)

- `AuthorizationServiceTest.promptNoneWithoutSession`, `maxAgeExceeded`
- `LoginReturnTest.rejectsForeignReturn` (E3)
- `LogoutTest.getShowsConfirmation`, `postWithUnregisteredRedirect`
- `UserRepositoryTest.lastAdmin`, `selfDisable`, `duplicateEmail`
- `RateLimiterTest.windowResets`
- `OriginCheckTest.rejectsForeignOrigin`
- `CleanupJobTest.deletesOnlyExpired`
- `BootstrapTest.onlyOneSetupInvite` (E1)

## Ergebnis

20 Befunde direkt korrigiert (P1 bis P4 sind durch E2, L2, L3 und E1 erledigt, P5 steht im README), 3 als neue Annahmen (A14 bis A16) aufgenommen. Kritisch für den Start ist nichts davon. A8 (PKCE ohne Ausnahme) und A7 (`email_verified`) sind die beiden Annahmen, die Marvin bewusst bestätigen sollte.
