package bayern.kickner.kodic.e2e

import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.audit.AuditLog
import bayern.kickner.kodic.config.AppConfig
import bayern.kickner.kodic.createServices
import bayern.kickner.kodic.db.openDatabase
import bayern.kickner.kodic.oidc.SigningKeys
import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.TEST_CHALLENGE
import bayern.kickner.kodic.TEST_VERIFIER
import bayern.kickner.kodic.tempDir
import bayern.kickner.kodic.web.SESSION_COOKIE
import bayern.kickner.kodic.web.Services
import bayern.kickner.kodic.web.kodic
import com.google.gson.JsonObject
import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jwt.SignedJWT
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The zone of the admin's browser. Its odd offset (+05:45) is not the zone of any machine that runs this test. */
private const val BROWSER_ZONE = "Asia/Kathmandu"

/**
 * The whole flow in a real Chromium: first admin setup with a passkey, adding apps with passkey confirmation, OIDC
 * sign-in of an app, token exchange, sign-out, passkey login, invite of a second user, groups and the activity page. Passkeys come from Chromium's
 * virtual authenticator (CDP `WebAuthn`), so `kodic.js` runs for real. Screenshots go to `build/e2e`.
 */
@Tag("e2e")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class EndToEndTest {
    private val port = ServerSocket(0).use { it.localPort }
    private val issuer = "http://localhost:$port"

    /** A stand-in for the app: answers every request with 200, so redirects to it end on a real page. */
    private val app: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val bytes = "app".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val appBase = "http://localhost:${app.address.port}"
    private val callback = "$appBase/callback"
    private val shots: Path = Path.of("build/e2e").also { Files.createDirectories(it) }
    private val http = HttpClient.newHttpClient()

    /** How far Kodic's clock is ahead, so a test can let a sign-in grow old without waiting. */
    @Volatile
    private var clockAheadMillis = 0L

    private lateinit var services: Services
    private lateinit var server: EmbeddedServer<*, *>
    private lateinit var playwright: Playwright
    private lateinit var browser: Browser
    private lateinit var admin: BrowserContext
    private lateinit var page: Page

    /** The secret Kodic showed once when the admin added Dirl. */
    private lateinit var dirlSecret: String

    @BeforeAll
    fun start() {
        val data = tempDir()
        val config = AppConfig(
            issuer = issuer,
            port = port,
            dataDir = data.toString()
        )
        val keys = (SigningKeys.open(data.resolve("signing-keys.json")) as ResultOf2.Success).value
        services = createServices(config, openDatabase(data.resolve("kodic.db")), keys, AuditLog(data.resolve("audit")), clock = { System.currentTimeMillis() + clockAheadMillis })
        server = embeddedServer(CIO, host = "127.0.0.1", port = port) { kodic(services) }.start(wait = false)

        playwright = Playwright.create()
        browser = playwright.chromium().launch(BrowserType.LaunchOptions().setHeadless(true))
        admin = browser.newContext(Browser.NewContextOptions().setViewportSize(1440, 900).setTimezoneId(BROWSER_ZONE).setReducedMotion(com.microsoft.playwright.options.ReducedMotion.REDUCE))
        page = admin.newPage()
        virtualAuthenticator(page)
    }

    @AfterAll
    fun stop() {
        browser.close()
        playwright.close()
        server.stop(100, 1000)
        app.stop(0)
    }

    /** Chromium's software authenticator: resident keys, user verification always succeeds. Returns what removes it. */
    private fun virtualAuthenticator(target: Page): () -> Unit {
        val cdp = target.context().newCDPSession(target)
        cdp.send("WebAuthn.enable")
        val options = JsonObject().apply {
            addProperty("protocol", "ctap2")
            addProperty("transport", "internal")
            addProperty("hasResidentKey", true)
            addProperty("hasUserVerification", true)
            addProperty("isUserVerified", true)
            addProperty("automaticPresenceSimulation", true)
        }
        val id = cdp.send("WebAuthn.addVirtualAuthenticator", JsonObject().apply { add("options", options) })["authenticatorId"]
        return { cdp.send("WebAuthn.removeVirtualAuthenticator", JsonObject().apply { add("authenticatorId", id) }) }
    }

    private fun authorizeUrl(clientId: String = "dirl", state: String = "st") =
        "$issuer/authorize?response_type=code&client_id=$clientId&redirect_uri=${URLEncoder.encode(callback, Charsets.UTF_8)}" +
            "&scope=${URLEncoder.encode("openid profile email groups", Charsets.UTF_8)}&state=$state&nonce=n1" +
            "&code_challenge=$TEST_CHALLENGE&code_challenge_method=S256"

    private fun queryOf(url: String): Map<String, String> = URI(url).rawQuery.orEmpty().split("&").filter { it.contains("=") }
        .associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }

    private fun shot(target: Page, name: String) {
        target.screenshot(Page.ScreenshotOptions().setPath(shots.resolve("$name.png")).setFullPage(false))
    }

    /** Whether the end of the element can be seen, neither below the window nor behind the tab bar. */
    private fun endVisible(target: Page, selector: String) = target.evalOnSelector(
        selector, "e => { const box = e.getBoundingClientRect(); return e.contains(document.elementFromPoint(box.left + 4, box.bottom - 4)); }"
    ) as Boolean

    private fun waitForCallback(target: Page) = target.waitForURL({ it: String -> it.startsWith(callback) }, Page.WaitForURLOptions().setTimeout(15_000.0))

    private fun waitForPath(target: Page, path: String) = target.waitForURL({ it: String -> URI(it).path == path }, Page.WaitForURLOptions().setTimeout(15_000.0))

    @Test
    @Order(1)
    fun `the first admin sets up Kodic with a passkey`() {
        val setup = services.invites.createAdminSetupInviteIfNoUsers()!!
        page.navigate(issuer + setup.path)
        page.waitForTimeout(400.0)
        shot(page, "setup")
        page.fill("#username", "marvin")
        page.fill("#displayName", "Marvin")
        page.fill("#email", "marvin@example.com")
        page.fill("#label", "Laptop")
        page.click(".orb")
        waitForPath(page, "/account")

        assertContains(page.textContent("main").orEmpty(), "Marvin")
        assertContains(page.textContent("main").orEmpty(), "Laptop")
        assertTrue(services.users.findByUsername("marvin")!!.isAdmin)
        val signedInAt = Instant.ofEpochMilli(services.audit.query().entries.first().millis).atZone(ZoneId.of(BROWSER_ZONE))
        assertContains(page.textContent("main").orEmpty(), signedInAt.format(DateTimeFormatter.ofPattern("HH:mm")), message = "times are shown in the browser's zone")
        shot(page, "account")
    }

    @Test
    @Order(2)
    fun `the admin adds Dirl, confirms with the passkey and sees the secret once`() {
        page.navigate("$issuer/admin/apps")
        assertContains(page.textContent("main").orEmpty(), "No apps yet")
        page.click("a.button.primary >> nth=0")
        waitForPath(page, "/admin/apps/new")
        page.fill("#name", "Dirl")
        page.fill("#redirectUris", callback)
        page.click("text=Address after sign-out (optional)")
        page.fill("#postLogoutRedirectUris", "$appBase/")
        shot(page, "app-new")
        page.click("button:has-text('Create app')")
        page.waitForSelector("text=Dirl is ready", Page.WaitForSelectorOptions().setTimeout(15_000.0))
        assertEquals("dirl", page.inputValue("#client-id"))
        dirlSecret = page.inputValue("#client-secret")
        assertTrue(dirlSecret.matches("[A-Za-z0-9]{48}".toRegex()))
        shot(page, "app-created")
        page.setViewportSize(390, 844)
        shot(page, "app-created-phone")
        page.setViewportSize(1440, 900)

        page.check("#stored")
        page.click("text=Done")
        waitForPath(page, "/admin/apps/dirl")
        assertFalse(page.content().contains(dirlSecret), "the secret is gone once the page is left")
    }

    @Test
    @Order(3)
    fun `an app signs in with the session and gets valid tokens`() {
        page.navigate(authorizeUrl())
        waitForCallback(page)
        val query = queryOf(page.url())
        assertEquals("st", query["state"])
        assertEquals(issuer, query["iss"])

        val basic = Base64.getEncoder().encodeToString("dirl:$dirlSecret".toByteArray())
        val form = "grant_type=authorization_code&code=${URLEncoder.encode(query["code"]!!, Charsets.UTF_8)}&redirect_uri=${URLEncoder.encode(callback, Charsets.UTF_8)}&code_verifier=$TEST_VERIFIER"
        val token = http.send(
            HttpRequest.newBuilder(URI("$issuer/token")).header("Authorization", "Basic $basic").header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, token.statusCode(), token.body())
        val body = Json.parseToJsonElement(token.body()).jsonObject

        val idToken = SignedJWT.parse(body["id_token"]!!.jsonPrimitive.content)
        val jwks = JWKSet.parse(http.send(HttpRequest.newBuilder(URI("$issuer/jwks")).build(), HttpResponse.BodyHandlers.ofString()).body())
        val key = jwks.getKeyByKeyId(idToken.header.keyID).toRSAKey()
        assertTrue(idToken.verify(RSASSAVerifier(key)))
        assertEquals("marvin", idToken.jwtClaimsSet.getStringClaim("preferred_username"))
        assertEquals("n1", idToken.jwtClaimsSet.getStringClaim("nonce"))

        val userinfo = http.send(
            HttpRequest.newBuilder(URI("$issuer/userinfo")).header("Authorization", "Bearer ${body["access_token"]!!.jsonPrimitive.content}").build(),
            HttpResponse.BodyHandlers.ofString()
        )
        val claims = Json.parseToJsonElement(userinfo.body()).jsonObject
        assertEquals("marvin@example.com", claims["email"]!!.jsonPrimitive.content)
        assertEquals("false", claims["email_verified"]!!.jsonPrimitive.content)
        assertEquals(0, claims["groups"]!!.jsonArray.size)
    }

    @Test
    @Order(4)
    fun `signing out at Kodic returns to the app, then a passkey login works`() {
        page.navigate("$issuer/logout?client_id=dirl&post_logout_redirect_uri=${URLEncoder.encode("$appBase/", Charsets.UTF_8)}")
        shot(page, "logout")
        page.click("button[type=submit]")
        page.waitForURL({ it: String -> it.startsWith("$appBase/") }, Page.WaitForURLOptions().setTimeout(15_000.0))

        page.navigate(authorizeUrl(state = "again"))
        waitForPath(page, "/login")
        assertContains(page.textContent("main").orEmpty(), "Dirl")
        shot(page, "login")
        page.click(".orb")
        waitForCallback(page)
        assertEquals("again", queryOf(page.url())["state"])
    }

    @Test
    @Order(5)
    fun `an invited user creates an account, groups open an app`() {
        page.navigate("$issuer/admin")
        page.fill("#username", "mia")
        page.fill("#displayName", "Mia")
        page.fill("#email", "mia@example.com")
        page.check("input[name=emailVerified]")
        page.fill("#newGroup", "homelab")
        page.click("text=Create invite link")
        val link = page.inputValue("#link")
        assertTrue(link.startsWith("$issuer/invite/"))
        shot(page, "invite-link")

        page.navigate("$issuer/admin/apps/new")
        page.fill("#name", "Kovexy")
        page.fill("#redirectUris", callback)
        page.check("input[name=access][value=groups]")
        page.check("input[name=groups][value=homelab]")
        page.click("button:has-text('Create app')")
        page.waitForSelector("text=Kovexy is ready", Page.WaitForSelectorOptions().setTimeout(15_000.0))
        assertEquals(listOf("homelab"), services.clients.find("kovexy")!!.allowedGroups)

        val mia = browser.newContext(Browser.NewContextOptions().setViewportSize(390, 844).setReducedMotion(com.microsoft.playwright.options.ReducedMotion.REDUCE))
        val phone = mia.newPage()
        val removePhone = virtualAuthenticator(phone)
        phone.navigate(link)
        phone.waitForTimeout(400.0)
        shot(phone, "invite-phone")
        phone.fill("#label", "Phone")
        phone.click(".orb")
        waitForPath(phone, "/account")
        assertContains(phone.textContent("main").orEmpty(), "homelab")
        shot(phone, "account-phone")

        // A normal user confirms with the phone, then the new passkey is created on a second device. The line under
        // the button says which of the two dialogs is meant
        val steps = mutableListOf<String>()
        val visible = mutableListOf<Boolean>()
        phone.route("**/account/confirm/start") { route ->
            steps += phone.textContent("#message").orEmpty()
            visible += endVisible(phone, "#message")
            shot(phone, "account-add-passkey-step1-phone")
            route.resume()
        }
        phone.route("**/account/passkeys/start") { route ->
            steps += phone.textContent("#message").orEmpty()
            visible += endVisible(phone, "#message")
            shot(phone, "account-add-passkey-step2-phone")
            removePhone()
            virtualAuthenticator(phone)
            route.resume()
        }
        phone.fill("#label", "Tablet")
        phone.locator("button[data-webauthn=register]").scrollIntoViewIfNeeded()
        shot(phone, "account-add-passkey-phone")
        phone.click("button[data-webauthn=register]")
        phone.waitForSelector("text=Tablet", Page.WaitForSelectorOptions().setTimeout(15_000.0))
        assertEquals(listOf("Step 1 of 2: confirm it is you, with a passkey you already have.", "Step 2 of 2: now create the new passkey."), steps)
        assertEquals(listOf(true, true), visible, "the tab bar of the phone must not cover the steps")
        assertEquals(setOf("Phone", "Tablet"), services.passkeys.listForUser(services.users.findByUsername("mia")!!.id).map { it.label }.toSet())

        phone.navigate(authorizeUrl("kovexy", "p1"))
        waitForCallback(phone)
        assertTrue(queryOf(phone.url()).containsKey("code"), "member of homelab gets a code")
        mia.close()

        page.navigate(authorizeUrl("kovexy", "p2"))
        waitForCallback(page)
        assertEquals("access_denied", queryOf(page.url())["error"], "marvin is not in homelab")
    }

    @Test
    @Order(6)
    fun `the admin sees users, apps and the activity`() {
        page.navigate("$issuer/admin")
        assertContains(page.textContent("main").orEmpty(), "Mia")
        shot(page, "users")
        page.click("tr:has-text('@mia') a.icon-button")
        page.waitForSelector("button:has-text('Make admin')")
        shot(page, "user-edit")
        page.click("button:has-text('Make admin')")
        page.waitForSelector("text=The user is an admin now.", Page.WaitForSelectorOptions().setTimeout(15_000.0))
        page.setViewportSize(390, 844)
        page.locator("button:has-text('Remove admin role')").scrollIntoViewIfNeeded()
        shot(page, "user-edit-phone")
        page.setViewportSize(1440, 900)
        page.click("button:has-text('Remove admin role')")
        page.waitForSelector("text=The user is no admin any more.", Page.WaitForSelectorOptions().setTimeout(15_000.0))
        page.navigate("$issuer/admin/apps")
        assertContains(page.textContent("main").orEmpty(), "Kovexy")
        shot(page, "apps")
        page.navigate("$issuer/admin/apps/dirl")
        page.click("text=All values for the app")
        shot(page, "app-edit")
        page.navigate("$issuer/admin/activity")
        val text = page.textContent("main").orEmpty()
        listOf(AuditAction.USER_CREATED, AuditAction.APP_CREATED, AuditAction.APP_SIGN_IN, AuditAction.LOGIN, AuditAction.ACCESS_DENIED_GROUP, AuditAction.USER_INVITED, AuditAction.ADMIN_GRANTED, AuditAction.ADMIN_REVOKED)
            .forEach { assertContains(text, it.text) }
        shot(page, "activity")
        page.setViewportSize(390, 844)
        page.navigate("$issuer/admin")
        shot(page, "users-phone")
        page.evaluate("window.scrollTo(0, document.body.scrollHeight)")
        assertTrue(endVisible(page, "footer"), "the tab bar must not cover the version")
        shot(page, "version-phone")
        page.navigate("$issuer/admin/apps/new")
        shot(page, "app-new-phone")
        page.setViewportSize(1440, 900)
    }

    @Test
    @Order(7)
    fun `a stolen admin session cannot add its own passkey and then confirm an app`() {
        val thief = browser.newContext(Browser.NewContextOptions().setViewportSize(1440, 900))
        thief.addCookies(admin.cookies().filter { it.name == SESSION_COOKIE })
        val attacker = thief.newPage()
        virtualAuthenticator(attacker)
        val before = services.passkeys.listForUser(services.users.findByUsername("marvin")!!.id).size

        attacker.navigate("$issuer/account")
        attacker.fill("#label", "Thief")
        attacker.click("button[data-webauthn=register]")
        // The thief's authenticator holds no passkey of the admin, the confirmation fails (at the latest after the 60 s dialog)
        attacker.waitForSelector("#message.error", Page.WaitForSelectorOptions().setTimeout(75_000.0))
        // The same happens to a user who offers the new security key in the first dialog, so the error says what to do
        assertEquals("Not confirmed, no passkey was added. Use a passkey you already have first, the new one comes after that.", attacker.textContent("#message"))
        attacker.locator("#message").scrollIntoViewIfNeeded()
        shot(attacker, "account-add-passkey-not-confirmed")
        assertEquals(before, services.passkeys.listForUser(services.users.findByUsername("marvin")!!.id).size, "no passkey without a confirmation")

        attacker.navigate("$issuer/admin/apps/new")
        attacker.fill("#name", "Evil")
        attacker.fill("#redirectUris", "https://evil.example.com/cb")
        attacker.click("button:has-text('Create app')")
        attacker.waitForSelector("[data-message].error", Page.WaitForSelectorOptions().setTimeout(75_000.0))
        assertNull(services.clients.find("evil"))
        thief.close()
    }

    @Test
    @Order(8)
    fun `the profile avatar is large without breaking the CSP`() {
        val violations = mutableListOf<String>()
        page.onConsoleMessage { if (it.text().contains("Content Security Policy")) violations += it.text() }
        page.navigate("$issuer/account")
        page.waitForTimeout(300.0)
        assertEquals("68px", page.evalOnSelector(".profile .avatar", "e => getComputedStyle(e).width"))
        assertEquals("34px", page.evalOnSelector(".who .avatar", "e => getComputedStyle(e).width"))
        assertTrue(violations.isEmpty(), violations.joinToString())
    }

    @Test
    @Order(9)
    fun `an app that always asks for the passkey wants it again, other apps do not`() {
        page.navigate("$issuer/admin/apps/dirl")
        page.check("input[name=alwaysPasskey]")
        shot(page, "app-always-passkey")
        page.setViewportSize(390, 844)
        page.locator("input[name=alwaysPasskey]").scrollIntoViewIfNeeded()
        shot(page, "app-always-passkey-phone")
        page.setViewportSize(1440, 900)
        page.click("button:has-text('Save changes')")
        page.waitForURL({ it: String -> it.endsWith("notice=app-updated") }, Page.WaitForURLOptions().setTimeout(15_000.0))
        assertTrue(page.isChecked("input[name=alwaysPasskey]"))

        clockAheadMillis += 61_000
        page.navigate(authorizeUrl("kovexy", "other"))
        waitForCallback(page)
        page.navigate(authorizeUrl(state = "strict"))
        waitForPath(page, "/login")
        page.click(".orb")
        waitForCallback(page)
        assertEquals("strict", queryOf(page.url())["state"])
        assertTrue(queryOf(page.url()).containsKey("code"))

        clockAheadMillis += 61_000
        page.navigate(authorizeUrl(state = "later"))
        waitForPath(page, "/login")
    }
}
