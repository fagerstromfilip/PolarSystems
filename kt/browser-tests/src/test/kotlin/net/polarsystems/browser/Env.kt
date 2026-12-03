package net.polarsystems.browser

import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.PlaywrightException
import com.microsoft.playwright.options.ColorScheme
import com.microsoft.playwright.options.Proxy
import com.microsoft.playwright.options.ReducedMotion
import com.sun.net.httpserver.HttpServer
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.polarsystems.botapi.GuildSummary
import net.polarsystems.botapi.LevelAnswer
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.proto.GameState
import net.polarsystems.web.Deps
import net.polarsystems.web.Keys
import net.polarsystems.web.auth.PasswordHasher
import net.polarsystems.web.auth.PasswordPolicy
import net.polarsystems.web.auth.PwnedCheck
import net.polarsystems.web.config.ManagerConfig
import net.polarsystems.web.config.parseConfig
import net.polarsystems.web.dash.FakeBot
import net.polarsystems.web.dash.dto
import net.polarsystems.web.db.Roles
import net.polarsystems.web.db.Store
import net.polarsystems.web.mail.Mail
import net.polarsystems.web.mail.Mailer
import net.polarsystems.web.manager.FakeManager
import net.polarsystems.web.manager.ManagerClient
import net.polarsystems.web.manager.TEST_TOKEN
import net.polarsystems.web.polarweb
import org.junit.jupiter.api.Assumptions
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

const val ACCOUNT = "account.test"
const val DASH = "dash.test"

/** The CSP polarweb sends on every page without a script (the static sites get it from nginx). */
private const val CSP = "default-src 'none'; style-src 'self'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"

/** Mails land here; [mail] waits for the next one. */
class QueueMailer : Mailer {
    val queue = LinkedBlockingQueue<Mail>()
    override fun send(msg: Mail) { queue.add(msg) }
}

/**
 * Everything the browsers talk to, started once per run:
 *  - the generated static sites, each on a loopback port of a JDK `HttpServer`, reached as `https://www.test`, `docs.test`, `get.test`;
 *  - polarweb in-process (Ktor CIO, plain HTTP) behind a TLS front with a self-signed certificate (the browsers ignore it) with a temp database, a fake bot, a
 *    fake manager and a mail queue instead of SMTP;
 *  - a CONNECT proxy that sends `<host>:443` to the matching server behind a TLS front with a self-signed certificate. polarweb builds absolute `https://<host>`
 *    URLs (handoff, step-up) and checks `Origin`, so the hosts must be reached without a port. A proxy works the same in
 *    all three engines, which `--host-resolver-rules` (Chromium only) does not.
 */
object Env {
    /** polarweb's clock; tests move it forward to get the next TOTP step. */
    val clock = AtomicLong(System.currentTimeMillis())
    val mailer = QueueMailer()
    val bot = FakeBot()
    val manager = FakeManager()
    val staticPorts: Map<String, Int>
    val deps: Deps
    private val proxyPort: Int
    private val tmp: Path = Files.createTempDirectory("browser-tests")
    val playwright: Playwright = Playwright.create()
    private val browsers = HashMap<String, Browser?>()

