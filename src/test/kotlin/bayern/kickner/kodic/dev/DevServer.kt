package bayern.kickner.kodic.dev

import bayern.kickner.kodic.db.openDatabase
import bayern.kickner.kodic.main
import bayern.kickner.kodic.oidc.Client
import bayern.kickner.kodic.oidc.ClientRepository
import bayern.kickner.kodic.security.sha256Hex
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

private const val KODIC = "http://localhost:18080"
private const val DEMO = "http://localhost:18081"

/**
 * Local development (`./gradlew devRun`): writes `build/dev/config.json` once, adds two demo apps to the database,
 * starts a tiny demo app on [DEMO] and Kodic on [KODIC]. The demo app signs in with PKCE and shows the claims it got. Never part of the JAR.
 */
fun main() {
    val directory = Path.of("build/dev")
    Files.createDirectories(directory)
    val config = directory.resolve("config.json")
    val data = directory.resolve("data").toAbsolutePath()
    if (Files.exists(config).not()) {
        Files.writeString(
            config,
            """
            {
              "issuer": "$KODIC",
              "port": 18080,
              "dataDir": "$data"
            }
            """.trimIndent()
        )
    }
    seedApps(data)
    DemoApp().start()
    println("Demo app on $DEMO, Kodic on $KODIC. The setup link for the first admin is in the log below.")
    main(arrayOf("config=$config"))
}

/** Adds the demo app (public, PKCE) and a family-only app once, so a fresh dev setup can sign in right away. */
private fun seedApps(data: Path) {
    Files.createDirectories(data)
    val clients = ClientRepository(openDatabase(data.resolve("kodic.db")))
    if (clients.find("demo") == null) {
        clients.insert(Client("demo", "Demo App", null, redirectUris = listOf("$DEMO/callback"), postLogoutRedirectUris = listOf("$DEMO/")))
    }
    if (clients.find("family-only") == null) {
        clients.insert(Client("family-only", "Family Photos", sha256Hex("dev-secret-dev-secret-dev-secret-123"), pkce = false, allowedGroups = listOf("family"), redirectUris = listOf("$DEMO/callback")))
    }
}

/** A minimal OpenID Connect client: authorization code with PKCE, shows the ID token claims. */
private class DemoApp {
    private val random = SecureRandom()
    private val verifiers = ConcurrentHashMap<String, String>()
    private val http = HttpClient.newHttpClient()

    fun start() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 18081), 0)
        server.createContext("/") { exchange ->
            when (exchange.requestURI.path) {
                "/callback" -> callback(exchange)
                else -> home(exchange)
            }
        }
        server.start()
    }

    private fun home(exchange: HttpExchange) {
        val state = token()
        val verifier = token()
        verifiers[state] = verifier
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val authorize = "$KODIC/authorize?response_type=code&client_id=demo&redirect_uri=${encode("$DEMO/callback")}" +
            "&scope=${encode("openid profile email groups")}&state=$state&code_challenge=$challenge&code_challenge_method=S256"
        respond(exchange, "<h1>Demo App</h1><p><a href=\"$authorize\">Sign in with Kodic</a></p>")
    }

    private fun callback(exchange: HttpExchange) {
        val query = exchange.requestURI.rawQuery.orEmpty().split("&").filter { it.contains("=") }
            .associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }
        val error = query["error"]
        val verifier = query["state"]?.let { verifiers.remove(it) }
        if (error != null || verifier == null) return respond(exchange, "<h1>Not signed in</h1><p>${escape(error ?: "unknown state")}</p><p><a href=\"/\">Again</a></p>")

        val form = "grant_type=authorization_code&code=${encode(query["code"].orEmpty())}&redirect_uri=${encode("$DEMO/callback")}&client_id=demo&code_verifier=$verifier"
        val response = http.send(
            HttpRequest.newBuilder(URI("$KODIC/token")).header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),
            HttpResponse.BodyHandlers.ofString()
        ).body()
        val idToken = "\"id_token\":\"([^\"]+)\"".toRegex().find(response)?.groupValues?.get(1)
        val claims = idToken?.split(".")?.get(1)?.let { String(Base64.getUrlDecoder().decode(it)) } ?: response
        val logout = "$KODIC/logout?client_id=demo&post_logout_redirect_uri=${encode("$DEMO/")}"
        respond(exchange, "<h1>Signed in</h1><pre>${escape(claims)}</pre><p><a href=\"/\">Again</a> · <a href=\"$logout\">Sign out at Kodic</a></p>")
    }

    private fun respond(exchange: HttpExchange, body: String) {
        val bytes = "<!doctype html><meta charset=utf-8><body style=\"font:16px system-ui;background:#0A0D16;color:#F3F5FB;padding:40px\">$body".toByteArray()
        exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun token(): String = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
