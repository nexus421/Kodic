package bayern.kickner.kodic

import bayern.kickner.kodic.passkey.Answer
import bayern.kickner.kodic.passkey.CeremonyStart
import bayern.kickner.kodic.passkey.SoftPasskey
import bayern.kickner.kodic.web.SESSION_COOKIE
import bayern.kickner.kodic.web.authorizeParameters
import bayern.kickner.kodic.web.authorizeUrl
import bayern.kickner.kodic.web.basicHeader
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jwt.SignedJWT
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** The two lines of deploy/docker-compose.yml the test replaces: by the image to test and by a free port. */
private const val COMPOSE_IMAGE = "ghcr.io/nexus421/kodic:latest"
private const val COMPOSE_PORT = "127.0.0.1:8090:8090"

private const val CALLBACK = "https://dirl.example.com/auth/callback"

/**
 * Runs the Docker image the way docs/deployment.md "Docker" tells users to: with deploy/docker-compose.yml itself, a
 * config made from config.example.json, config and data directory owned by UID 10001. Then it goes through a whole
 * first run over the published port: setup link from the log, first admin, an app, a sign-in to it with token
 * exchange. After that it replaces the container as an update does and recovers the admin on the command line.
 * Passkeys come from [SoftPasskey].
 *
 * Runs only through `./gradlew dockerImageTest` with `KODIC_DOCKER_IMAGE` (the image to test) and fails without it, so
 * CI cannot skip it unnoticed. Needs docker with the compose plugin.
 */
@Tag("docker")
class DockerImageTest {
    private val image = System.getenv("KODIC_DOCKER_IMAGE")?.ifBlank { null } ?: fail("KODIC_DOCKER_IMAGE is not set, see docs/development.md")
    private val port = ServerSocket(0).use { it.localPort }
    private val issuer = "http://localhost:$port"
    private val project = "kodic-image-test-$port"
    private val dir: File = Files.createTempDirectory("kodic-docker").toFile()
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build()

    /** The app as Kodic created it. */
    private class App(val clientId: String, val secret: String)

    @BeforeEach
    fun start() {
        val compose = File("deploy/docker-compose.yml").readText()
        listOf(COMPOSE_IMAGE, COMPOSE_PORT).forEach { assertContains(compose, it) }
        File(dir, "docker-compose.yml").writeText(compose.replace(COMPOSE_IMAGE, image).replace(COMPOSE_PORT, "127.0.0.1:$port:8090"))

        // What the docs tell users to change in the example, everything else has to fit the image as it is
        val example = Json.parseToJsonElement(File("config.example.json").readText()).jsonObject
        File(dir, "config.json").writeText(JsonObject(example + mapOf("issuer" to JsonPrimitive(issuer), "host" to JsonPrimitive("0.0.0.0"))).toString())
        File(dir, "data").mkdir()
        // The owner and modes docs/deployment.md asks for. The test user cannot chown, a throwaway container can
        asRoot("chown 10001:10001 /work/data /work/config.json && chmod 0700 /work/data && chmod 0400 /work/config.json")

        compose("up", "-d")
        awaitHealthy()
    }

    @AfterEach
    fun stop() {
        runCatching { compose("down", "--timeout", "5") }
        val owner = "${Files.getAttribute(dir.toPath(), "unix:uid")}:${Files.getAttribute(dir.toPath(), "unix:gid")}"
        runCatching { asRoot("chown -R $owner /work") }
        dir.deleteRecursively()
    }

    @Test
    fun `a first run survives an update and recover lets the admin back in`(): Unit {
        assertRestricted()
        val passkey = SoftPasskey()
        val setupPath = linkIn(log())
        val session = redeem(setupPath, passkey, """{"username":"ada","displayName":"Ada Lovelace"}""")
        val app = addApp(session, passkey)
        val keyId = signInToApp(session, app)

        // What docker compose pull and up -d do: a new container with the same config and data
        compose("up", "-d", "--force-recreate")
        awaitHealthy()
        assertFalse(log().contains("/invite/"), "with the old data there is no second setup")
        assertEquals(keyId, signInToApp(signIn(passkey), app), "the signing key must be the same after an update")

        // The command line tools as docs/deployment.md describes them for Docker
        compose("stop")
        val recoverPath = linkIn(compose("run", "--rm", "-T", "kodic", "recover=ada"))
        compose("start")
        awaitHealthy()
        val newPasskey = SoftPasskey()
        redeem(recoverPath, newPasskey)
        signInToApp(signIn(newPasskey), app)

        val files = compose("exec", "-T", "kodic", "ls", "/var/lib/kodic")
        listOf("kodic.db", "signing-keys.json", "audit").forEach { assertContains(files, it) }
        assertFalse(log().contains(app.secret), "a client secret must never be logged")
    }