    init {
        val sites = Path.of(System.getProperty("browser.sites"))
        staticPorts = listOf("www", "docs", "get").associateWith { serve(sites.resolve(it)) }

        val keys = Keys(ByteArray(32) { 7 }, ByteArray(32) { 8 }, ByteArray(32) { 9 }, ByteArray(32) { 4 }, ByteArray(32) { 5 })
        val managerConfig = ManagerConfig("ws://fake.invalid/v1/ws", "polarweb", true)
        val config = parseConfig(
            """
            [hosts]
            account = "$ACCOUNT"
            dash = "$DASH"
            [mail]
            from_noreply = "a@example.test"
            from_security = "s@example.test"
            account_base_url = "https://$ACCOUNT"
            """.trimIndent(),
        ).let { it.copy(manager = managerConfig) }
        val managerClient = ManagerClient(managerConfig, TEST_TOKEN.toByteArray(), { clock.get() }, manager, 20_000)
        deps = Deps(
            config, { clock.get() }, Translator(Resources.NAMES + Resources.WEB_NAMES), Store.open(tmp.resolve("polarweb.db")), keys,
            passwordPolicy = PasswordPolicy(object : PwnedCheck { override suspend fun isPwned(password: String) = false }),
            hasher = PasswordHasher(keys.pepper, memoryKib = 8192),
            mailer = mailer,
            peerAddress = { "127.0.0.1" },
            botApi = bot,
            manager = managerClient,
        )
        seedFakes()

        val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") { polarweb(deps) }.start()
        val webPort = runBlocking { server.engine.resolvedConnectors().first().port }
        proxyPort = mapOf(ACCOUNT to webPort, DASH to webPort).plus(staticPorts.mapKeys { "${it.key}.test" }).let { tunnel(selfSigned(it.keys), it) }

        Runtime.getRuntime().addShutdownHook(Thread { runCatching { server.stop(0, 0) }; runCatching { playwright.close() } })
    }

    private fun seedFakes() {
        bot.levels[1] = LevelAnswer(3, true)
        bot.servers += GuildSummary(1, "Alpha")
        bot.settings = listOf(
            dto("scanner.enabled", "bool", JsonPrimitive(false)),
            dto("raid.joins", "int_range", JsonPrimitive(5), allowed = buildJsonObject { put("min", 3); put("max", 50) }),
            dto("scanner.punish-action", "enum", JsonPrimitive("timeout"), allowed = JsonArray(listOf(JsonPrimitive("delete"), JsonPrimitive("timeout")))),
            dto("welcome.message", "text", JsonPrimitive("Hello")),
            dto("config.log-channel", "channel", JsonPrimitive("10")),
            dto("perms.role-levels", "role_level_map", buildJsonObject { put("9", "admin") }, level = 4),
        )
        manager.addGame("mc1", GameState.RUNNING)
        manager.logs["mc1"] = listOf("[10:00] Server started", "player joined") + "a-very-long-line-without-spaces-".repeat(12)
    }

    private val discordIds = java.util.concurrent.atomic.AtomicLong(77)

    /** Links a (made-up, never reused) Discord account and grants game admin for every game. */
    fun linkAndGrant(id: ByteArray) {
        deps.discordLinks.link(id, discordIds.getAndIncrement(), clock.get())
        Roles(deps.db).grantGameAdmin(id, null, clock.get(), requireFactor = false) // the factor is added right after
    }

    /** The next mail to [to] (earlier mails to others, such as security notices, are dropped), waiting up to ten seconds. */
    fun mail(to: String): Mail {
        while (true) {
            val m = mailer.queue.poll(10, TimeUnit.SECONDS) ?: error("no mail arrived for $to")
            if (m.to.equals(to, ignoreCase = true)) return m
        }
    }

    /** Launches the engine once; a missing system library (WebKit on a distribution Playwright does not know) skips the test. */
    fun browser(engine: String): Browser = synchronized(browsers) {
        browsers.getOrPut(engine) {
            val type: BrowserType = when (engine) { "chromium" -> playwright.chromium(); "firefox" -> playwright.firefox(); else -> playwright.webkit() }
            try {
                type.launch(BrowserType.LaunchOptions().setProxy(Proxy("http://127.0.0.1:$proxyPort")))
            } catch (e: PlaywrightException) {
                if (e.message?.contains("missing dependencies") != true || System.getProperty("browser.requireAll") == "true") throw e
                System.err.println("SKIPPING $engine: the host lacks libraries it needs (${e.message?.lineSequence()?.map { it.trim('║', ' ') }?.firstOrNull { it.startsWith("sudo apt") || it.startsWith("libicu") }})")
                null
            }
        } ?: run { Assumptions.abort<Nothing>("$engine cannot start on this machine (missing system libraries)"); error("unreachable") }
    }