    /** The process runs as UID 10001 without any capability and can write nothing outside the data directory and `/tmp`. */
    private fun assertRestricted() {
        val status = compose("exec", "-T", "kodic", "cat", "/proc/1/status").lines()
            .associate { it.substringBefore(":") to it.substringAfter(":").trim() }
        assertEquals("10001", status["Uid"]?.substringBefore("\t"))
        assertEquals("0000000000000000", status["CapEff"])
        assertEquals("0000000000000000", status["CapBnd"])
        assertEquals("1", status["NoNewPrivs"])
        assertEquals("read-only", compose("exec", "-T", "kodic", "sh", "-c", "touch /var/tmp/x 2>/dev/null && echo writable || echo read-only").trim())
    }

    /** Redeems the invite or passkey link at [path] with [passkey], the setup with the [profile] of the admin. Returns the new session. */
    private fun redeem(path: String, passkey: SoftPasskey, profile: String = "{}"): String {
        assertEquals(200, get(path).statusCode(), "the link must open")
        val start = ceremony("$path/start", null, profile)
        return sessionOf(postJson("$path/finish", null, """{"ceremonyId":"${start.ceremonyId}","label":"Test","credential":${passkey.register(start, Answer(origin = issuer))}}"""))
    }

    /** Signs in with [passkey] and returns the new session. */
    private fun signIn(passkey: SoftPasskey): String {
        val start = ceremony("/login/start", null)
        return sessionOf(postJson("/login/finish", null, """{"ceremonyId":"${start.ceremonyId}","credential":${passkey.signIn(start, Answer(origin = issuer))}}"""))
    }

    /** Adds Dirl as an app, confirmed with [passkey] as every app change. */
    private fun addApp(session: String, passkey: SoftPasskey): App {
        val start = ceremony("/account/confirm/start", session)
        val confirmed = postJson("/account/confirm/finish", session, """{"ceremonyId":"${start.ceremonyId}","credential":${passkey.signIn(start, Answer(origin = issuer))}}""")
        val confirmation = json(confirmed).getValue("confirmation").jsonPrimitive.content
        val page = postForm(
            "/admin/apps",
            mapOf("name" to "Dirl", "runs" to "server", "redirectUris" to CALLBACK, "access" to "everyone", "confirmation" to confirmation),
            "Cookie" to "$SESSION_COOKIE=$session"
        )
        assertEquals(200, page.statusCode(), page.body())
        return App(fieldValue(page.body(), "client-id"), fieldValue(page.body(), "client-secret"))
    }