    fun context(
        engine: String, width: Int = 1280, height: Int = 800, dark: Boolean = false, js: Boolean = true, state: String? = null,
    ): BrowserContext = browser(engine).newContext(
        Browser.NewContextOptions().setViewportSize(width, height).setIgnoreHTTPSErrors(true).setJavaScriptEnabled(js)
            // Reduced motion switches the CSS transitions off, so a colour is never measured half-way between two states.
            .setReducedMotion(ReducedMotion.REDUCE).setColorScheme(if (dark) ColorScheme.DARK else ColorScheme.LIGHT).let { o -> if (state != null) o.setStorageState(state) else o },
    )

    fun staticUrl(site: String, path: String) = "https://$site.test$path"

    // ---- static files -------------------------------------------------------------------------------------------------

    private fun serve(root: Path): Int {
        val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        http.executor = Executors.newVirtualThreadPerTaskExecutor()
        http.createContext("/") { ex ->
            var file = root.resolve(ex.requestURI.path.trimStart('/')).normalize()
            if (Files.isDirectory(file)) file = file.resolve("index.html")
            if (!file.startsWith(root) || !Files.isRegularFile(file)) file = root.resolve("404.html")
            val status = if (file.fileName.toString() == "404.html" && ex.requestURI.path != "/404.html") 404 else 200
            val bytes = Files.readAllBytes(file)
            val type = when (file.fileName.toString().substringAfterLast('.')) {
                "html" -> "text/html; charset=utf-8"; "css" -> "text/css"; "js" -> "text/javascript"; "svg" -> "image/svg+xml"
                "json" -> "application/json"; "png" -> "image/png"; "webp" -> "image/webp"; "xml" -> "application/xml"; else -> "application/octet-stream"
            }
            ex.responseHeaders.add("Content-Type", type)
            ex.responseHeaders.add("Content-Security-Policy", CSP)
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        return http.address.port
    }

    // ---- TLS and the tunnel -------------------------------------------------------------------------------------------

    private const val PASSWORD = "changeit"

    private fun selfSigned(upstreams: Collection<String>): KeyStore {
        val file = tmp.resolve("tls.p12")
        val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "polar", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=$ACCOUNT",
            "-ext", "san=" + upstreams.joinToString(",") { "dns:$it" }, "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", PASSWORD, "-keypass", PASSWORD,
        ).redirectErrorStream(true).start()
        check(p.waitFor() == 0) { p.inputStream.readAllBytes().decodeToString() }
        return KeyStore.getInstance("PKCS12").apply { Files.newInputStream(file).use { load(it, PASSWORD.toCharArray()) } }
    }

    /** An HTTP proxy that only knows CONNECT: it answers every CONNECT by terminating TLS itself and passing the plain HTTP on to polarweb (Ktor's CIO has no HTTPS). */
    private fun tunnel(keyStore: KeyStore, upstreams: Map<String, Int>): Int {
        val ssl = SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, PASSWORD.toCharArray()) }.keyManagers, null, null)
        }
        val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        Thread.ofVirtual().start {
            while (true) {
                val client = listener.accept()
                Thread.ofVirtual().start {
                    runCatching {
                        val head = client.getInputStream().readHead()
                        if (head.startsWith("CONNECT ")) {
                            val upstream = Socket(InetAddress.getLoopbackAddress(), upstreams.getValue(head.substringAfter("CONNECT ").substringBefore(":")))
                            client.getOutputStream().apply { write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray()); flush() }
                            val tls = (ssl.socketFactory.createSocket(client, null, client.port, true) as SSLSocket).apply { useClientMode = false }
                            Thread.ofVirtual().start { runCatching { upstream.getInputStream().transferTo(tls.outputStream) }; runCatching { tls.close() } }
                            runCatching { tls.inputStream.transferTo(upstream.getOutputStream()) }
                            upstream.close()
                        }
                        client.close()
                    }
                }
            }
        }
        return listener.localPort
    }

    private fun InputStream.readHead(): String {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) { val b = read(); if (b < 0) break; sb.append(b.toChar()) }
        return sb.toString()
    }
}