    /** The whole sign-in of [app] with the [session]: code, tokens, signature and claims. Returns the ID of the signing key. */
    private fun signInToApp(session: String, app: App): String {
        val authorized = get(authorizeUrl(authorizeParameters() + mapOf("client_id" to app.clientId, "redirect_uri" to CALLBACK)), session)
        val location = authorized.headers().firstValue("Location").orElse("")
        assertTrue(location.startsWith("$CALLBACK?"), "expected a redirect to the app, got HTTP ${authorized.statusCode()} $location")
        val code = URLDecoder.decode(Regex("[?&]code=([^&]+)").find(location)?.groupValues?.get(1) ?: fail("No code in $location"), Charsets.UTF_8)

        val tokens = json(
            postForm(
                "/token",
                mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to CALLBACK, "code_verifier" to TEST_VERIFIER),
                "Authorization" to basicHeader(app.clientId, app.secret)
            )
        )
        val idToken = SignedJWT.parse(tokens.getValue("id_token").jsonPrimitive.content)
        val key = JWKSet.parse(get("/jwks").body()).getKeyByKeyId(idToken.header.keyID).toRSAKey()
        assertTrue(idToken.verify(RSASSAVerifier(key)))
        assertEquals(issuer, idToken.jwtClaimsSet.issuer)
        assertEquals("ada", idToken.jwtClaimsSet.getStringClaim("preferred_username"))
        return key.keyID
    }

    /** Runs `docker` with [args] in the directory of the compose file and returns its output, fails unless it exits with 0. */
    private fun docker(vararg args: String): String {
        val process = ProcessBuilder("docker", *args).directory(dir).redirectErrorStream(true).start()
        process.outputStream.close()
        val output = process.inputStream.readBytes().decodeToString()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "docker ${args.joinToString(" ")} failed: $output" }
        return output
    }

    private fun compose(vararg args: String): String = docker("compose", "--project-name", project, *args)

    /** The log of the current container. */
    private fun log(): String = compose("logs", "--no-color", "--no-log-prefix", "kodic")

    /** Runs [script] as root in a throwaway container of the image, with the test directory at `/work`. */
    private fun asRoot(script: String) {
        docker("run", "--rm", "--user", "0:0", "--network", "none", "--entrypoint", "/bin/sh", "-v", "$dir:/work", image, "-c", script)
    }

    /** Waits until `/healthz` answers over the published port, fails with the container log when it never does. */
    private fun awaitHealthy() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (System.nanoTime() < deadline) {
            if (runCatching { get("/healthz").statusCode() }.getOrNull() == 200) return
            Thread.sleep(250)
        }
        fail("No /healthz within 60 s: ${log()}")
    }

    /** The path of the one invite or passkey link in [output]. */
    private fun linkIn(output: String): String =
        Regex(Regex.escape(issuer) + "(/invite/[A-Za-z0-9_-]+)").findAll(output).map { it.groupValues[1] }.distinct().singleOrNull() ?: fail("Expected one link in: $output")

    /** The value of the input [id] in [html]. */
    private fun fieldValue(html: String, id: String): String =
        Regex("<input[^>]* id=\"$id\"[^>]* value=\"([^\"]+)\"").find(html)?.groupValues?.get(1) ?: fail("No field $id on the page")

    /** The session cookie a finished passkey ceremony sets. The JDK's cookie handling never sends `Secure` cookies over `http`. */
    private fun sessionOf(response: HttpResponse<String>): String =
        response.headers().allValues("Set-Cookie").firstOrNull { it.startsWith("$SESSION_COOKIE=") }?.substringAfter("=")?.substringBefore(";")
            ?: fail("No session, HTTP ${response.statusCode()} ${response.body()}")

    private fun ceremony(path: String, session: String?, body: String = "{}"): CeremonyStart {
        val response = postJson(path, session, body)
        return CeremonyStart(json(response).getValue("ceremonyId").jsonPrimitive.content, response.body())
    }

    private fun json(response: HttpResponse<String>): JsonObject {
        assertEquals(200, response.statusCode(), response.body())
        return Json.parseToJsonElement(response.body()).jsonObject
    }

    private fun get(path: String, session: String? = null): HttpResponse<String> =
        send(request(path).apply { if (session != null) header("Cookie", "$SESSION_COOKIE=$session") })

    private fun postJson(path: String, session: String?, body: String): HttpResponse<String> = send(
        request(path).header("Origin", issuer).header("Content-Type", "application/json")
            .apply { if (session != null) header("Cookie", "$SESSION_COOKIE=$session") }
            .POST(HttpRequest.BodyPublishers.ofString(body))
    )

    private fun postForm(path: String, fields: Map<String, String>, header: Pair<String, String>): HttpResponse<String> = send(
        request(path).header("Origin", issuer).header("Content-Type", "application/x-www-form-urlencoded").header(header.first, header.second)
            .POST(HttpRequest.BodyPublishers.ofString(fields.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }))
    )

    private fun request(path: String): HttpRequest.Builder = HttpRequest.newBuilder(URI(issuer + path)).timeout(Duration.ofSeconds(30))

    private fun send(request: HttpRequest.Builder): HttpResponse<String> = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
}
